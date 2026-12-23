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
 * measure). Stored as the sweep stores its own: its basis, the basis's SHA-256, the catalogue and the engine version;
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
    // Rule: PM-MNT-005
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

    /** The entrance's tasks of [ruleId] as they stand on [on]. */
    // Rule: PM-MNT-005
    @Transactional(readOnly = true)
    fun onDay(entranceId: UUID, ruleId: String, on: LocalDate): List<TaskOnDay> {
        val all = tasks.findByEntranceIdAndRuleId(entranceId, ruleId)
        val metById = met.findAllById(all.map { it.id }).associateBy { it.taskId }
        return all.map { stateOn(it, metById[it.id], on) }
    }

    companion object {
        const val MNT_PASSPORT_MEASURE = "PM-MNT-005"
        val SCHEDULED = setOf(MNT_PASSPORT_MEASURE)
    }
}
