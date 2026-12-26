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
import zues.app.money.FundAccountService
import zues.app.money.FundAdequacies
import zues.app.money.FundAdequacy
import zues.app.money.FundPurpose
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.app.policy.Role
import zues.kernel.toSofiaDate
import zues.law.CatalogueSignOff
import zues.law.GazetteSource
import zues.law.SignOff
import zues.law.catalogueSignOff
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/** How one check of the legal health stands: met by the rule it reads, not met, or not answerable yet — never guessed met. */
enum class CheckState { MET, NOT_MET, UNKNOWN }

/** The six checks PM-SYS-008 names, in its order. */
enum class HealthCheck { OVERDUE_FILINGS, INTERNAL_RULES, EXPIRED_MANDATES, TECHNICAL_PASSPORT, FUND_ADEQUACY, GA_CADENCE }

/** One check on a day: its state, why, in Bulgarian words (the console's), and the rule that decides it. */
data class CheckResult(val check: HealthCheck, val state: CheckState, val reason: String, val rule: String)

/**
 * An entrance's legal health on a day (Rule: PM-SYS-008): the six checks, and the one number — [met] of [of] — a manager
 * acts on. No weights and no threshold: a check counts only when MET. Derived on every read; nothing is stored.
 */
data class LegalHealth(val entranceId: UUID, val on: LocalDate, val met: Int, val of: Int, val unknown: Int, val score: String, val checks: List<CheckResult>, val catalogue: CatalogueStanding)

/**
 * The sign-off state of the rule catalogue the checks are read under (Rule: PM-LAW-006), for the screen to flag: the
 * published version, how it was released, and — when approved — who approved it and the ДВ references. The release
 * table's own record stays in the law module.
 */
data class CatalogueStanding(val version: String, val signOff: SignOff, val approvedBy: String?, val approvedOn: LocalDate?, val sources: List<GazetteSource>)

// Rule: PM-LAW-006
fun catalogueStanding(of: CatalogueSignOff = catalogueSignOff()): CatalogueStanding =
    CatalogueStanding(of.version, of.signOff, of.approvedBy, of.approvedOn?.let(LocalDate::parse), of.sources)

/** What the checks read, gathered from the modules that hold it. A null is "nothing on record to read". */
data class HealthInputs(
    val lastSweptOn: LocalDate?,
    val tasks: List<TaskOnDay>,
    val heldThisYear: HeldInYear,
    val houseRules: HouseRulesVersion?,
    val mandates: List<StandingMandate>,
    val adequacy: FundAdequacy?,
    val passport: PassportOnDay,
)

// Rule: PM-SYS-008
fun legalHealth(entranceId: UUID, on: LocalDate, inputs: HealthInputs): LegalHealth {
    val checks = listOf(
        overdueFilings(inputs.lastSweptOn.takeIf { swept(inputs) }, inputs.tasks),
        internalRules(inputs.houseRules, on),
        expiredMandates(inputs.mandates),
        technicalPassport(inputs.passport),
        fundAdequacy(inputs.adequacy),
        gaCadence(inputs.lastSweptOn, inputs.tasks, inputs.heldThisYear),
    )
    val met = checks.count { it.state == CheckState.MET }
    return LegalHealth(entranceId, on, met, checks.size, checks.count { it.state == CheckState.UNKNOWN }, "$met of ${checks.size} met", checks, catalogueStanding())
}

/**
 * Whether the sweep has reached this entrance: it raises the year's assembly task in every entrance it sweeps unless the
 * assembly is already held — so an entrance registered since the last run, with neither, is not yet swept.
 */
private fun swept(inputs: HealthInputs) =
    inputs.lastSweptOn != null && (inputs.heldThisYear.met || inputs.tasks.any { it.task.ruleId == ComplianceSweep.GA_YEARLY })

/**
 * The sweep's statutory tasks overdue on the day — but the year's assembly, which is [gaCadence]'s, so it is not counted
 * twice. An open insurance task (PM-PMC-003) counts from the day it was found, as it is due that day: the firm is
 * NON_COMPLIANT, and the listing names the breach.
 */
// Rule: PM-SYS-008, PM-SYS-011, PM-PMC-003
fun overdueFilings(lastSweptOn: LocalDate?, tasks: List<TaskOnDay>): CheckResult {
    val rule = "PM-SYS-011"
    if (lastSweptOn == null) return CheckResult(HealthCheck.OVERDUE_FILINGS, CheckState.UNKNOWN, "проверката за съответствие още не е достигнала този вход", rule)
    val overdue = tasks.filter { it.task.ruleId != ComplianceSweep.GA_YEARLY && breached(it) }
    if (overdue.isEmpty()) return CheckResult(HealthCheck.OVERDUE_FILINGS, CheckState.MET, "няма просрочено законово задължение към проверката от $lastSweptOn", rule)
    val listed = overdue.joinToString("; ") {
        if (it.task.ruleId == ComplianceSweep.PMC_INSURANCE) insuranceListed(it.task) else "${it.task.ruleId} със срок ${it.task.dueOn}"
    }
    return CheckResult(HealthCheck.OVERDUE_FILINGS, CheckState.NOT_MET, "просрочени законови задължения: ${overdue.size} — $listed", rule)
}

/** An open insurance task in the console's words: the firm non-compliant, the breach named, since the day it was found. */
// Rule: PM-PMC-003
private fun insuranceListed(task: StatutoryTask): String {
    val (mandate, breach) = task.subject.split('/').let { it[0] to it[1] }
    val why = when (breach) {
        "GAP" -> "период без покритие"
        "LATE_CONCLUSION" -> "застраховката не е сключена в срок след удостоверението"
        "LATE_SUBMISSION" -> "застраховката не е представена в срок след сключването"
        else -> breach
    }
    return "${task.ruleId} управляващата фирма (мандат $mandate) не отговаря на изискването за застраховка „Професионална отговорност“ — $why ($breach), от ${task.dueOn}"
}

/** The internal rules in force on the day; their absence is a breach. */
// Rule: PM-SYS-008, PM-GOV-016
fun internalRules(inForce: HouseRulesVersion?, on: LocalDate): CheckResult =
    if (inForce == null) CheckResult(HealthCheck.INTERNAL_RULES, CheckState.NOT_MET, "няма правилник за вътрешния ред в сила към $on", "PM-GOV-016")
    else CheckResult(HealthCheck.INTERNAL_RULES, CheckState.MET, "в сила е версия ${inForce.number} от ${inForce.inForceFrom}", "PM-GOV-016")

/**
 * The mandates in force on the day: not met where a manager's or a board member's term has run out and the holder is acting
 * past it; unknown where neither a manager nor a board holds a mandate in force on record, as there is nothing to read.
 */
// Rule: PM-SYS-008, PM-GOV-004
fun expiredMandates(standing: List<StandingMandate>): CheckResult {
    val rule = "PM-GOV-004"
    val expired = standing.filter { it.standing.kind == StandingKind.EXPIRED_ACTING }
    if (expired.isNotEmpty()) {
        val listed = expired.joinToString("; ") { "${office(it.role)} — мандат ${it.mandateId}, изтекъл на ${it.validTo}" }
        return CheckResult(HealthCheck.EXPIRED_MANDATES, CheckState.NOT_MET, "действа след изтичане на мандата: $listed", rule)
    }
    if (standing.none { it.role == Role.BM || it.role == Role.MB }) {
        return CheckResult(HealthCheck.EXPIRED_MANDATES, CheckState.UNKNOWN, "няма вписан действащ мандат на управител или член на управителния съвет", rule)
    }
    return CheckResult(HealthCheck.EXPIRED_MANDATES, CheckState.MET, "всеки действащ мандат на управител и член на управителния съвет е в срок", rule)
}

/** The office a mandate holds, in the console's words. */
private fun office(role: Role) = when (role) {
    Role.BM -> "управител"
    Role.MB -> "член на управителния съвет"
    Role.CTL -> "контрольор"
    Role.CSH -> "касиер"
    else -> role.name
}

/**
 * The technical passport on the day, as maintenance records it: met while the current passport is valid; not met with
 * none, or once the validity it states has run out. A valid passport's overdue measure is not counted here — it is a
 * scheduled task, so [overdueFilings] already names it, and it is not counted twice.
 */
// Rule: PM-SYS-008, PM-MNT-005
fun technicalPassport(passport: PassportOnDay): CheckResult {
    val rule = "PM-MNT-005"
    return when (passport.state) {
        PassportState.VALID -> CheckResult(HealthCheck.TECHNICAL_PASSPORT, CheckState.MET,
            passport.validUntil?.let { "техническият паспорт е валиден до $it" } ?: "има технически паспорт; в него не е посочен срок на валидност", rule)
        PassportState.NONE -> CheckResult(HealthCheck.TECHNICAL_PASSPORT, CheckState.NOT_MET, "няма технически паспорт към ${passport.on}", rule)
        PassportState.EXPIRED -> CheckResult(HealthCheck.TECHNICAL_PASSPORT, CheckState.NOT_MET, "техническият паспорт е изтекъл — валиден беше до ${passport.validUntil}", rule)
    }
}

/**
 * FUND-11's projection: not met where a year is underfunded; unknown with no passport measure to project against. An
 * entrance with no fund account on record ([adequacy] null) has no fund at all: not met, flagged under PM-FUND-001 —
 * the fund is mandatory, so its absence is a breach, never an unknown.
 */
// Rule: PM-SYS-008, PM-FUND-011
// Rule: PM-FUND-001
fun fundAdequacy(adequacy: FundAdequacy?): CheckResult {
    val rule = "PM-FUND-011"
    if (adequacy == null) return CheckResult(HealthCheck.FUND_ADEQUACY, CheckState.NOT_MET, "входът няма вписана сметка на фонда „Ремонт и обновяване“", "PM-FUND-001")
    if (adequacy.measures.isEmpty()) return CheckResult(HealthCheck.FUND_ADEQUACY, CheckState.UNKNOWN, "няма планирана мярка от паспорта, спрямо която да се прогнозира фондът", rule)
    val first = adequacy.firstUnderfundedYear
        ?: return CheckResult(HealthCheck.FUND_ADEQUACY, CheckState.MET, "фондът покрива всяка планирана мярка от ${adequacy.from}", rule)
    return CheckResult(HealthCheck.FUND_ADEQUACY, CheckState.NOT_MET, "фондът не стига от $first; най-голям недостиг ${adequacy.largestGapMinor} евроцента", rule)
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
        return CheckResult(HealthCheck.GA_CADENCE, CheckState.NOT_MET, "не е проведено общо събрание през ${overdue.joinToString(", ") { it.task.subject }}", rule)
    }
    val year = heldThisYear.year
    if (heldThisYear.met) {
        return CheckResult(HealthCheck.GA_CADENCE, CheckState.MET, "проведени ${heldThisYear.held} от ${heldThisYear.required} през $year, първото на ${heldThisYear.firstHeldOn}", rule)
    }
    val open = yearly.firstOrNull { it.task.subject == year.toString() }
        ?: return CheckResult(HealthCheck.GA_CADENCE, CheckState.UNKNOWN, if (lastSweptOn == null) "проверката за съответствие още не е изпълнявана" else "проверката още няма задача за $year", rule)
    return CheckResult(HealthCheck.GA_CADENCE, CheckState.MET, "проведени ${heldThisYear.held} от ${heldThisYear.required} през $year досега; срок до ${open.task.dueOn}", rule)
}

interface SweepRunRepository : Repository<SweepRun, UUID> {
    fun findFirstByOrderBySweptOnDesc(): SweepRun?
}

/** The policy refused the reader → 403 naming the rule. */
class LegalHealthForbidden(val ruleId: String) : RuntimeException("an entrance's legal health is read by its manager, board and controller")

/**
 * The legal health of an entrance on the legal today (Rule: PM-SYS-008), read from each module's published answer — the
 * sweep's tasks, assembly's year, identity-org's internal rules and mandates, maintenance's passport (through
 * [PassportStandingSource]), money's fund projection — each on the same legal today. Compliance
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
    private val fundAccounts: FundAccountService,
    private val passports: PassportStandingSource,
    private val policy: Policy,
    private val clock: Clock,
) {
    // Rule: PM-SYS-008
    // Rule: PM-GOV-008
    fun of(entranceId: UUID, who: Asking): LegalHealth {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))               // the legal today (PM-SYS-004)
        val decision = policy.decide(who, Action.READ_DEVIATIONS, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed) throw LegalHealthForbidden(decision.ruleId)
        // Rule: PM-FUND-001 — no repair and renewal account on record is no fund: nothing to project, and flagged
        val adequacy = if (fundAccounts.list(entranceId).none { it.purpose == FundPurpose.REPAIR_RENEWAL.name }) null else adequacies.project(entranceId)
        val inputs = HealthInputs(
            runs.findFirstByOrderBySweptOnDesc()?.sweptOn,
            sweep.of(entranceId, today),
            yearly.heldIn(entranceId, today.year),
            houseRules.inForceOn(entranceId, today),
            mandates.of(entranceId, today),
            adequacy,
            passports.standingOn(entranceId, today),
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
