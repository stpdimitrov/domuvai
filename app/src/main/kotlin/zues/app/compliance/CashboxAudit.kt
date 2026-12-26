package zues.app.compliance

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.Repository
import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.assembly.CashboxReportSource
import zues.app.assembly.CitedCashboxReport
import zues.app.evidence.Documents
import zues.app.identity_org.WhoAsks
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import zues.law.CASHBOX_AUDITS_PER_YEAR
import zues.law.CATALOGUE_VERSION
import zues.law.Constant
import zues.law.ENGINE_VERSION
import zues.law.constantInForce
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * The controller's report of a cashbox audit, to the general assembly (Rule: PM-GOV-007): the day the cashbox was audited,
 * the period it covers, the findings, and the document in evidence — one stored for the entrance, by reference. Filed by
 * the control board or the controller in office, who is kept with it; insert-only (PM-SEC-004).
 */
@Table("cashbox_report")
data class CashboxReport(
    @Id val id: UUID,
    val entranceId: UUID,
    val auditedOn: LocalDate,
    val periodFrom: LocalDate,
    val periodTo: LocalDate,
    val findings: String,
    val documentId: UUID,
    val filedBy: UUID,
    val filedAt: Instant,
    val basis: String,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
)

interface CashboxReportRepository : Repository<CashboxReport, UUID> {
    fun findByEntranceIdOrderByAuditedOnAsc(entranceId: UUID): List<CashboxReport>
}

/** What the controller files: the audit's day, the period it covers, the findings and the stored document that bears them out. */
data class FileCashboxReport(
    val auditedOn: LocalDate? = null,
    val periodFrom: LocalDate? = null,
    val periodTo: LocalDate? = null,
    val findings: String? = null,
    val documentId: UUID? = null,
)

/** Filing the report was refused, and why → 400. */
class CashboxReportRefused(message: String) : RuntimeException(message)

/** The reader or filer may not → 403 naming the rule. */
class CashboxReportForbidden(val ruleId: String, message: String) : RuntimeException(message)

/**
 * The audits the controller owes in [year] (Rule: PM-GOV-007): the law's count in force on the year's last day — the day
 * its task falls due (PM-SYS-002) — or none where the law holds no such row, and then no task is raised.
 */
// Rule: PM-GOV-007
fun auditsOwed(year: Int): Constant? = constantInForce(CASHBOX_AUDITS_PER_YEAR, "$year-12-31")

/**
 * The cashbox audits of an entrance (Rule: PM-GOV-007). Only the control board or the controller files a report — the
 * one write PM-GOV-008 leaves it — and only one in office both on the day it files and on the day it audited. A report
 * needs its findings and a document stored for the entrance; its period ends no later than the audit day, which is no
 * later than today. Filing the year's last owed report records the year's audit task met that day. Read by those who
 * read the entrance's compliance reporting (READ_DEVIATIONS).
 */
@Service
class CashboxAudits(
    private val reports: CashboxReportRepository,
    private val tasks: StatutoryTaskRepository,
    private val met: StatutoryTaskMetRepository,
    private val documents: Documents,
    private val policy: Policy,
    private val aggregates: JdbcAggregateTemplate,
    private val clock: Clock,
) {

    // Rule: PM-GOV-007
    // Rule: PM-GOV-008
    @Transactional
    fun file(entranceId: UUID, request: FileCashboxReport, who: Asking): CashboxReport {
        val at = clock.instant()
        val today = LocalDate.parse(toSofiaDate(at))                                         // the legal today (PM-SYS-004)
        val now = policy.decide(who, Action.FILE_CASHBOX_REPORT, Resource.OfEntrance(entranceId), today)
        if (!now.allowed) throw CashboxReportForbidden(now.ruleId, "a cashbox audit is reported by the entrance's control board or controller (PM-GOV-007)")
        val on = request.auditedOn ?: throw CashboxReportRefused("the day the cashbox was audited is required (PM-GOV-007)")
        val from = request.periodFrom ?: throw CashboxReportRefused("the first day of the period audited is required (PM-GOV-007)")
        val to = request.periodTo ?: throw CashboxReportRefused("the last day of the period audited is required (PM-GOV-007)")
        if (on.isAfter(today)) throw CashboxReportRefused("an audit on $on is after today, $today (PM-GOV-007)")
        if (from.isAfter(to) || to.isAfter(on)) throw CashboxReportRefused("the period $from..$to does not end on or before the audit on $on (PM-GOV-007)")
        val then = policy.decide(who, Action.FILE_CASHBOX_REPORT, Resource.OfEntrance(entranceId), on)
        if (!then.allowed) throw CashboxReportForbidden(then.ruleId, "the filer was not the entrance's control board or controller on the audit day, $on (PM-GOV-007)")
        val findings = request.findings?.trim()?.takeIf { it.isNotEmpty() } ?: throw CashboxReportRefused("the report states its findings (PM-GOV-007)")
        if (findings.length > FINDINGS_MAX) throw CashboxReportRefused("the findings run past $FINDINGS_MAX characters; put the rest in the document")
        val documentId = request.documentId ?: throw CashboxReportRefused("the report names the document in evidence (PM-GOV-007)")
        if (documents.find(entranceId, documentId) == null) throw CashboxReportRefused("no document $documentId is stored for this entrance (PM-GOV-007)")
        val filer = requireNotNull(who.party) { "a role is held by a party" }
        val owed = auditsOwed(on.year)
        val basis = "cashbox audited on $on covering $from..$to, reported to the general assembly by party $filer as ${now.role} " +
            "(matrix v${now.matrixVersion}); ${owed?.let { "${it.code} ${it.value} (${it.source})" } ?: "no audit count in force"} " +
            "for ${on.year}; evidence document $documentId; filed on $today"
        val report = aggregates.insert(
            CashboxReport(UUID.randomUUID(), entranceId, on, from, to, findings, documentId, filer, at, basis, ComplianceSweep.sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION),
        )
        closeYear(entranceId, on.year, owed, today, at)
        return report
    }

    /** The year's open audit task is met on [today] once the reports audited in that year reach the count owed (Rule: PM-GOV-007). */
    // Rule: PM-GOV-007
    private fun closeYear(entranceId: UUID, year: Int, owed: Constant?, today: LocalDate, at: Instant) {
        val task = tasks.findByEntranceIdAndRuleId(entranceId, ComplianceSweep.GOV_CASHBOX).firstOrNull { it.subject == year.toString() } ?: return
        if (met.findAllById(listOf(task.id)).isNotEmpty()) return
        val audited = reports.findByEntranceIdOrderByAuditedOnAsc(entranceId).filter { it.auditedOn.year == year }
        val required = owed?.value?.toInt() ?: return
        if (audited.size < required) return
        aggregates.insert(StatutoryTaskMet(task.id, today, "${audited.size} cashbox audit report(s) of $year on record, ${owed.code} ${owed.value}; last ${audited.last().id} audited on ${audited.last().auditedOn}, filed on $today", at))
    }

    /** The entrance's cashbox audit reports, by audit day — for the manager, the board and the controller. */
    // Rule: PM-GOV-007
    @Transactional(readOnly = true)
    fun of(entranceId: UUID, who: Asking): List<CashboxReport> {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))                           // the legal today (PM-SYS-004)
        val decision = policy.decide(who, Action.READ_DEVIATIONS, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed) throw CashboxReportForbidden(decision.ruleId, "the cashbox reports are read by the entrance's manager, board and controller")
        return reports.findByEntranceIdOrderByAuditedOnAsc(entranceId)
    }

    private companion object {
        const val FINDINGS_MAX = 10_000                                                       // the column's cap, not a legal number
    }
}

/** The reports as the assembly's agenda cites them (Rule: PM-GOV-007): the latest by audit day, the later filed of two alike. */
@Component
class CashboxReportCitations(private val reports: CashboxReportRepository) : CashboxReportSource {
    // Rule: PM-GOV-007
    override fun latest(entranceId: UUID): CitedCashboxReport? =
        reports.findByEntranceIdOrderByAuditedOnAsc(entranceId)
            .maxWithOrNull(compareBy<CashboxReport> { it.auditedOn }.thenBy { it.filedAt })
            ?.let { CitedCashboxReport(it.id, it.auditedOn, it.periodFrom, it.periodTo) }
}

@RestController
class CashboxAuditController(private val audits: CashboxAudits, private val who: WhoAsks) {
    /** The controller files a cashbox audit report; 403 to anyone but the control board or controller in office, 400 for an incomplete one. */
    // Rule: PM-GOV-007
    @PostMapping("/api/compliance/entrances/{entranceId}/cashbox-reports")
    @ResponseStatus(HttpStatus.CREATED)
    fun file(@PathVariable entranceId: UUID, @RequestBody request: FileCashboxReport, signedIn: JwtAuthenticationToken?): CashboxReport =
        audits.file(entranceId, request, who.of(signedIn))

    /** The entrance's cashbox audit reports, by audit day; 403 to anyone but the manager, board and controller. */
    // Rule: PM-GOV-007
    @GetMapping("/api/compliance/entrances/{entranceId}/cashbox-reports")
    fun list(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<CashboxReport> = audits.of(entranceId, who.of(signedIn))

    @ExceptionHandler(CashboxReportForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: CashboxReportForbidden): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId)

    @ExceptionHandler(CashboxReportRefused::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onRefused(e: CashboxReportRefused): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to "PM-GOV-007")
}
