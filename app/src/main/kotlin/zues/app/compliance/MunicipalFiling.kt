package zues.app.compliance

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.evidence.Documents
import zues.kernel.PreconditionOutcome
import zues.kernel.checkPrecondition
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * An authority's acknowledgement of a municipal filing (Rule: PM-REG-008) — the evidence of timely filing: its reference
 * at the administration, a stored document (the stamped copy, the e-mail receipt), or both; never neither. Who recorded
 * it and when are kept with it. One per task; insert-only (PM-SEC-004).
 */
@Table("filing_acknowledgement")
data class FilingAcknowledgement(
    @Id val id: UUID,
    val taskId: UUID,
    val entranceId: UUID,
    val authorityRef: String?,
    val documentId: UUID?,
    val acknowledgedOn: LocalDate,
    val recordedBy: UUID,
    val recordedAt: Instant,
)

interface FilingAcknowledgementRepository : Repository<FilingAcknowledgement, UUID> {
    fun findByTaskIdIn(taskIds: Collection<UUID>): List<FilingAcknowledgement>
}

/**
 * A filing lodged with the administration whose acknowledgement is not yet in hand (Rule: PM-REG-008, PM-SYS-006): the
 * day it was lodged, the documented LATE_UPLOAD deviation that let the act through ([deviationId], kept by [Deviations])
 * and how it was reached. It never files the task: only an acknowledgement does. One per task; insert-only (PM-SEC-004).
 */
@Table("filing_lodged")
data class FilingLodged(
    @Id val id: UUID,
    val taskId: UUID,
    val entranceId: UUID,
    val filedOn: LocalDate,
    val deviationId: UUID,
    val recordedBy: UUID,
    val recordedAt: Instant,
    val basis: String,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
)

interface FilingLodgedRepository : Repository<FilingLodged, UUID> {
    fun findByTaskIdIn(taskIds: Collection<UUID>): List<FilingLodged>
}

/** "Filed, acknowledgement to follow": the day lodged, and the deviation that covers the missing acknowledgement — its precondition and reason. */
data class LodgeFiling(val filedOn: LocalDate? = null, val precondition: String? = null, val reason: String? = null)

/** What the administration gave back: its reference, a document already stored for the entrance, and the day it acknowledged. */
data class AcknowledgeFiling(val authorityRef: String? = null, val documentId: UUID? = null, val acknowledgedOn: LocalDate? = null)

/**
 * A filing's status on a day (PM-REG-008): FILED only with an acknowledgement; OVERDUE past its due day without one,
 * lodged or not; FILED_ACK_PENDING up to its due day once lodged under a documented deviation (PM-SYS-006) with the
 * acknowledgement still to come — not FILED, and still open; otherwise DUE.
 */
enum class FilingStatus { DUE, OVERDUE, FILED_ACK_PENDING, FILED }

/** A municipal filing task as it stands on a day, with the acknowledgement that filed it, if any, and its lodging under a deviation, if any. */
data class FilingOnDay(val task: StatutoryTask, val status: FilingStatus, val acknowledgement: FilingAcknowledgement?, val lodged: FilingLodged? = null)

/** Recording the acknowledgement was refused, and why. */
class FilingRefused(message: String) : RuntimeException(message)

/**
 * The evidence slot of the municipal filing tasks the sweep raises (Rule: PM-REG-001, PM-REG-002, PM-REG-008). A task is
 * FILED only by an acknowledgement carrying a non-blank authority reference or the id of a document stored for the
 * entrance; marking one without either is refused. The task is met on the day the authority acknowledged.
 */
@Service
class MunicipalFilings(
    private val tasks: StatutoryTaskRepository,
    private val met: StatutoryTaskMetRepository,
    private val acknowledgements: FilingAcknowledgementRepository,
    private val lodgings: FilingLodgedRepository,
    private val documents: Documents,
    private val aggregates: JdbcAggregateTemplate,
    private val gate: DeviationGate,
    private val clock: Clock,
) {

    /**
     * "Filed, acknowledgement to follow" (Rule: PM-REG-008, PM-SYS-006): the acknowledgement is a precondition of FILED
     * that cannot be skipped. With no deviation, or one without a reason, the act is refused; a deviation from anything
     * but LATE_UPLOAD is refused, and the act with it — nothing is written. Accepted, the deviation goes through
     * [DeviationGate] in this transaction and the task shows FILED_ACK_PENDING; it is FILED only by [acknowledge].
     */
    // Rule: PM-REG-008
    // Rule: PM-SYS-006
    @Transactional
    fun lodge(entranceId: UUID, taskId: UUID, request: LodgeFiling, recordedBy: UUID): FilingLodged {
        val task = filingTask(entranceId, taskId)
        if (lodgings.findByTaskIdIn(listOf(taskId)).isNotEmpty()) throw FilingRefused("the filing $taskId is already lodged, its acknowledgement to follow (PM-REG-008)")
        val named = request.precondition?.trim()?.takeIf { it.isNotEmpty() }
        if (named != null && PaperworkPrecondition.of(named) == null) throw DeviationRefused(named)
        val at = clock.instant()
        val today = LocalDate.parse(toSofiaDate(at))                                         // the legal today (PM-SYS-004)
        val on = request.filedOn ?: throw FilingRefused("the day the filing was lodged is required (PM-REG-008)")
        if (on.isAfter(today) || on.isBefore(LocalDate.parse(task.subject))) {
            throw FilingRefused("a filing lodged on $on is outside the election on ${task.subject} to today, $today (PM-REG-008)")
        }
        val reason = request.reason?.trim()?.takeIf { it.isNotEmpty() }
        val offered = if (named != null && reason != null) PreconditionOutcome.Deviation(named, reason, recordedBy.toString(), at) else null
        // The acknowledgement is not in hand: the precondition is unmet, and passes only by a documented LATE_UPLOAD deviation.
        val deviation = checkPrecondition(PaperworkPrecondition.LATE_UPLOAD.code, met = false, deviation = offered) as PreconditionOutcome.Deviation
        val id = UUID.randomUUID()
        val taken = gate.take(entranceId, MODULE, ACT, id, deviation)
        val basis = "filing $taskId lodged on $on, acknowledgement to follow, under deviation ${taken.deviationId}: $reason (PM-REG-008, PM-SYS-006)"
        return aggregates.insert(FilingLodged(id, taskId, entranceId, on, taken.deviationId, recordedBy, at, basis, ComplianceSweep.sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION))
    }

    // Rule: PM-REG-008
    private fun filingTask(entranceId: UUID, taskId: UUID): StatutoryTask {
        val task = tasks.findById(taskId)?.takeIf { it.entranceId == entranceId && it.ruleId in FILINGS }
            ?: throw FilingRefused("no municipal filing task $taskId in this entrance (PM-REG-001, PM-REG-002)")
        if (met.findAllById(listOf(taskId)).isNotEmpty()) throw FilingRefused("the filing $taskId is already FILED (PM-REG-008)")
        return task
    }

    // Rule: PM-REG-008
    @Transactional
    fun acknowledge(entranceId: UUID, taskId: UUID, request: AcknowledgeFiling, recordedBy: UUID): FilingAcknowledgement {
        val task = filingTask(entranceId, taskId)
        val ref = request.authorityRef?.trim()?.takeIf { it.isNotEmpty() }
        if (ref == null && request.documentId == null) {
            throw FilingRefused("a filing is FILED only with the authority's acknowledgement reference or a stored document (PM-REG-008)")
        }
        request.documentId?.let { if (documents.find(entranceId, it) == null) throw FilingRefused("no document $it is stored for this entrance (PM-REG-008)") }
        val at = clock.instant()
        val today = LocalDate.parse(toSofiaDate(at))                                         // the legal today (PM-SYS-004)
        val on = request.acknowledgedOn ?: throw FilingRefused("the day the authority acknowledged the filing is required (PM-REG-008)")
        if (on.isAfter(today) || on.isBefore(LocalDate.parse(task.subject))) {
            throw FilingRefused("an acknowledgement on $on is outside the election on ${task.subject} to today, $today (PM-REG-008)")
        }
        lodgings.findByTaskIdIn(listOf(taskId)).firstOrNull()?.takeIf { on.isBefore(it.filedOn) }?.let {
            throw FilingRefused("an acknowledgement on $on precedes the filing it acknowledges, lodged on ${it.filedOn} (PM-REG-008)")
        }
        val ack = aggregates.insert(FilingAcknowledgement(UUID.randomUUID(), taskId, entranceId, ref, request.documentId, on, recordedBy, at))
        val evidence = listOfNotNull(ref?.let { "reference $it" }, request.documentId?.let { "document $it" }).joinToString(" and ")
        aggregates.insert(StatutoryTaskMet(taskId, on, "acknowledged by the administration on $on with $evidence (acknowledgement ${ack.id})", at))
        return ack
    }

    /** The entrance's municipal filing tasks as they stand on [on], each with its acknowledgement. */
    // Rule: PM-REG-008
    @Transactional(readOnly = true)
    fun of(entranceId: UUID, on: LocalDate): List<FilingOnDay> {
        val filings = FILINGS.flatMap { tasks.findByEntranceIdAndRuleId(entranceId, it) }.sortedBy { it.dueOn }
        val metById = met.findAllById(filings.map { it.id }).associateBy { it.taskId }
        val ackByTask = acknowledgements.findByTaskIdIn(filings.map { it.id }).associateBy { it.taskId }
        val lodgedByTask = lodgings.findByTaskIdIn(filings.map { it.id }).associateBy { it.taskId }
        return filings.map { task ->
            val ack = ackByTask[task.id]
            val lodged = lodgedByTask[task.id]?.takeIf { it.filedOn <= on }
            val state = stateOn(task, metById[task.id]?.takeIf { ack != null }, on).state
            val status = when {
                state == TaskState.MET -> FilingStatus.FILED
                state == TaskState.OVERDUE -> FilingStatus.OVERDUE                          // lodged or not: past its due day, unfiled
                lodged != null -> FilingStatus.FILED_ACK_PENDING                            // not FILED: the task stays open
                else -> FilingStatus.DUE
            }
            FilingOnDay(task, status, ack?.takeIf { status == FilingStatus.FILED }, lodged)
        }
    }

    private companion object {
        const val MODULE = "compliance"
        const val ACT = "file-acknowledgement-to-follow"
        val FILINGS = listOf(ComplianceSweep.REG_FILING, ComplianceSweep.REG_CHANGE)
    }
}
