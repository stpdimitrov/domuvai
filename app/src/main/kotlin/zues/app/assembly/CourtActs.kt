package zues.app.assembly

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.kernel.KeyDecision
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/** What a court did about a decision (чл. 40 ал. 3): a challenge filed, a stay ordered, a stay lifted. */
enum class CourtActKind { CHALLENGE, STAY, LIFTING }

/**
 * One act of a court entered against an execution task: its [kind], the [court] and [caseNumber], the day it was filed or
 * ordered ([actedOn]); a LIFTING names the stay it [lifts]. Never edited — a stay's lifting is its own row.
 */
@Table("execution_court_act")
data class CourtAct(
    @Id val id: UUID,
    val entranceId: UUID,
    val taskId: UUID,
    val kind: CourtActKind,
    val court: String,
    val caseNumber: String,
    val actedOn: LocalDate,
    val lifts: UUID?,
    val enteredBy: UUID,
    val loginIssuer: String,
    val loginSubject: String,
    val recordedAt: Instant,
    val requestKeyId: UUID,
)

interface CourtActRepository : ListCrudRepository<CourtAct, UUID> {
    fun findByEntranceIdOrderByActedOnAscRecordedAtAsc(entranceId: UUID): List<CourtAct>
    fun findByTaskId(taskId: UUID): List<CourtAct>
    fun findByRequestKeyId(requestKeyId: UUID): CourtAct?
}

/**
 * Where a task's execution stands on [today], by the acts of a court entered against it: STAYED while a stay ordered on
 * or before [today] is not lifted by then — from the order's day up to the day before its lifting; RUNNING otherwise. A
 * challenge changes nothing: filing one does not suspend the decision's execution. The due day it resumes with once
 * lifted is [resumedDue]'s.
 */
// Rule: PM-GA-024
fun executionStatus(acts: List<CourtAct>, today: LocalDate): String {
    val liftedOn = acts.filter { it.kind == CourtActKind.LIFTING }.associate { it.lifts to it.actedOn }
    val stayed = acts.any { it.kind == CourtActKind.STAY && it.actedOn <= today && liftedOn[it.id]?.let { lifted -> lifted > today } != false }
    return if (stayed) "STAYED" else "RUNNING"
}

/** Entering a court's act: its kind, the court and case number, the day; a LIFTING names the stay it lifts. */
data class EnterCourtAct(val kind: CourtActKind, val court: String?, val caseNumber: String?, val actedOn: LocalDate, val lifts: UUID? = null)

/** A court's act as read and as entered. */
data class CourtActView(val id: UUID, val kind: CourtActKind, val court: String, val caseNumber: String, val actedOn: LocalDate, val lifts: UUID?)

fun CourtAct.view() = CourtActView(id, kind, court, caseNumber, actedOn, lifts)

/** An act that names no court or case number, or a lifting that names no stay (or another kind that names one): a 400. */
class CourtActIncomplete(message: String) : IllegalArgumentException(message)

/**
 * Entering a court's act against an execution task — by whoever runs the assembly, as they record its votes
 * (RECORD_VOTE); on a paper decision's task, by whoever may post its protocol ([onPaper]) — under an `Idempotency-Key`
 * (PM-SYS-014): the same request again stores nothing more and is answered with the act it first entered; the same key for another request is an [IdempotencyKeyReused]. The day is no later than
 * today; a lifting names a stay of the same task, not lifted yet, and falls on or after its order. The lifting that
 * leaves no stay of the task in force stores the due day the task resumes with, beside the task ([resumedDue]).
 */
@Service
class CourtActs(
    private val acting: Acting,
    private val acts: AssemblyActs,
    private val assemblies: AssemblyRepository,
    private val paperPostings: PaperProtocolPostingRepository,
    private val tasks: ExecutionTaskRepository,
    private val courtActs: CourtActRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val keys: VoteRequestKeys,
    private val clock: Clock,
) {
    // Rule: PM-GA-024
    // Rule: PM-GA-025
    // Rule: PM-SEC-001
    // Rule: PM-SYS-014
    @Transactional
    fun enter(who: Asking, entranceId: UUID, taskId: UUID, key: String, request: EnterCourtAct): CourtAct {
        acting.actor(who, Action.RECORD_VOTE, entranceId)   // the policy first: a stranger learns nothing of the task
        val task = tasks.findById(taskId).orElse(null)?.takeIf { it.entranceId == entranceId }
            ?: throw NoSuchElementException("no execution task $taskId in entrance $entranceId")
        val by = task.assemblyId?.let { acts.runBy(who, entranceId, it, Action.RECORD_VOTE) } ?: onPaper(who, entranceId)
        val idempotencyKey = VoteRequestKeys.keyOf(key)
        val court = request.court?.trim()?.takeIf { it.isNotEmpty() } ?: throw CourtActIncomplete("name the court (PM-GA-024)")
        val caseNumber = request.caseNumber?.trim()?.takeIf { it.isNotEmpty() } ?: throw CourtActIncomplete("name the case number (PM-GA-024)")
        if ((request.kind == CourtActKind.LIFTING) != (request.lifts != null)) throw CourtActIncomplete("a lifting, and only a lifting, names the stay it lifts (PM-GA-024)")
        lock(task)
        val asked = VoteRequestKeys.hash(taskId, by.party, request.kind, court, caseNumber, request.actedOn, request.lifts)
        when (val decided = keys.decide(entranceId, idempotencyKey, VoteRequestKeys.ENTER_COURT_ACT, asked)) {
            is KeyDecision.Replay -> return checkNotNull(courtActs.findByRequestKeyId(UUID.fromString(decided.resultId))) { "the key's act is kept" }
            KeyDecision.Reused -> throw IdempotencyKeyReused("Idempotency-Key $key was used for another request (PM-SYS-014)")
            KeyDecision.Apply -> Unit
        }
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        check(request.actedOn <= today) { "a court's act is entered once it happened: ${request.actedOn} is after today, $today" }
        if (request.lifts != null) {
            val earlier = courtActs.findByTaskId(taskId)
            val stay = earlier.singleOrNull { it.id == request.lifts && it.kind == CourtActKind.STAY }
                ?: throw NoSuchElementException("no stay ${request.lifts} of execution task $taskId")
            check(earlier.none { it.lifts == stay.id }) { "the stay ${stay.id} is lifted: it is lifted once" }
            check(request.actedOn >= stay.actedOn) { "a stay is lifted on or after its order, ${stay.actedOn}" }
        }
        val made = keys.keep(entranceId, idempotencyKey, VoteRequestKeys.ENTER_COURT_ACT, asked)
        val at = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val act = aggregates.insert(
            CourtAct(UUID.randomUUID(), entranceId, taskId, request.kind, court, caseNumber, request.actedOn, request.lifts,
                by.party, by.loginIssuer, by.loginSubject, at, made),
        )
        if (act.kind == CourtActKind.LIFTING) resumedDue(task.dueOn, courtActs.findByTaskId(taskId))?.let { (due, days) ->
            aggregates.insert(RecomputedDue(UUID.randomUUID(), entranceId, taskId, act.id, LocalDate.parse(due.dueOn), days, due.basis, due.basisHash, due.lawVersion, due.engineVersion, at))
        }
        return act
    }

    /**
     * Who enters a court's act on a paper decision's task: it has no assembly whose runner would narrow RECORD_VOTE to an
     * office, so the party must also be one the policy lets convene an assembly today (CONVENE_ASSEMBLY) — as the paper
     * protocol's posting asks ([PaperProtocolPostings]), the strictest reading; refused under RECORD_VOTE's rule either way.
     */
    // Rule: PM-SEC-001
    private fun onPaper(who: Asking, entranceId: UUID): Actor {
        val by = acting.actor(who, Action.RECORD_VOTE, entranceId)
        try { acting.actor(who, Action.CONVENE_ASSEMBLY, entranceId) } catch (e: ActRefused) { throw ActRefused(Action.RECORD_VOTE.governedBy) }
        return by
    }

    /** The task's decision, locked until the transaction ends — the assembly of a sitting's, the paper decision itself — so two acts on it take turns. */
    private fun lock(task: ExecutionTask) {
        task.assemblyId?.let { assemblies.lock(it, task.entranceId) ?: throw NoSuchElementException("no assembly $it in entrance ${task.entranceId}") }
            ?: paperPostings.lockDecision(checkNotNull(task.paperDecisionId) { "a task names a sitting's decision or a paper one" }, task.entranceId)
            ?: throw NoSuchElementException("no paper decision ${task.paperDecisionId} in entrance ${task.entranceId}")
    }
}
