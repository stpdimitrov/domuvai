package zues.app.compliance

import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.EntranceScope
import zues.app.identity_org.Deployment
import zues.app.identity_org.DeploymentFeature
import zues.app.identity_org.MandateStanding
import zues.app.identity_org.NotInThisDeployment
import zues.app.identity_org.StandingKind
import zues.app.identity_org.StandingMandate
import zues.app.identity_org.WhoAsks
import zues.app.money.Ageing
import zues.app.money.ArrearsService
import zues.app.money.FundBelowFloor
import zues.app.money.FundFloors
import zues.app.money.TariffVersions
import zues.app.money.basisRef
import zues.app.money.fundFloorBasis
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.app.policy.Role
import zues.app.registry.RegistryService
import zues.app.registry.Units
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.time.Clock
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/** The entrance's breached statutory tasks on the day (PM-SYS-011): how many, the oldest due day, and the versions that raised them. */
data class OverdueFilings(val count: Int, val oldestDueOn: LocalDate?, val lawVersions: List<String>, val engineVersions: List<String>)

/**
 * A mandate of an office that ends within the asked month, or is held past its term: which, whose office, its last day
 * — the day before `validTo`, which is the first day outside it — and how it stands.
 */
data class EndingMandate(val mandateId: UUID, val role: Role, val lastDay: LocalDate, val standing: StandingKind)

/** The mandates of the entrance's offices ending in the current Sofia month or acting past their term (PM-GOV-004's standing, as identity-org gives it). */
data class ExpiringMandates(val month: YearMonth, val count: Int, val mandates: List<EndingMandate>)

/** The fund-floor check (PM-FUND-002) of the tariff in force, worst first: BELOW, then NOT_CHECKED, then MET — the ranking's order. */
enum class FloorState { BELOW, NOT_CHECKED, MET }

/** The fund-floor check on the day, as money's own check answers it; [note] says why it was not checked. No figure is made up here. */
data class FundFloorStanding(val state: FloorState, val note: String?, val lawVersion: String?, val engineVersion: String?)

/**
 * The entrance's debt fallen due by the day, in EUR minor units, from money's arrears read — this entrance's alone. Every
 * band but CURRENT: the 0-30 band holds a debt due today too, so this is "due", not "past due".
 */
data class EntranceDueDebt(val dueMinor: Long)

/** The four facts, by the name a row's [RiskRow.unknown] uses. */
enum class RiskFact { OVERDUE_FILINGS, EXPIRING_MANDATES, FUND_FLOOR, ARREARS }

/** A fact that could not be read for this row, and why: the row stays, the fact is unknown — never read as safe. */
data class UnknownFact(val fact: RiskFact, val reason: String)

/** One entrance's row: four facts, each the owning module's answer for this entrance alone (PM-PMC-007/008); a null fact is in [unknown]. */
data class RiskRow(
    val rank: Int,
    val entranceId: UUID,
    val label: String,
    val overdueFilings: OverdueFilings?,
    val expiringMandates: ExpiringMandates?,
    val fundFloor: FundFloorStanding?,
    val arrears: EntranceDueDebt?,
    val unknown: List<UnknownFact> = emptyList(),
)

/** The firm person's board on the legal today: their entrances ranked, and the matrix version that admitted each. No total across rows. */
data class RiskBoard(val on: LocalDate, val matrixVersion: Int, val rows: List<RiskRow>)

/** Riskier first: an unknown fact ranks ahead of every known one, as it cannot be shown safe; then the larger. */
private fun <T : Comparable<T>> riskierFirst(key: (RiskRow) -> T?): Comparator<RiskRow> =
    compareBy<RiskRow> { if (key(it) == null) 0 else 1 }.thenComparator { a, b -> key(b)?.let { y -> key(a)?.let { x -> y.compareTo(x) } } ?: 0 }

/**
 * The ranking (Rule: PM-PMC-011): lexicographic in the rule's order — overdue filings, then expiring mandates, then fund
 * adequacy (BELOW before NOT_CHECKED before MET), then arrears — each the larger first, an unknown fact ahead of any
 * known. No weights: a weight would be an invented number. A full tie falls to the entrance id, so the order is stable.
 */
// Rule: PM-PMC-011
val RISK_ORDER: Comparator<RiskRow> = riskierFirst { it.overdueFilings?.count }
    .then(riskierFirst { it.expiringMandates?.count })
    .then(riskierFirst { row -> row.fundFloor?.let { FloorState.entries.size - it.state.ordinal } })
    .then(riskierFirst { it.arrears?.dueMinor })
    .thenBy { it.entranceId }

// Rule: PM-PMC-011
fun ranked(rows: List<RiskRow>): List<RiskRow> = rows.sortedWith(RISK_ORDER).mapIndexed { i, row -> row.copy(rank = i + 1) }

/** The breached tasks of the day — overdue, or an open insurance task (as [breached] reads it) — counted and dated. */
// Rule: PM-PMC-011, PM-SYS-011
fun breachedFilings(tasks: List<TaskOnDay>): OverdueFilings {
    val overdue = tasks.filter(::breached)
    return OverdueFilings(
        overdue.size, overdue.minOfOrNull { it.task.dueOn },
        overdue.map { it.task.lawVersion }.distinct().sorted(), overdue.map { it.task.engineVersion }.distinct().sorted(),
    )
}

/**
 * The standing mandates whose last day — the day before `validTo`, the first day outside the term — falls in [today]'s
 * calendar month, and every one held past its term (EXPIRED_ACTING), whenever it ended. One ending next month is not counted.
 */
// Rule: PM-PMC-011, PM-GOV-004
fun expiringMandates(standing: List<StandingMandate>, today: LocalDate): ExpiringMandates {
    val month = YearMonth.from(today)
    val ending = standing
        .filter { YearMonth.from(it.validTo.minusDays(1)) == month || it.standing.kind == StandingKind.EXPIRED_ACTING }
        .sortedWith(compareBy({ it.validTo }, { it.mandateId }))
    return ExpiringMandates(month, ending.size, ending.map { EndingMandate(it.mandateId, it.role, it.validTo.minusDays(1), it.standing.kind) })
}

/** The policy refused the reader in every entrance → 403 naming the rule. */
class RiskBoardForbidden(val ruleId: String) : RuntimeException("the risk board is read by a firm's staff member, for the entrances they are assigned to")

/**
 * A firm person's portfolio risk board (Rule: PM-PMC-011) — a professional deployment's (PM-PMC-014). Each entrance on
 * record passes the policy on its own (READ_RISK_BOARD: PMC_STAFF, derived from an assignment under the firm's mandate in
 * force, PM-PMC-007, and only where the mandate's checklist delegates it, PM-PMC-005), and is read in its own scope only: the sweep's tasks, identity-org's mandates, money's fund-floor
 * check and arrears, each through its published API. It ranks entrances; it never adds one's figure to another's (PM-PMC-008).
 */
@Service
class RiskBoardReading(
    private val sweep: ComplianceSweep,
    private val registry: RegistryService,
    private val mandates: MandateStanding,
    private val tariffs: TariffVersions,
    private val floors: FundFloors,
    private val units: Units,
    private val arrears: ArrearsService,
    private val deployment: Deployment,
    private val policy: Policy,
    private val clock: Clock,
) {
    // Rule: PM-PMC-011
    // Rule: PM-PMC-007
    // Rule: PM-PMC-014
    fun of(who: Asking): RiskBoard {
        deployment.require(DeploymentFeature.PROFESSIONAL_MANAGER, "the portfolio risk board")
        val today = LocalDate.parse(toSofiaDate(clock.instant()))               // the legal today (PM-SYS-004)
        val rows = registry.listEntrances().mapNotNull { entrance ->
            EntranceScope.within(EntranceScope.of(entrance.id)) {
                if (!policy.decide(who, Action.READ_RISK_BOARD, Resource.OfEntrance(entrance.id), today).allowed) null
                else {
                    val unknown = mutableListOf<UnknownFact>()
                    fun <T> fact(which: RiskFact, read: () -> T): T? =
                        try { read() } catch (e: RuntimeException) { unknown += UnknownFact(which, e.message ?: e.javaClass.simpleName); null }
                    RiskRow(
                        0, entrance.id, entrance.label,
                        fact(RiskFact.OVERDUE_FILINGS) { breachedFilings(sweep.of(entrance.id, today)) },
                        fact(RiskFact.EXPIRING_MANDATES) { expiringMandates(mandates.of(entrance.id, today), today) },
                        fact(RiskFact.FUND_FLOOR) { fundFloor(entrance.id, today) },
                        fact(RiskFact.ARREARS) { dueDebt(entrance.id, today) },
                        unknown,
                    )
                }
            }
        }
        if (rows.isEmpty()) throw RiskBoardForbidden(Action.READ_RISK_BOARD.governedBy)
        return RiskBoard(today, Policy.MATRIX_VERSION, ranked(rows))
    }

    /**
     * Money's own fund-floor check (PM-FUND-002) of the tariff version in force this month, on the legal today: MET where
     * it checked and passed, BELOW where it refuses, NOT_CHECKED where it could not check — no floor in force, no unit —
     * or where there is no version in force to check. Read under the law and engine in force today.
     */
    /** Every band but CURRENT, summed over the entrance's units: what has fallen due by [today] (the 0-30 band includes today). */
    // Rule: PM-PMC-011
    private fun dueDebt(entranceId: UUID, today: LocalDate) =
        EntranceDueDebt(arrears.forEntrance(entranceId, today).units.sumOf { u -> u.buckets.filter { it.band != Ageing.BANDS.first() }.sumOf { it.amountMinor } })

    // Rule: PM-PMC-011
    // Rule: PM-FUND-002
    // TODO(legal): PM-FUND-002 — the floor's share and the minimum wage are the law module's, unconfirmed; per-unit is the owner's reading (RULES.md §7 Q3)
    private fun fundFloor(entranceId: UUID, today: LocalDate): FundFloorStanding {
        val version = tariffs.list(entranceId, YearMonth.from(today).toString()).firstOrNull()
            ?: return FundFloorStanding(FloorState.NOT_CHECKED, "no tariff version in force in ${YearMonth.from(today)} (PM-FEE-012)", null, null)
        val floor = floors.on(today)
        val checked = try {
            fundFloorBasis(entranceId, version.basisRef(), version.lines, floor?.let { units.forEntrance(entranceId, today) }.orEmpty(), today, floor)
        } catch (e: FundBelowFloor) {
            return FundFloorStanding(FloorState.BELOW, e.message, CATALOGUE_VERSION, ENGINE_VERSION)
        }
        return if (checked["checked"] == true) FundFloorStanding(FloorState.MET, null, CATALOGUE_VERSION, ENGINE_VERSION)
        else FundFloorStanding(FloorState.NOT_CHECKED, checked["note"] as String?, CATALOGUE_VERSION, ENGINE_VERSION)
    }
}

@RestController
class RiskBoardController(private val board: RiskBoardReading, private val who: WhoAsks) {
    /** The firm person's entrances ranked by overdue filings, expiring mandates, fund floor and arrears (PM-PMC-011); 403 with none, 409 self-managed. */
    // Rule: PM-PMC-011
    // Rule: PM-PMC-007
    @GetMapping("/api/compliance/risk-board")
    fun board(signedIn: JwtAuthenticationToken?): RiskBoard = board.of(who.of(signedIn))

    @ExceptionHandler(RiskBoardForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: RiskBoardForbidden): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId)

    /** A self-managed deployment has no firm, so no portfolio → 409, as for every commercial feature. */
    // Rule: PM-PMC-014
    @ExceptionHandler(NotInThisDeployment::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onNotInThisDeployment(e: NotInThisDeployment): Map<String, String> = mapOf("error" to (e.message ?: "not in this deployment"), "rule" to "PM-PMC-014")
}
