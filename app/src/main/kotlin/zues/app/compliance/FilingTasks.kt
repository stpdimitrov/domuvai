package zues.app.compliance

import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.ComingTerm
import zues.app.identity_org.StatedTerm
import zues.app.identity_org.WhoAsks
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import zues.law.MUNICIPAL_CHANGE_TERM_DAYS
import zues.law.MUNICIPAL_FILING_TERM_MONTHS
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/** Which filing a task is: the first filing after an election (PM-REG-001), or the notice of a change to the filed data (PM-REG-002). */
enum class FilingKind { FIRST_FILING, CHANGE_NOTICE }

/**
 * One municipal filing task of an entrance as it stands on a day: the election it follows, its due day as the sweep
 * stored it (also the [lastDay] to act), the [term] in force on the election day it was counted from, the ordinance's
 * [coming] term whose start is open, its status (PM-REG-008) and — for an open task only — whether its packet is complete as the reader would
 * read it (PM-REG-003); null for a FILED task, whose packet is no longer served.
 */
data class FilingTaskEntry(
    val taskId: UUID,
    val ruleId: String,
    val kind: FilingKind,
    val electedOn: LocalDate,
    val dueOn: LocalDate,
    val status: FilingStatus,
    val packetComplete: Boolean?,
    val lastDay: LocalDate,
    val term: StatedTerm?,
    val coming: ComingTerm?,
    /** the day it was lodged with its acknowledgement to follow (PM-SYS-006); null if not lodged or once FILED */
    val lodgedOn: LocalDate? = null,
)

/**
 * The entrance's filing tasks as a list (Rule: PM-REG-001, PM-REG-002): each with its stored due day, never recomputed,
 * a change notice its own entry; the open ones (DUE, OVERDUE, FILED_ACK_PENDING) first, then the FILED, each group by due day. [complete]
 * answers for an open task only — null where no packet is served for it.
 */
// Rule: PM-REG-001
// Rule: PM-REG-002
// TODO(legal): PM-REG-001 — the filing term and the start of the ordinance's are unconfirmed.
// TODO(legal): PM-REG-002 — the change term and the start of the ordinance's are unconfirmed.
fun filingTaskList(filings: List<FilingOnDay>, complete: (StatutoryTask) -> Boolean?): List<FilingTaskEntry> =
    filings.sortedWith(compareBy({ it.status == FilingStatus.FILED }, { it.task.dueOn }, { it.task.subject })).map {
        val electedOn = LocalDate.parse(it.task.subject)
        val code = if (it.task.ruleId == ComplianceSweep.REG_CHANGE) MUNICIPAL_CHANGE_TERM_DAYS else MUNICIPAL_FILING_TERM_MONTHS
        FilingTaskEntry(
            it.task.id,
            it.task.ruleId,
            if (it.task.ruleId == ComplianceSweep.REG_CHANGE) FilingKind.CHANGE_NOTICE else FilingKind.FIRST_FILING,
            electedOn,
            it.task.dueOn,
            it.status,
            if (it.status == FilingStatus.FILED) null else complete(it.task),
            it.task.dueOn,
            statedTerm(code, electedOn),
            comingTerm(code),
            it.lodged?.filedOn?.takeIf { _ -> it.status != FilingStatus.FILED },
        )
    }

/** The reader may not read the entrance's compliance tasks → 403 naming the rule. */
class FilingTasksForbidden(val ruleId: String) : RuntimeException("the filing tasks are read by the entrance's manager, board and controller")

/**
 * The municipal filing tasks of an entrance on the legal today (Rule: PM-REG-001, PM-REG-002), so that a task's packet
 * can be reached by its id. Read by those who read the entrance's compliance reporting (READ_DEVIATIONS, the packet's
 * own action) — no access rule of its own. An open task's completeness is the packet's own judgement ([FilingPackets]),
 * so the members' names and contacts it reads are entered in the access logs as the packet's read enters them.
 */
@Service
class FilingTasks(
    private val filings: MunicipalFilings,
    private val packets: FilingPackets,
    private val policy: Policy,
    private val clock: Clock,
) {
    // Rule: PM-REG-001
    // Rule: PM-REG-002
    fun of(entranceId: UUID, who: Asking): List<FilingTaskEntry> {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))                   // the legal today (PM-SYS-004)
        val decision = policy.decide(who, Action.READ_DEVIATIONS, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed) throw FilingTasksForbidden(decision.ruleId)
        return filingTaskList(filings.of(entranceId, today)) {
            // A task found met with no acknowledgement is not FILED, yet its packet is no longer served: no judgement, no 404.
            try { packets.of(entranceId, it.id, null, who).complete } catch (e: NoSuchElementException) { null }
        }
    }
}

@RestController
class FilingTasksController(private val tasks: FilingTasks, private val who: WhoAsks) {
    /** The entrance's municipal filing tasks, open first, each with its stored due day and whether its packet is complete; 403 to anyone but the manager, board and controller. */
    // Rule: PM-REG-001
    // Rule: PM-REG-002
    @GetMapping("/api/compliance/entrances/{entranceId}/filings")
    fun list(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<FilingTaskEntry> = tasks.of(entranceId, who.of(signedIn))

    @ExceptionHandler(FilingTasksForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: FilingTasksForbidden): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId)
}
