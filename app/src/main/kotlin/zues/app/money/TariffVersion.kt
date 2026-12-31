package zues.app.money

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonProperty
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
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.assembly.GaDecisions
import zues.app.identity_org.WhoAsks
import zues.app.registry.ClosedComplexContracts
import zues.app.registry.ContractClauseSubject
import zues.app.registry.Units
import zues.charges.absentShareOf
import zues.charges.requireAbsentShare
import zues.charges.requireBusinessMultiple
import zues.law.AllocationKey
import zues.law.CATALOGUE_VERSION
import zues.law.CostItem
import zues.law.CostStream
import zues.law.ENGINE_VERSION
import zues.law.MajorityNotInForce
import zues.law.defaultKey
import zues.law.keyIsChangeableByAssembly
import zues.law.majorityRuleOn
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/** A line the assembly adopted, as a run is sent it today, less the decision: the version carries that once. */
data class AdoptedLine(
    val stream: String,        // MANAGEMENT | MAINTENANCE | REPAIR_FUND
    val key: String,           // PER_PERSON | BY_IDEAL_PARTS | PER_UNIT
    val rateMinor: Long? = null,
    val totalMinor: Long? = null,
    val item: String? = null,  // CONCIERGE
)

/** A metered cost's adopted price per unit of measure (PM-FEE-017). */
data class MeteredPrice(val item: String, val priceMinor: Long)

/** The multiple the assembly set for one business unit (PM-FEE-010): a registry unit's id and a whole number. */
data class UnitMultiple(val unitId: String, val multiple: Int) {
    companion object {
        /** As a request sends it: a multiple with a fraction is refused, never cut to a whole one. */
        @JvmStatic
        @JsonCreator
        fun of(@JsonProperty("unitId") unitId: String, @JsonProperty("multiple") multiple: BigDecimal): UnitMultiple =
            UnitMultiple(unitId, runCatching { multiple.intValueExact() }.getOrElse { _ -> throw IllegalArgumentException("a business multiple is a whole number, not $multiple (PM-FEE-010)") })
    }
}

data class RecordTariffVersion(
    /** The rule's protocol_id: the GA decision the version is adopted under. Exactly one of it and [contractClause]. */
    val decisionId: String? = null,
    val validFrom: String,     // YYYY-MM, the first month in force
    val validTo: String? = null,   // YYYY-MM, the last month in force; open when absent
    val lines: List<AdoptedLine> = emptyList(),
    val consumption: List<MeteredPrice> = emptyList(),
    /** The decision that adopted a split key other than per person (PM-FEE-003); the version's own [decisionId] when absent. */
    val keyDecisionId: String? = null,
    /** The multiple of each business unit, set by the version's own decision (PM-FEE-010); none where no unit pays one. */
    val businessMultiples: List<UnitMultiple>? = null,
    /** The share of a person's weight an absent person pays, as the version's own decision set it; only before the exemption's repeal (PM-FEE-006). */
    val absentShare: String? = null,
    /**
     * A closed complex only: the reference of the clause, recorded on the registered management contract in force on the
     * version's first day, that sets the amounts in place of a GA decision (PM-FEE-012; the owner's assumption A3,
     * released without legal sign-off — not counsel's answer).
     */
    val contractClause: String? = null,
)

/** The contract clause a closed complex's version rests on, and the hash of the contract's stored copy (PM-FEE-012). */
data class ContractClauseBasis(val clauseRef: String, val contractId: UUID, val contractHash: String)

data class TariffVersionView(
    val id: UUID,
    /** The GA decision the version rests on; none when it rests on [contractClause]. */
    val decisionId: String?,
    val validFrom: String,
    val validTo: String?,
    val lines: List<AdoptedLine>,
    val consumption: List<MeteredPrice>,
    /** The correction that stands in place of [decisionId] where one supersedes it (DEC-02), else none: the version stays as recorded (PM-SEC-004). */
    val basisSupersededBy: String? = null,
    /** Each business unit's multiple, under [decisionId] (PM-FEE-010); empty where the version sets none. */
    val businessMultiples: List<UnitMultiple> = emptyList(),
    /** The reduced share for absent persons under [decisionId] (PM-FEE-006); none = the full exemption. */
    val absentShare: String? = null,
    /** The registered contract's clause the version rests on in place of a GA decision (PM-FEE-012); none otherwise. */
    val contractClause: ContractClauseBasis? = null,
)

/** What a charge line names as the ground of its amount: the GA decision, or the contract and its clause (PM-FEE-012). */
// Rule: PM-FEE-012
fun TariffVersionView.basisRef(): String =
    decisionId ?: contractClause!!.let { contractBasisRef(it.contractId, it.clauseRef) }

internal fun contractBasisRef(contractId: UUID, clauseRef: String) = "contract:$contractId#$clauseRef"

/** The adopted tariff as stored in the row's `lines` column; a row recorded before CHG-BIZ reads with no multiples. */
data class AdoptedTariff(val lines: List<AdoptedLine>, val consumption: List<MeteredPrice>, val businessMultiples: List<UnitMultiple> = emptyList(), val absentShare: String? = null)

/**
 * Mapped unqualified; the search_path resolves `tariff_version` to `money.tariff_version`. Never altered. A version
 * recorded since FUND-02 carries its [basis] — what it was checked against, the fund's floor included (PM-FUND-002) —
 * its hash and the law and engine versions that read it; one recorded before has none.
 */
@Table("tariff_version")
data class TariffVersionRow(
    @Id val id: UUID,
    val entranceId: UUID,
    val decisionId: String?,
    val validFrom: LocalDate,
    val validTo: LocalDate?,
    val lines: JsonbValue,
    val basis: JsonbValue? = null,
    val basisHash: String? = null,
    val lawVersion: String? = null,
    val engineVersion: String? = null,
    val contractClauseRef: String? = null,
    val contractId: UUID? = null,
    val contractHash: String? = null,
) {
    /** What this version's charge lines name as their ground (PM-FEE-012). */
    internal fun basisRef(): String = decisionId ?: contractBasisRef(contractId!!, contractClauseRef!!)
}

interface TariffVersionRepository : ListCrudRepository<TariffVersionRow, UUID> {
    fun findByEntranceId(entranceId: UUID): List<TariffVersionRow>
}

class TariffVersionConflict(message: String) : RuntimeException(message)

/** A management or maintenance key other than per person with no decision that carried it → 409 naming PM-FEE-003. */
class SplitKeyNotCarried(message: String) : RuntimeException(message)

/** The item type under which the assembly splits running costs (чл. 17 ал. 2 т. 8), as an agenda item names it. */
internal const val RUNNING_COST_SPLIT = "RUNNING_COST_SPLIT"

/**
 * Rule: PM-FEE-012 — the version in force for [period]: the one begun latest on or before it, unless its own
 * `validTo` has passed. A later version ends an earlier one; nothing falls back to it (ADR-001, dated data).
 */
// Rule: PM-FEE-012
fun inForce(versions: List<TariffVersionRow>, period: YearMonth): TariffVersionRow? =
    versions.filter { it.validFrom <= period.atDay(1) }.maxByOrNull { it.validFrom }
        ?.takeIf { it.validTo == null || it.validTo >= period.atDay(1) }

@Service
class TariffVersions(
    private val versions: TariffVersionRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val decisions: GaDecisions,
    private val json: ObjectMapper,
    private val units: Units,
    private val floors: FundFloors,
    private val contracts: ClosedComplexContracts,
) {
    // Rule: PM-FEE-012, PM-FUND-002
    @Transactional
    fun record(entranceId: UUID, request: RecordTariffVersion): TariffVersionView {
        val from = month(request.validFrom).atDay(1)
        val to = request.validTo?.let { month(it).atEndOfMonth() }
        require(to == null || to >= from) { "a tariff version ends no earlier than it begins: ${request.validTo} is before ${request.validFrom}" }
        require(request.lines.isNotEmpty() || request.consumption.isNotEmpty()) { "a tariff version adopts at least one line or metered price" }
        request.lines.forEach(::check)
        request.consumption.forEach { meteredItem(it.item); require(it.priceMinor >= 0) { "a metered price is not negative" } }
        val clause = groundOf(entranceId, request, from)                                    // Rule: PM-FEE-012, PM-ORG-006
        val ground = request.decisionId ?: contractBasisRef(clause!!.contractId, clause.clauseRef)
        if (versions.findByEntranceId(entranceId).any { it.validFrom == from }) {
            throw TariffVersionConflict("a tariff version of this entrance already begins in ${request.validFrom}; a later one ends it, two never begin together")
        }
        val splitKey = splitKeyBasis(entranceId, request, from)                            // Rule: PM-FEE-002, PM-FEE-003
        requireMultiples(entranceId, request, from)                                        // Rule: PM-FEE-010
        val absentShare = request.absentShare?.let { text ->                              // Rule: PM-FEE-006
            require(request.lines.any { it.key == AllocationKey.PER_PERSON.name }) {
                "a reduced share for absence weighs persons, and this version adopts no per-person line (PM-FEE-006)"
            }
            // its last day too: an open or later end would carry the share past the exemption's repeal
            val last = requireNotNull(to) { "a version with a reduced share for absence states its last month (PM-FEE-006)" }
            absentShareOf(text).also { requireAbsentShare(it, request.decisionId, last.toString()) }.toPlainString()   // a clause sets no share: GA only
        }
        val floor = floors.on(from)                                                        // the version's first day is its legal date (PM-SYS-002)
        val fundFloor = fundFloorBasis(                                                    // Rule: PM-FUND-002
            entranceId, ground, request.lines, floor?.let { units.forEntrance(entranceId, from) }.orEmpty(), from, floor,
        )
        val basis = BasisJson.canonical(
            sortedMapOf(
                "entranceId" to entranceId.toString(), "decisionId" to request.decisionId, "legalDate" to from.toString(),
                "validFrom" to request.validFrom, "validTo" to request.validTo,
                "lines" to request.lines, "consumption" to request.consumption, "fundFloor" to fundFloor,
            ).apply {
                if (splitKey != null) put("splitKey", splitKey)                            // only where one is needed: older bases unchanged
                if (!request.businessMultiples.isNullOrEmpty()) put("businessMultiples", request.businessMultiples.sortedBy { it.unitId })   // Rule: PM-FEE-010, PM-FEE-014
                if (absentShare != null) put("absentShare", absentShare)                  // Rule: PM-FEE-006, PM-FEE-014
                if (clause != null) put("contractClause", clause)                          // Rule: PM-FEE-012 — in place of decisionId
            },
        )
        val row = TariffVersionRow(
            UUID.randomUUID(), entranceId, request.decisionId, from, to,
            JsonbValue(json.writeValueAsString(AdoptedTariff(request.lines, request.consumption, request.businessMultiples.orEmpty(), absentShare))),
            JsonbValue(basis), BasisJson.hash(basis), CATALOGUE_VERSION, ENGINE_VERSION,
            clause?.clauseRef, clause?.contractId, clause?.contractHash,
        )
        aggregates.insert(row)
        return row.view()
    }

    /**
     * What sets the amounts: a passed GA decision of the entrance, not superseded by a correction (DEC-02) — or, for a
     * CLOSED_COMPLEX entrance only, a clause recorded on its registered management contract in force on the version's
     * first day, as registry answers it (PM-ORG-006). Exactly one. The clause is recorded, never read: whoever recorded it
     * answers for it. Catalogue v1.10, the owner's assumption A3, released without legal sign-off — not counsel's answer.
     * Returns the clause basis, or null for a GA decision.
     */
    // Rule: PM-FEE-012
    // Rule: PM-ORG-006
    private fun groundOf(entranceId: UUID, request: RecordTariffVersion, from: LocalDate): ContractClauseBasis? {
        val clauseRef = request.contractClause?.trim()
        require((request.decisionId == null) != (clauseRef == null)) {
            "a tariff version rests on a passed GA decision or, for a closed complex, on a clause of its registered contract — exactly one (PM-FEE-012)"
        }
        if (clauseRef == null) {
            val decisionId = request.decisionId!!
            require(decisions.passed(entranceId, decisionId)) {
                "no passed GA decision of this entrance is $decisionId: no tariff is recorded without one (PM-FEE-012)"
            }
            decisions.supersededBy(entranceId, decisionId)?.let { correction ->          // a tariff rests on the decision in force (DEC-02)
                throw IllegalArgumentException("decision $decisionId is superseded by its correction $correction: record the version under $correction (PM-FEE-012)")
            }
            return null
        }
        require(clauseRef.isNotEmpty()) { "a contract clause is named by its reference (PM-FEE-012)" }
        val answer = contracts.clauseInForce(entranceId, from, clauseRef)
        val found = answer.clause ?: throw IllegalArgumentException(
            "no clause $clauseRef of a registered contract in force on $from (${answer.reason}): only a closed complex with a registered " +
                "management contract in force on the version's first day may rest a tariff on its clause; every other entrance needs a GA decision (PM-FEE-012)",
        )
        require(found.subject == ContractClauseSubject.CHARGE_AMOUNT) { "clause $clauseRef does not set the amount of the charges (PM-FEE-012)" }
        require(request.businessMultiples.isNullOrEmpty()) {
            "a business multiple is set by a GA decision, and this version rests on a contract clause: record it under a GA decision (PM-FEE-010, PM-ORG-006)"
        }
        return ContractClauseBasis(found.clauseRef, found.contractId, found.documentHash)
    }

    /**
     * A version in force once the law binds the running-cost split to a majority (чл. 17 ал. 2 т. 8, the law row's own
     * date) whose management or maintenance line takes a key other than per person (PM-FEE-002's default) rests on a
     * passed decision of type [RUNNING_COST_SPLIT] that is shown to have met that majority — a sitting's counted tally, or
     * a paper protocol's stated parts in favour; a typed paper record without them does not show it. That decision is
     * [RecordTariffVersion.keyDecisionId], else the version's own. Before that date, or with per-person keys only, none
     * is asked and none is kept. Otherwise a [SplitKeyNotCarried]; what it rests on is kept in the basis.
     */
    // Rule: PM-FEE-002
    // Rule: PM-FEE-003
    private fun splitKeyBasis(entranceId: UUID, request: RecordTariffVersion, from: LocalDate): Map<String, String>? {
        val keyed = request.lines.filter { line ->
            val stream = CostStream.valueOf(line.stream)
            keyIsChangeableByAssembly(stream) && line.key != defaultKey(stream).name
        }
        if (keyed.isEmpty()) {
            require(request.keyDecisionId == null) { "every management and maintenance line keys per person: a key decision is not cited (PM-FEE-002)" }
            return null
        }
        val rule = try {
            majorityRuleOn(RUNNING_COST_SPLIT, from.toString())
        } catch (e: MajorityNotInForce) {
            if (request.keyDecisionId != null) throw IllegalArgumentException("no majority binds a split key on ${request.validFrom}: a key decision is not cited (PM-FEE-003)")
            return null                                                                    // earlier versions as they were
        }
        val keyDecision = request.keyDecisionId ?: request.decisionId
            ?: throw SplitKeyNotCarried(                                                   // a clause basis keys per person unless a GA decision carried the split (PM-ORG-006)
                "${keyed.joinToString { "${it.stream} ${it.key}" }}: a key other than per person rests on a passed $RUNNING_COST_SPLIT decision shown to meet ${rule.id}; " +
                    "a version on a contract clause cites it as keyDecisionId (PM-FEE-003)",
            )
        decisions.supersededBy(entranceId, keyDecision)?.let { correction ->
            throw IllegalArgumentException("decision $keyDecision is superseded by its correction $correction: cite $correction (PM-FEE-003)")
        }
        val met = if (decisions.itemType(entranceId, keyDecision) == RUNNING_COST_SPLIT) decisions.itemMajority(entranceId, keyDecision) else null
        if (met?.substringBefore('@') != RUNNING_COST_SPLIT) {
            val lines = keyed.joinToString { "${it.stream} ${it.key}" }
            throw SplitKeyNotCarried(
                "$lines: a key other than per person rests on a passed $RUNNING_COST_SPLIT decision shown to meet ${rule.id} " +
                    "(${rule.comparison.name.lowercase().replace('_', ' ')} ${rule.thresholdPct}% of ${rule.denominator.name.lowercase()} ideal parts) — " +
                    "a sitting's counted result, or a paper protocol stating the parts in favour; $keyDecision is not one (PM-FEE-003)",
            )
        }
        return sortedMapOf("decisionId" to keyDecision, "majorityRuleId" to met)
    }

    /**
     * The multiples a version adopts (чл. 51 ал. 5): each is set by the version's own decision — the passed decision that
     * sets the amounts (PM-FEE-012), so no unrelated decision is cited for the figure — for a unit of this entrance that
     * is in business use reached through the common parts on the version's first day (a separate street entrance pays
     * the standard rate), once per unit, inside the law's range on that day, and only beside a management or
     * maintenance line it multiplies. A multiple no unit would pay is refused, never frozen into the record.
     */
    // Rule: PM-FEE-010
    private fun requireMultiples(entranceId: UUID, request: RecordTariffVersion, from: LocalDate) {
        val multiples = request.businessMultiples.orEmpty()
        if (multiples.isEmpty()) return
        require(request.lines.any { it.stream != CostStream.REPAIR_FUND.name }) {
            "a business multiple applies to management and maintenance only, and this version adopts none of them (PM-FEE-010)"
        }
        val byId = units.forEntrance(entranceId, from).associateBy { it.unitId.toString() }
        require(multiples.map { it.unitId }.toSet().size == multiples.size) { "a business unit's multiple is set once per version (PM-FEE-010)" }
        for (m in multiples) {
            val unit = byId[m.unitId] ?: throw IllegalArgumentException("unit ${m.unitId} is not a unit of this entrance (PM-FEE-010)")
            require(unit.businessUse && !unit.separateEntrance) {
                "${unit.designation} is not in business use reached through the common parts: it pays the standard rate, " +
                    "and no multiple is set for it (PM-FEE-010)"
            }
            requireBusinessMultiple(m.multiple, from.toString())
        }
    }

    /** The entrance's versions, the latest begun first — or, for a [period], only the one in force then; each says whether its decision was corrected. */
    // Rule: PM-FEE-012
    fun list(entranceId: UUID, period: String?): List<TariffVersionView> {
        val all = versions.findByEntranceId(entranceId)
        val shown = if (period == null) all.sortedByDescending { it.validFrom } else listOfNotNull(inForce(all, month(period)))
        return shown.map { it.view() }
    }

    private fun TariffVersionRow.view(): TariffVersionView {
        val tariff = json.readValue<AdoptedTariff>(lines.json)
        return TariffVersionView(
            id, decisionId, YearMonth.from(validFrom).toString(), validTo?.let { YearMonth.from(it).toString() }, tariff.lines, tariff.consumption,
            decisionId?.let { decisions.supersededBy(entranceId, it) },                     // Rule: PM-FEE-012 — said, never rewritten (PM-SEC-004)
            tariff.businessMultiples,
            tariff.absentShare,
            contractClauseRef?.let { ContractClauseBasis(it, contractId!!, contractHash!!) },
        )
    }

    private fun month(text: String): YearMonth =
        runCatching { YearMonth.parse(text) }.getOrNull() ?: throw IllegalArgumentException("a month is YYYY-MM, not $text")

    private fun check(line: AdoptedLine) {
        val stream = CostStream.entries.firstOrNull { it.name == line.stream }
            ?: throw IllegalArgumentException("a stream is ${CostStream.entries.joinToString(" or ")}, not ${line.stream}")
        val keys = AllocationKey.entries - AllocationKey.METERED
        require(keys.any { it.name == line.key }) { "a tariff line's key is ${keys.joinToString(" or ")}, not ${line.key}" }
        require((line.rateMinor == null) != (line.totalMinor == null)) { "a tariff line has a rate or a total, exactly one" }
        require((line.rateMinor ?: line.totalMinor!!) >= 0) { "a tariff line's amount is not negative" }
        line.item?.let { name ->
            val item = CostItem.entries.firstOrNull { !it.metered && it.name == name }
                ?: throw IllegalArgumentException("a line's item is ${CostItem.entries.filterNot { it.metered }.joinToString(" or ")}, not $name")
            require(item.stream == stream) { "$name is a ${item.stream} cost, not $stream (PM-FEE-011)" }
        }
    }
}

/** Rule: PM-FEE-012 — an entrance's tariff versions, recorded and read by who keeps its accounts (PM-SEC-001). */
@RestController
@RequestMapping("/api/money/entrances/{entranceId}/tariff-versions")
class TariffVersionController(private val tariffs: TariffVersions, private val access: MoneyAccess, private val who: WhoAsks) {

    // Rule: PM-FEE-012
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun record(@PathVariable entranceId: UUID, @RequestBody request: RecordTariffVersion, signedIn: JwtAuthenticationToken?): TariffVersionView {
        access.keep(entranceId, who.of(signedIn))                                         // Rule: PM-SEC-001
        return tariffs.record(entranceId, request)
    }

    // Rule: PM-FEE-012
    @GetMapping
    fun list(@PathVariable entranceId: UUID, @RequestParam(required = false) period: String?, signedIn: JwtAuthenticationToken?): List<TariffVersionView> {
        access.keep(entranceId, who.of(signedIn))                                         // Rule: PM-SEC-001
        return tariffs.list(entranceId, period)
    }

    /** No passed decision of the entrance, a decision a correction superseded, a malformed month, or a malformed line → 400. */
    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, Any?> = mapOf("error" to (e.message ?: "invalid tariff version"))   // one 400 shape with the floor's

    /** A fund contribution that leaves a unit below the floor → 400, with the floor shown (PM-FUND-002). */
    @ExceptionHandler(FundBelowFloor::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onBelowFloor(e: FundBelowFloor): Map<String, Any?> = e.shown

    /** A version already begins that month, or the table's unique key on a raced one → 409. Any other integrity violation is not this. */
    @ExceptionHandler(TariffVersionConflict::class, DuplicateKeyException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: RuntimeException): Map<String, String> =
        mapOf("error" to ((e as? TariffVersionConflict)?.message ?: "a tariff version of this entrance already begins that month"))

    /** A split key other than per person with no decision that carried it → 409 naming PM-FEE-003. */
    // Rule: PM-FEE-003
    @ExceptionHandler(SplitKeyNotCarried::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onKeyNotCarried(e: SplitKeyNotCarried): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to "PM-FEE-003")
}
