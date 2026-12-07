package zues.app.compliance

import org.springframework.data.repository.Repository
import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.assembly.HeldInYear
import zues.app.assembly.YearlyAssembly
import zues.app.identity_org.HouseRulesReading
import zues.app.identity_org.HouseRulesVersion
import zues.app.identity_org.MandateStanding
import zues.app.identity_org.StandingKind
import zues.app.identity_org.StandingMandate
import zues.app.identity_org.WhoAsks
import zues.app.money.FundAdequacies
import zues.app.money.FundAdequacy
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.app.policy.Role
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/** How one check of the legal health stands: met by the rule it reads, not met, or not answerable yet — never guessed met. */
enum class CheckState { MET, NOT_MET, UNKNOWN }

/** The six checks PM-SYS-008 names, in its order. */
enum class HealthCheck { OVERDUE_FILINGS, INTERNAL_RULES, EXPIRED_MANDATES, TECHNICAL_PASSPORT, FUND_ADEQUACY, GA_CADENCE }

/** One check on a day: its state, why, in words, and the rule that decides it. */
data class CheckResult(val check: HealthCheck, val state: CheckState, val reason: String, val rule: String)

/**
 * An entrance's legal health on a day (Rule: PM-SYS-008): the six checks, and the one number — [met] of [of] — a manager
 * acts on. No weights and no threshold: a check counts only when MET. Derived on every read; nothing is stored.
 */
data class LegalHealth(val entranceId: UUID, val on: LocalDate, val met: Int, val of: Int, val unknown: Int, val score: String, val checks: List<CheckResult>)

/** What the checks read, gathered from the modules that hold it. A null is "nothing on record to read". */
data class HealthInputs(
    val lastSweptOn: LocalDate?,
    val tasks: List<TaskOnDay>,
    val heldThisYear: HeldInYear,
    val houseRules: HouseRulesVersion?,
    val mandates: List<StandingMandate>,
    val adequacy: FundAdequacy?,
)

// Rule: PM-SYS-008
fun legalHealth(entranceId: UUID, on: LocalDate, inputs: HealthInputs): LegalHealth {
    val checks = listOf(
        overdueFilings(inputs.lastSweptOn.takeIf { swept(inputs) }, inputs.tasks),
        internalRules(inputs.houseRules, on),
        expiredMandates(inputs.mandates),
        technicalPassport(),
        fundAdequacy(inputs.adequacy),
        gaCadence(inputs.lastSweptOn, inputs.tasks, inputs.heldThisYear),
    )
    val met = checks.count { it.state == CheckState.MET }
    return LegalHealth(entranceId, on, met, checks.size, checks.count { it.state == CheckState.UNKNOWN }, "$met of ${checks.size} met", checks)
}

/**
 * Whether the sweep has reached this entrance: it raises the year's assembly task in every entrance it sweeps unless the
 * assembly is already held — so an entrance registered since the last run, with neither, is not yet swept.
 */
private fun swept(inputs: HealthInputs) =
    inputs.lastSweptOn != null && (inputs.heldThisYear.met || inputs.tasks.any { it.task.ruleId == ComplianceSweep.GA_YEARLY })

/** The sweep's statutory tasks overdue on the day — but the year's assembly, which is [gaCadence]'s, so it is not counted twice. */
// Rule: PM-SYS-008, PM-SYS-011
fun overdueFilings(lastSweptOn: LocalDate?, tasks: List<TaskOnDay>): CheckResult {
    val rule = "PM-SYS-011"
    if (lastSweptOn == null) return CheckResult(HealthCheck.OVERDUE_FILINGS, CheckState.UNKNOWN, "the compliance sweep has not reached this entrance yet", rule)
    val overdue = tasks.filter { it.state == TaskState.OVERDUE && it.task.ruleId != ComplianceSweep.GA_YEARLY }
    if (overdue.isEmpty()) return CheckResult(HealthCheck.OVERDUE_FILINGS, CheckState.MET, "no statutory task overdue, as last swept on $lastSweptOn", rule)
    val listed = overdue.joinToString("; ") { "${it.task.ruleId} due ${it.task.dueOn}" }
    return CheckResult(HealthCheck.OVERDUE_FILINGS, CheckState.NOT_MET, "${overdue.size} statutory task(s) overdue: $listed", rule)
}

/** The internal rules in force on the day; their absence is a breach. */
// Rule: PM-SYS-008, PM-GOV-016
fun internalRules(inForce: HouseRulesVersion?, on: LocalDate): CheckResult =
    if (inForce == null) CheckResult(HealthCheck.INTERNAL_RULES, CheckState.NOT_MET, "no internal rules are in force on $on", "PM-GOV-016")
    else CheckResult(HealthCheck.INTERNAL_RULES, CheckState.MET, "version ${inForce.number} is in force from ${inForce.inForceFrom}", "PM-GOV-016")

/**
 * The mandates in force on the day: not met where a manager's or a board member's term has run out and the holder is acting
 * past it; unknown where neither a manager nor a board holds a mandate in force on record, as there is nothing to read.
 */
// Rule: PM-SYS-008, PM-GOV-004
fun expiredMandates(standing: List<StandingMandate>): CheckResult {
    val rule = "PM-GOV-004"
    val expired = standing.filter { it.standing.kind == StandingKind.EXPIRED_ACTING }
    if (expired.isNotEmpty()) {
        val listed = expired.joinToString("; ") { "${it.role} mandate ${it.mandateId} ran out on ${it.validTo}" }
        return CheckResult(HealthCheck.EXPIRED_MANDATES, CheckState.NOT_MET, "acting past term: $listed", rule)
    }
    if (standing.none { it.role == Role.BM || it.role == Role.MB }) {
        return CheckResult(HealthCheck.EXPIRED_MANDATES, CheckState.UNKNOWN, "no manager's or board member's mandate is in force on record", rule)
    }
    return CheckResult(HealthCheck.EXPIRED_MANDATES, CheckState.MET, "every manager's and board member's mandate in force is within its term", rule)
}

/** The technical passport: no module holds it yet — maintenance waits on ADR-004 — so it cannot be met. */
// Rule: PM-SYS-008, PM-MNT-005
fun technicalPassport(): CheckResult =
    CheckResult(HealthCheck.TECHNICAL_PASSPORT, CheckState.UNKNOWN, "no module holds the technical passport yet (maintenance waits on ADR-004)", "PM-MNT-005")

/** FUND-11's projection: not met where a year is underfunded; unknown with no fund account, or no passport measure to project against. */
// Rule: PM-SYS-008, PM-FUND-011
fun fundAdequacy(adequacy: FundAdequacy?): CheckResult {
    val rule = "PM-FUND-011"
    if (adequacy == null) return CheckResult(HealthCheck.FUND_ADEQUACY, CheckState.UNKNOWN, "the entrance has no fund account on record", rule)
    if (adequacy.measures.isEmpty()) return CheckResult(HealthCheck.FUND_ADEQUACY, CheckState.UNKNOWN, "no passport measure is planned to project the fund against", rule)
    val first = adequacy.firstUnderfundedYear
        ?: return CheckResult(HealthCheck.FUND_ADEQUACY, CheckState.MET, "the fund covers every planned measure from ${adequacy.from}", rule)
    return CheckResult(HealthCheck.FUND_ADEQUACY, CheckState.NOT_MET, "underfunded from $first; largest gap ${adequacy.largestGapMinor} EUR minor units", rule)
}

/**
 * The year's general assembly: not met where a year's task is overdue; met where this year's assembly is held, or its task
 * is still open within the year; unknown where the sweep has not reached the entrance's year.
 */
// Rule: PM-SYS-008, PM-GA-001
fun gaCadence(lastSweptOn: LocalDate?, tasks: List<TaskOnDay>, heldThisYear: HeldInYear): CheckResult {
    val rule = "PM-GA-001"
    val yearly = tasks.filter { it.task.ruleId == ComplianceSweep.GA_YEARLY }
    val overdue = yearly.filter { it.state == TaskState.OVERDUE }
    if (overdue.isNotEmpty()) {
        return CheckResult(HealthCheck.GA_CADENCE, CheckState.NOT_MET, "no assembly held in ${overdue.joinToString(", ") { it.task.subject }}", rule)
    }
    val year = heldThisYear.year
    if (heldThisYear.met) {
        return CheckResult(HealthCheck.GA_CADENCE, CheckState.MET, "held ${heldThisYear.held} of ${heldThisYear.required} in $year, first on ${heldThisYear.firstHeldOn}", rule)
    }
    val open = yearly.firstOrNull { it.task.subject == year.toString() }
        ?: return CheckResult(HealthCheck.GA_CADENCE, CheckState.UNKNOWN, if (lastSweptOn == null) "the compliance sweep has not run yet" else "the sweep holds no task for $year yet", rule)
    return CheckResult(HealthCheck.GA_CADENCE, CheckState.MET, "${heldThisYear.held} of ${heldThisYear.required} held in $year so far; due by ${open.task.dueOn}", rule)
}

interface SweepRunRepository : Repository<SweepRun, UUID> {
    fun findFirstByOrderBySweptOnDesc(): SweepRun?
}

/** The policy refused the reader → 403 naming the rule. */
class LegalHealthForbidden(val ruleId: String) : RuntimeException("an entrance's legal health is read by its manager, board and controller")

/**
 * The legal health of an entrance on the legal today (Rule: PM-SYS-008), read from each module's published answer — the
 * sweep's tasks, assembly's year, identity-org's internal rules and mandates, money's fund projection. Compliance
 * reporting: read by those who read the entrance's deviations (PM-SYS-006) — its manager, board and controller.
 */
@Service
class LegalHealthReading(
    private val sweep: ComplianceSweep,
    private val runs: SweepRunRepository,
    private val yearly: YearlyAssembly,
    private val houseRules: HouseRulesReading,
    private val mandates: MandateStanding,
    private val adequacies: FundAdequacies,
    private val policy: Policy,
    private val clock: Clock,
) {
    // Rule: PM-SYS-008
    // Rule: PM-GOV-008
    fun of(entranceId: UUID, who: Asking): LegalHealth {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))               // the legal today (PM-SYS-004)
        val decision = policy.decide(who, Action.READ_DEVIATIONS, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed) throw LegalHealthForbidden(decision.ruleId)
        val adequacy = try {
            adequacies.project(entranceId)
        } catch (e: NoSuchElementException) {
            null                                                                  // no fund account on record
        }
        val inputs = HealthInputs(
            runs.findFirstByOrderBySweptOnDesc()?.sweptOn,
            sweep.of(entranceId, today),
            yearly.heldIn(entranceId, today.year),
            houseRules.inForceOn(entranceId, today),
            mandates.of(entranceId, today),
            adequacy,
        )
        return legalHealth(entranceId, today, inputs)
    }
}

@RestController
class LegalHealthController(private val health: LegalHealthReading, private val who: WhoAsks) {
    /** The entrance's legal health today: six checks and "N of 6 met" (PM-SYS-008); 403 to anyone but its manager, board and controller. */
    // Rule: PM-SYS-008
    // Rule: PM-GOV-008
    @GetMapping("/api/compliance/entrances/{entranceId}/health")
    fun health(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): LegalHealth = health.of(entranceId, who.of(signedIn))

    @ExceptionHandler(LegalHealthForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: LegalHealthForbidden): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId)
}
