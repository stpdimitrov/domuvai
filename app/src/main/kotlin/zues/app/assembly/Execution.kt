package zues.app.assembly

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import zues.app.policy.Asking
import zues.kernel.CivilDate
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import zues.law.constantInForce
import zues.law.statutoryDeadline
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * The last day a decision is to be executed by (чл. 38 ал. 1) — [dueOn] — and how it was reached: [basis] names the
 * term the decision states, or the day it was announced and the law's number in force on that day; [basisHash] is its
 * SHA-256; [lawVersion] and [engineVersion] are the catalogue and the engine that computed it.
 */
data class ExecutionDue(val dueOn: CivilDate, val basis: String, val basisHash: String, val lawVersion: String, val engineVersion: String)

/**
 * A decision's execution due day. [announcedOn] is the Sofia day its protocol was posted — the day the owners received
 * it (чл. 16 ал. 7), the same day the time to seek its annulment runs from; [statedTerm] is the calendar date the
 * decision states as its term, if it states one. Not yet announced, it has no due day. Announced, the term it states
 * wins; with none stated, the day is the announcement's plus the law's GA_EXECUTION_DAYS, in force on the announcement
 * day, through the one deadline utility. Where `law` holds no number for a day so early, there is none — a due day is
 * never invented.
 */
// Rule: PM-GA-025
// Rule: PM-SYS-002
// Rule: PM-SYS-005
fun executionDue(announcedOn: CivilDate?, statedTerm: CivilDate?): ExecutionDue? {
    if (announcedOn == null) return null
    if (statedTerm != null) return dueWithBasis(statedTerm, "announced $announcedOn; the term the decision states: $statedTerm")
    // TODO(legal): PM-GA-025 — the day the period came into force; a decision announced before the catalogue's baseline has no due day.
    val law = constantInForce("GA_EXECUTION_DAYS", announcedOn) ?: return null
    val dueOn = statutoryDeadline(announcedOn, law.value.toInt(), announcedOn)
    return dueWithBasis(dueOn, "announced $announcedOn; no term stated: ${law.code} ${law.value} in force from ${law.inForceFrom} (${law.source}); due $dueOn")
}

internal fun dueWithBasis(dueOn: CivilDate, basis: String) = ExecutionDue(
    dueOn, basis, MessageDigest.getInstance("SHA-256").digest(basis.toByteArray()).joinToString("") { "%02x".format(it) },
    CATALOGUE_VERSION, ENGINE_VERSION,
)

/**
 * What an adopted decision obliges (чл. 38 ал. 1): executed by [dueOn], reached as [basis] says — opened as the
 * assembly's protocol is posted ([postingId], the announcement), once per decision, never edited.
 */
@Table("execution_task")
data class ExecutionTask(
    @Id val id: UUID,
    val entranceId: UUID,
    val assemblyId: UUID,
    val decisionId: UUID,
    val postingId: UUID,
    val dueOn: LocalDate,
    val basis: String,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val recordedAt: Instant,
)

interface ExecutionTaskRepository : ListCrudRepository<ExecutionTask, UUID> {
    fun findByEntranceIdOrderByDueOn(entranceId: UUID): List<ExecutionTask>
    fun findByAssemblyId(assemblyId: UUID): List<ExecutionTask>
}

/**
 * The decisions of an assembly adopted as its protocol is posted: those that PASSED. An item tagged for absentee
 * ballots ([eligible]) is adopted only by its merged decision ([merges], keyed by the decision it supersedes) — before
 * the merge its outcome is not settled, and it gets no task here.
 */
// Rule: PM-GA-025
fun adopted(decided: List<Decision>, eligible: Set<UUID>, merges: Map<UUID, MergedDecision>): List<Decision> =
    decided.filter { if (it.agendaItemId in eligible) merges[it.id]?.outcome == "PASSED" else it.outcome == "PASSED" }

/** The task [decision] gets from [posting]: the due day [executionDue] answers, or none where it answers none. */
// Rule: PM-GA-025
fun executionTask(decision: Decision, posting: ProtocolPosting, recordedAt: Instant): ExecutionTask? =
    executionDue(posting.postedOn.toString(), decision.statedTerm?.toString())?.let {
        ExecutionTask(UUID.randomUUID(), decision.entranceId, decision.assemblyId, decision.id, posting.id, LocalDate.parse(it.dueOn), it.basis, it.basisHash, it.lawVersion, it.engineVersion, recordedAt)
    }

/**
 * An execution task as read: the decision and the item it decided (its text the subject), the due day and how it was
 * reached; where its execution stands today ([status], RUNNING or STAYED, PM-GA-024) and the acts of a court entered
 * against it, by day. [dueOn] is the one the posting gave; [recomputedDue] the one it resumed with once its stays were
 * last lifted, if they were.
 */
data class ExecutionTaskView(
    val id: UUID, val assemblyId: UUID, val decisionId: UUID, val agendaItemId: UUID, val subject: String, val statedTerm: LocalDate?,
    val dueOn: LocalDate, val basis: String, val basisHash: String, val lawVersion: String, val engineVersion: String,
    val status: String, val courtActs: List<CourtActView>, val recomputedDue: RecomputedDueView?,
)

@Service
class ExecutionTasks(
    private val decisions: DecisionRepository,
    private val agenda: AgendaItemRepository,
    private val merged: MergedDecisionRepository,
    private val tasks: ExecutionTaskRepository,
    private val courtActs: CourtActRepository,
    private val resumed: RecomputedDueRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val reads: AssemblyReads,
    private val clock: Clock,
) {
    /**
     * Opens a task for each decision of [posting]'s assembly adopted and still without one — inside the transaction of
     * the act that called it: the posting itself, or an item closed or merged after the posting, due from its day.
     */
    // Rule: PM-GA-025
    @Transactional(propagation = Propagation.MANDATORY)
    fun open(posting: ProtocolPosting): List<ExecutionTask> {
        val eligible = agenda.findByAssemblyIdOrderByOrdinal(posting.assemblyId).filter { it.absenteeEligible }.map { it.id }.toSet()
        val opened = tasks.findByAssemblyId(posting.assemblyId).map { it.decisionId }.toSet()
        val decided = decisions.findByAssemblyId(posting.assemblyId).filter { it.id !in opened }
        val merges = decided.filter { it.agendaItemId in eligible }.mapNotNull { d -> merged.findBySupersedes(d.id)?.let { d.id to it } }.toMap()
        val at = clock.instant().truncatedTo(ChronoUnit.MICROS)
        return adopted(decided, eligible, merges).mapNotNull { executionTask(it, posting, at) }.map { aggregates.insert(it) }
    }

    /** The entrance's execution tasks, by due day — for anyone who reads its assemblies, asked before anything is read. */
    // Rule: PM-GA-024
    // Rule: PM-GA-025
    // Rule: PM-SEC-001
    @Transactional(readOnly = true)
    fun of(who: Asking, entranceId: UUID): List<ExecutionTaskView> {
        reads.require(entranceId, who)
        val found = tasks.findByEntranceIdOrderByDueOn(entranceId)
        val decided = decisions.findAllById(found.map { it.decisionId }).associateBy { it.id }
        val items = agenda.findAllById(decided.values.map { it.agendaItemId }).associateBy { it.id }
        val acted = courtActs.findByEntranceIdOrderByActedOnAscRecordedAtAsc(entranceId).groupBy { it.taskId }
        val latest = resumed.findByEntranceIdOrderByRecordedAt(entranceId).associateBy { it.taskId }   // the last one wins
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        return found.map { t ->
            val d = decided.getValue(t.decisionId)
            val its = acted[t.id].orEmpty()
            ExecutionTaskView(t.id, t.assemblyId, d.id, d.agendaItemId, items.getValue(d.agendaItemId).text, d.statedTerm, t.dueOn, t.basis, t.basisHash, t.lawVersion, t.engineVersion,
                executionStatus(its, today), its.map { it.view() }, latest[t.id]?.view())
        }
    }
}
