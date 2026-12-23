package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import org.springframework.dao.DuplicateKeyException
import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.WhoAsks
import zues.app.registry.Units
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.time.Clock
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/** A remedial measure of the technical passport, as the entrance plans to fund it. Its cost is EUR minor units. */
data class RecordMeasure(val code: String, val title: String, val plannedYear: Int, val costMinor: Long, val passportReference: String)

data class MeasureView(val id: UUID, val code: String, val title: String, val plannedYear: Int, val costMinor: Long, val passportReference: String)

/** Mapped unqualified; the search_path resolves `fund_measure` to `money.fund_measure`. Never altered. */
@Table("fund_measure")
data class FundMeasureRow(
    @Id val id: UUID,
    val entranceId: UUID,
    val code: String,
    val title: String,
    val plannedYear: Int,
    val costMinor: Long,
    val passportReference: String,
    val basis: JsonbValue,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
)

interface FundMeasureRepository : ListCrudRepository<FundMeasureRow, UUID> {
    fun findByEntranceId(entranceId: UUID): List<FundMeasureRow>
}

class MeasureConflict(message: String) : RuntimeException(message)

/** A measure in the projection: what is left to pay of its estimate once the fund's disbursements naming it are taken off. */
data class MeasureRemaining(val code: String, val title: String, val plannedYear: Int, val costMinor: Long, val disbursedMinor: Long, val remainingMinor: Long)

/** One year of the projection. The closing carries into the next year's opening; below zero the year is underfunded by [gapMinor]. */
data class AdequacyYear(
    val year: Int,
    val openingMinor: Long,
    val inflowMinor: Long,
    val measuresMinor: Long,
    val closingMinor: Long,
    val gapMinor: Long,
    val underfunded: Boolean,
)

data class FundAdequacy(
    val entranceId: UUID,
    val from: String,                 // YYYY-MM: the Sofia month the projection starts in
    val availableMinor: Long,         // the fund's available: balance less committed (PM-FUND-009)
    val unitsCounted: Int,
    val measures: List<MeasureRemaining>,
    val years: List<AdequacyYear>,
    val firstUnderfundedYear: Int?,
    val largestGapMinor: Long,
    val assumptions: List<String>,
)

/** What the projection assumes, said with it: each would otherwise be a number nobody adopted. */
val ADEQUACY_ASSUMPTIONS = listOf(
    "nominal: no inflation, no interest",
    "every fund charge is paid in the month it is billed",
    "inflow is the tariff version in force each month, from this month on, billed over the units as they stand today",
    "each tariff version's fund contribution is billed once, as on its first month, for every month it is in force",
    "a measure's remaining cost is its estimate less the fund's passport-measure disbursements naming its code, cancelled ones excepted",
    "a measure planned for a past year is still owed, and falls in this year",
)

/** Rule: PM-FUND-011 — a measure's estimate less every passport-measure disbursement naming its code that was not cancelled; never below zero. */
// Rule: PM-FUND-011, PM-FUND-006
fun remaining(measure: FundMeasureRow, disbursements: List<DisbursementView>): MeasureRemaining {
    val disbursed = disbursements
        .filter { it.purpose == DisbursementPurpose.PASSPORT_MEASURE.name && it.passportMeasure == measure.code && it.status != DisbursementStatus.CANCELLED.name }
        .sumOf { it.amountMinor }
    return MeasureRemaining(measure.code, measure.title, measure.plannedYear, measure.costMinor, disbursed, maxOf(0, measure.costMinor - disbursed))
}

/**
 * Rule: PM-FUND-011 — the fund year by year, from [from] to the last year a measure is planned for: the opening is what
 * is [available] now, then each year adds the months' [inflow] and takes off the measures due that year — through
 * [through] at least, so a plan reaching further reads the contributions of its years (PM-MNT-015). A closing
 * below zero flags the year as underfunded, by that much. Pure.
 */
// Rule: PM-FUND-011
fun projectAdequacy(available: Long, from: YearMonth, inflow: (YearMonth) -> Long, measures: List<MeasureRemaining>, through: Int = from.year): List<AdequacyYear> {
    val last = maxOf(from.year, through, measures.maxOfOrNull { it.plannedYear } ?: from.year)
    var opening = available
    return (from.year..last).map { year ->
        val months = (if (year == from.year) from.monthValue else 1)..12
        val income = months.sumOf { inflow(YearMonth.of(year, it)) }
        val due = measures.filter { maxOf(it.plannedYear, from.year) == year }.sumOf { it.remainingMinor }
        val closing = Math.subtractExact(Math.addExact(opening, income), due)
        AdequacyYear(year, opening, income, due, closing, maxOf(0, -closing), closing < 0).also { opening = closing }
    }
}

@Service
class FundAdequacies(
    private val measures: FundMeasureRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val fund: FundService,
    private val versions: TariffVersionRepository,
    private val units: Units,
    private val json: ObjectMapper,
    private val clock: Clock,
) {
    /** Rule: PM-FUND-011 — a passport measure the entrance plans to fund, one per code. */
    // Rule: PM-FUND-011
    @Transactional
    fun record(entranceId: UUID, request: RecordMeasure): MeasureView {
        require(request.code.isNotBlank() && request.code == request.code.trim()) { "a measure's code is the text a disbursement names, with no space around it: not '${request.code}'" }
        require(request.title.isNotBlank()) { "a measure has a title" }
        require(request.passportReference.isNotBlank()) { "a measure says where in the technical passport it comes from (PM-FUND-011)" }
        require(request.plannedYear in 1..9999) { "a measure is planned for a calendar year, not ${request.plannedYear}" }
        require(request.costMinor > 0) { "a measure's estimated cost is above zero" }
        if (!units.entranceExists(entranceId)) throw NoSuchElementException("no entrance $entranceId is registered")
        if (measures.findByEntranceId(entranceId).any { it.code == request.code }) {
            throw MeasureConflict("this entrance already plans a measure ${request.code}")
        }
        val basis = BasisJson.canonical(
            sortedMapOf(
                "entranceId" to entranceId.toString(), "code" to request.code, "title" to request.title, "plannedYear" to request.plannedYear,
                "costMinor" to request.costMinor, "currency" to "EUR", "passportReference" to request.passportReference,
            ),
        )
        val row = FundMeasureRow(
            UUID.randomUUID(), entranceId, request.code, request.title, request.plannedYear, request.costMinor, request.passportReference,
            JsonbValue(basis), BasisJson.hash(basis), CATALOGUE_VERSION, ENGINE_VERSION,
        )
        aggregates.insert(row)
        return MeasureView(row.id, row.code, row.title, row.plannedYear, row.costMinor, row.passportReference)
    }

    /** Rule: PM-FUND-011 — the fund's adequacy against the planned measures, from this Sofia month on. One snapshot for every read. */
    // Rule: PM-FUND-011, PM-FUND-009, PM-FEE-012
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun project(entranceId: UUID): FundAdequacy = projection(entranceId, null)

    /** Rule: PM-FUND-011 — the same projection, reaching [throughYear] at least, so a repair plan reads each of its years (PM-MNT-015). */
    // Rule: PM-FUND-011
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun projectThrough(entranceId: UUID, throughYear: Int): FundAdequacy = projection(entranceId, throughYear)

    private fun projection(entranceId: UUID, throughYear: Int?): FundAdequacy {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))                       // a Sofia calendar day (PM-SYS-004)
        val from = YearMonth.from(today)
        val held = fund.view(entranceId)                                                 // no fund account → 404
        val planned = measures.findByEntranceId(entranceId)
            .sortedWith(compareBy({ it.plannedYear }, { it.code }))
            .map { remaining(it, held.disbursements) }
        val counted = units.forEntrance(entranceId, today)
        val all = versions.findByEntranceId(entranceId)
        val monthly = mutableMapOf<UUID, Long>()
        // Rule: PM-FUND-011, PM-FEE-012
        fun inflow(month: YearMonth): Long {
            if (counted.isEmpty()) return 0
            val version = inForce(all, month) ?: return 0                                // no version in force that month: nothing billed
            return monthly.getOrPut(version.id) {
                val lines = json.readValue<AdoptedTariff>(version.lines.json).lines
                fundCharges(entranceId, version.decisionId, lines, counted, version.validFrom).values.sum()
            }
        }
        val years = projectAdequacy(held.availableMinor, from, ::inflow, planned, throughYear ?: from.year)
        return FundAdequacy(
            entranceId, from.toString(), held.availableMinor, counted.size, planned, years,
            years.firstOrNull { it.underfunded }?.year, years.maxOf { it.gapMinor }, ADEQUACY_ASSUMPTIONS,
        )
    }
}

/**
 * Rule: PM-FUND-011 — the passport measures the fund is planned against, recorded by who keeps the accounts (PM-SEC-001),
 * and the projection with each measure's remaining cost, read as the fund is (PM-SEC-002): it names nobody.
 */
@RestController
@RequestMapping("/api/money/entrances/{entranceId}/fund")
class FundAdequacyController(private val adequacy: FundAdequacies, private val access: MoneyAccess, private val who: WhoAsks) {

    // Rule: PM-FUND-011
    @PostMapping("/measures")
    @ResponseStatus(HttpStatus.CREATED)
    fun record(@PathVariable entranceId: UUID, @RequestBody request: RecordMeasure, signedIn: JwtAuthenticationToken?): MeasureView {
        access.keep(entranceId, who.of(signedIn))                                         // Rule: PM-SEC-001
        return adequacy.record(entranceId, request)
    }

    // Rule: PM-FUND-011
    @GetMapping("/adequacy")
    fun project(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): FundAdequacy {
        access.fund(entranceId, who.of(signedIn))                                         // Rule: PM-SEC-002
        return adequacy.project(entranceId)
    }

    /** A blank code, title or passport reference, a year that is not one, or a cost not above zero → 400. */
    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid measure"))

    /** No such entrance, or no fund account to project → 404. */
    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** A code the entrance already plans, or the table's unique key on a raced one → 409. */
    @ExceptionHandler(MeasureConflict::class, DuplicateKeyException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: RuntimeException): Map<String, String> =
        mapOf("error" to ((e as? MeasureConflict)?.message ?: "this entrance already plans a measure with that code"))
}
