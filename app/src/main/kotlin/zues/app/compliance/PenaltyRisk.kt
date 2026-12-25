package zues.app.compliance

import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.WhoAsks
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.FineRange
import zues.law.PenaltyProvision
import zues.law.PenaltyProvision.ART_55_3_ENTITY
import zues.law.PenaltyProvision.ART_55_3_PERSON
import zues.law.PenaltyProvision.ART_55_4
import zues.law.PenaltyProvision.ART_55_4_REPEAT
import zues.law.PenaltyProvision.ART_56_2
import zues.law.PenaltyProvision.ART_56_3
import zues.law.PenaltyProvision.ART_56V
import zues.law.fineRangeOn
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/**
 * Which penalty provisions an obligation the sweep tracks falls under, as RULES §6 ("Sanctions exposure") cites it
 * (Rule: PM-SYS-009). [source] is §6's row, quoted, or why there is none; no [provisions] is unmapped — never guessed.
 */
data class PenaltyMapping(val provisions: List<PenaltyProvision>, val source: String)

/** How exposed an obligation is on a day: not breached; breached and unmapped; breached, its range unsourced; or a range. */
enum class Exposure { NOT_OVERDUE, UNMAPPED, AWAITING_VALUE, RANGE }

/** One obligation's risk on a day (Rule: PM-SYS-009). [minMinor]/[maxMinor] are EUR minor units, set only with RANGE. */
data class ObligationRisk(
    val ruleId: String,
    val overdue: Boolean,
    val overdueSubjects: List<String>,
    val provisions: List<String>,
    val source: String,
    val exposure: Exposure,
    val minMinor: Long?,
    val maxMinor: Long?,
    val rangeSources: List<String>,
    val note: String,
)

/** The register of an entrance on a day: one row per obligation the sweep tracks, in the sweep's order. */
data class PenaltyRiskRegister(val entranceId: UUID, val on: LocalDate, val lawVersion: String, val obligations: List<ObligationRisk>)

/** The note every row carries: the ranges are configuration and must be verified (PM-SYS-009 acceptance). */
const val PENALTY_VERIFY_NOTE = "Размерите на глобите са конфигурация и трябва да бъдат проверени спрямо действащия текст на ЗУЕС преди употреба; " +
    "актът се съставя от общинската (районната) администрация, наказателното постановление се издава от кмета по ЗАНН."

private val NO_SANCTION = PenaltyMapping(emptyList(), "RULES §6 names no sanction for this obligation, so unmapped")

private const val MUNICIPAL_REGISTER = "RULES §6: Failure to file/update data in the municipal register — manager/chair — чл. 55–56а ЗУЕС ⚠; " +
    "per paragraph чл. 56 ал. 2 and ал. 3 (recommended answer 2026-12-24, 5.3)"

/**
 * The obligations the sweep tracks, each to §6's provisions or to none, read per paragraph (the recommended answer of
 * 2026-12-24, 5.3, not confirmed by counsel). §6's own rows only: the municipal register's filing and its changes (§6
 * "чл. 55–56а") fall on the chair under чл. 56 ал. 2 (registration changes) and ал. 3 (the required notice) — both, as the
 * answer does not say which of the two a first filing is, so the exposure spans them; the firm's registration lapsing
 * unrenewed is managing without registration, чл. 55 ал. 4, spanning its repeat tier — whether a breach is a repeat is
 * the mayor's finding, not one the register holds; the firm's missing liability insurance is чл. 56в.
 */
// Rule: PM-SYS-009
// TODO(legal): PM-SYS-009 — a professional manager in breach of a filing may fall under чл. 56 ал. 5 instead of the chair's
// ал. 2–3; the answer does not say, so the filings are mapped to the chair's paragraphs only.
val PENALTY_MAP: Map<String, PenaltyMapping> = linkedMapOf(
    ComplianceSweep.GA_YEARLY to NO_SANCTION,
    ComplianceSweep.GOV_HANDOVER to NO_SANCTION,
    ComplianceSweep.REG_MONTHLY_REPORT to NO_SANCTION,
    ComplianceSweep.ORG_CONTRACT_ENTRY to NO_SANCTION,
    ComplianceSweep.REG_FILING to PenaltyMapping(listOf(ART_56_2, ART_56_3), MUNICIPAL_REGISTER),
    ComplianceSweep.REG_CHANGE to PenaltyMapping(listOf(ART_56_2, ART_56_3), MUNICIPAL_REGISTER),
    ComplianceSweep.PMC_RENEWAL to PenaltyMapping(
        listOf(ART_55_4, ART_55_4_REPEAT),
        "RULES §6: Carrying out professional management without registration — trader — чл. 55/56 ЗУЕС ⚠; per paragraph чл. 55 ал. 4, its repeat tier included (recommended answer 2026-12-24, 5.3)",
    ),
    ComplianceSweep.PMC_INSURANCE to PenaltyMapping(
        listOf(ART_56V),
        "RULES §6: Professional manager without valid liability insurance — trader — чл. 56в ЗУЕС ⚠ (recommended answer 2026-12-24, 5.3)",
    ),
    ComplianceSweep.GA_MINUTES to NO_SANCTION,
    ComplianceSweep.GOV_ELECTION to NO_SANCTION,
    ComplianceSweep.GOV_CASHBOX to NO_SANCTION,
    ComplianceSweep.BOOK_DECLARATION to PenaltyMapping(
        listOf(ART_55_3_PERSON, ART_55_3_ENTITY),
        "RULES §6: Failure to file the declaration for the book (чл. 7 ал. 3) — natural person / legal person — чл. 55 ал. 3 ЗУЕС ⚠; " +
            "the fine falls on the declarant, not the manager, and the range spans both kinds of person",
    ),
    ComplianceSweep.GOV_FOUNDING to NO_SANCTION,
)

/** Whether a task stands breached on its day: overdue, or an open insurance task, due the day it was found (PM-PMC-003). */
// Rule: PM-SYS-011, PM-PMC-003
internal fun breached(t: TaskOnDay) =
    t.state == TaskState.OVERDUE || t.task.ruleId == ComplianceSweep.PMC_INSURANCE && t.state != TaskState.MET

/**
 * The register on [on] from the sweep's tasks (Rule: PM-SYS-009). A breached, mapped obligation's range spans its
 * provisions' ranges in force on [on]; while any end of any of them is unsourced it is AWAITING_VALUE — never zero.
 */
// Rule: PM-SYS-009
// TODO(legal): PM-SYS-009 — the fine ranges are read from zues.law: recommended answers, not confirmed by counsel.
fun penaltyRisks(
    entranceId: UUID,
    on: LocalDate,
    tasks: List<TaskOnDay>,
    rangeOn: (PenaltyProvision, String) -> FineRange? = { p, d -> fineRangeOn(p, d) },
): PenaltyRiskRegister {
    val rows = PENALTY_MAP.map { (ruleId, mapping) ->
        val subjects = tasks.filter { it.task.ruleId == ruleId && breached(it) }.map { it.task.subject }
        val provisions = mapping.provisions.map { it.label }
        val ranges = mapping.provisions.map { rangeOn(it, on.toString()) }
        val exposure = when {
            subjects.isEmpty() -> Exposure.NOT_OVERDUE
            mapping.provisions.isEmpty() -> Exposure.UNMAPPED
            ranges.any { it == null } -> Exposure.AWAITING_VALUE
            else -> Exposure.RANGE
        }
        val inRange = ranges.filterNotNull().takeIf { exposure == Exposure.RANGE }
        ObligationRisk(
            ruleId, subjects.isNotEmpty(), subjects, provisions, mapping.source, exposure,
            inRange?.minOf { it.min.value.toLong() }, inRange?.maxOf { it.max.value.toLong() },
            ranges.filterNotNull().flatMap { listOf(it.min, it.max) }.map { "${it.code} ${it.source}${if (it.verified) "" else ", unconfirmed"}" },
            PENALTY_VERIFY_NOTE,
        )
    }
    return PenaltyRiskRegister(entranceId, on, CATALOGUE_VERSION, rows)
}

/** The policy refused the reader → 403 naming the rule. */
class PenaltyRiskForbidden(val ruleId: String) : RuntimeException("an entrance's penalty risk register is read by its manager, board and controller")

/** Compliance reporting (PM-SYS-009), read by those who read the entrance's deviations (PM-SYS-006). */
@Service
class PenaltyRiskReading(private val sweep: ComplianceSweep, private val policy: Policy, private val clock: Clock) {
    // Rule: PM-SYS-009
    // Rule: PM-GOV-008
    fun of(entranceId: UUID, who: Asking): PenaltyRiskRegister {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))               // the legal today (PM-SYS-004)
        val decision = policy.decide(who, Action.READ_DEVIATIONS, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed) throw PenaltyRiskForbidden(decision.ruleId)
        return penaltyRisks(entranceId, today, sweep.of(entranceId, today))
    }
}

@RestController
class PenaltyRiskController(private val risks: PenaltyRiskReading, private val who: WhoAsks) {
    /** The entrance's penalty risk register today (PM-SYS-009); 403 to anyone but its manager, board and controller. */
    // Rule: PM-SYS-009
    // Rule: PM-GOV-008
    @GetMapping("/api/compliance/entrances/{entranceId}/penalty-risks")
    fun risks(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): PenaltyRiskRegister = risks.of(entranceId, who.of(signedIn))

    @ExceptionHandler(PenaltyRiskForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: PenaltyRiskForbidden): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId)
}
