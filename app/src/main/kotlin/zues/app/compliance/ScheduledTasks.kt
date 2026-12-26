package zues.app.compliance

import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.time.Clock
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/** A task another module owes the entrance's compliance calendar: due on the day it states, with how it was reached. */
data class ScheduleTask(val ruleId: String, val subject: String, val dueOn: LocalDate, val basis: String)

/**
 * The compliance calendar's published door for a task another module raises (Rule: PM-MNT-005 — a technical passport's
 * measure; PM-MNT-006 — an asset's next inspection: a lift's (PM-MNT-007), the fire-safety servicing (PM-MNT-008), an
 * installation's (PM-MNT-009)). Stored as the sweep stores its own: its basis, the basis's SHA-256, the catalogue and the engine version;
 * once per entrance, rule and subject — the same subject scheduled again is the task already raised — never changed.
 * Its state on a day is [stateOn]'s, as every task's is. Only the rules in [SCHEDULED] are taken.
 */
@Service
class ScheduledTasks(
    private val tasks: StatutoryTaskRepository,
    private val met: StatutoryTaskMetRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val clock: Clock,
) {
    // Rule: PM-MNT-005, PM-MNT-006
    @Transactional
    fun schedule(entranceId: UUID, task: ScheduleTask): StatutoryTask {
        require(task.ruleId in SCHEDULED) { "${task.ruleId} raises no task through this door: ${SCHEDULED.joinToString()} only" }
        require(task.subject.isNotBlank() && task.subject.length <= 200 && task.basis.isNotBlank()) { "a scheduled task names its subject and its basis" }   // not-legal: a column width
        tasks.findByEntranceIdAndRuleId(entranceId, task.ruleId).firstOrNull { it.subject == task.subject }?.let { return it }
        return aggregates.insert(
            StatutoryTask(
                UUID.randomUUID(), entranceId, task.ruleId, task.subject, task.dueOn, task.basis, ComplianceSweep.sha256(task.basis),
                CATALOGUE_VERSION, ENGINE_VERSION, clock.instant().truncatedTo(ChronoUnit.MICROS),
            ),
        )
    }

    /**
     * The task [taskId] of the entrance met on [metOn], with what showed it — its evidence document named in [basis]
     * (Rule: PM-MNT-006). Once: a task already met keeps its first record. Only a task raised through this door.
     */
    // Rule: PM-MNT-006
    @Transactional
    fun complete(entranceId: UUID, taskId: UUID, metOn: LocalDate, basis: String): StatutoryTaskMet {
        val task = tasks.findById(taskId)?.takeIf { it.entranceId == entranceId && it.ruleId in SCHEDULED }
            ?: throw NoSuchElementException("no scheduled task $taskId in entrance $entranceId")
        require(basis.isNotBlank()) { "a task is met with what showed it" }
        met.findAllById(listOf(task.id)).firstOrNull()?.let { return it }
        return aggregates.insert(StatutoryTaskMet(task.id, metOn, basis, clock.instant().truncatedTo(ChronoUnit.MICROS)))
    }

    /** The entrance's tasks of [ruleId] as they stand on [on]. */
    // Rule: PM-MNT-005, PM-MNT-006
    @Transactional(readOnly = true)
    fun onDay(entranceId: UUID, ruleId: String, on: LocalDate): List<TaskOnDay> {
        val all = tasks.findByEntranceIdAndRuleId(entranceId, ruleId)
        val metById = met.findAllById(all.map { it.id }).associateBy { it.taskId }
        return all.map { stateOn(it, metById[it.id], on) }
    }

    companion object {
        const val MNT_PASSPORT_MEASURE = "PM-MNT-005"
        const val MNT_LIFT_INSPECTION = "PM-MNT-007"
        const val MNT_FIRE_SAFETY = "PM-MNT-008"
        const val MNT_INSTALLATION_INSPECTION = "PM-MNT-009"
        const val MNT_OUTDOOR_INSPECTION = "PM-MNT-010"
        val SCHEDULED = setOf(MNT_PASSPORT_MEASURE, MNT_LIFT_INSPECTION, MNT_FIRE_SAFETY, MNT_INSTALLATION_INSPECTION, MNT_OUTDOOR_INSPECTION)
    }
}
