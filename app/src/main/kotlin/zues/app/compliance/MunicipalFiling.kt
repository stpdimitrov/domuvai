package zues.app.compliance

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.evidence.Documents
import zues.kernel.toSofiaDate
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

/** What the administration gave back: its reference, a document already stored for the entrance, and the day it acknowledged. */
data class AcknowledgeFiling(val authorityRef: String? = null, val documentId: UUID? = null, val acknowledgedOn: LocalDate? = null)

/** A filing's status on a day (PM-REG-008): FILED only with an acknowledgement; otherwise DUE, or OVERDUE past its due day. */
enum class FilingStatus { DUE, OVERDUE, FILED }

/** A municipal filing task as it stands on a day, with the acknowledgement that filed it, if any. */
data class FilingOnDay(val task: StatutoryTask, val status: FilingStatus, val acknowledgement: FilingAcknowledgement?)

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
    private val documents: Documents,
    private val aggregates: JdbcAggregateTemplate,
    private val clock: Clock,
) {

    // Rule: PM-REG-008
    @Transactional
    fun acknowledge(entranceId: UUID, taskId: UUID, request: AcknowledgeFiling, recordedBy: UUID): FilingAcknowledgement {
        val task = tasks.findById(taskId)?.takeIf { it.entranceId == entranceId && it.ruleId in FILINGS }
            ?: throw FilingRefused("no municipal filing task $taskId in this entrance (PM-REG-001, PM-REG-002)")
        if (met.findAllById(listOf(taskId)).isNotEmpty()) throw FilingRefused("the filing $taskId is already FILED (PM-REG-008)")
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
        return filings.map { task ->
            val ack = ackByTask[task.id]
            val status = when (stateOn(task, metById[task.id]?.takeIf { ack != null }, on).state) {
                TaskState.MET -> FilingStatus.FILED
                TaskState.OVERDUE -> FilingStatus.OVERDUE
                TaskState.UPCOMING -> FilingStatus.DUE
            }
            FilingOnDay(task, status, ack?.takeIf { status == FilingStatus.FILED })
        }
    }

    private companion object {
        val FILINGS = listOf(ComplianceSweep.REG_FILING, ComplianceSweep.REG_CHANGE)
    }
}
