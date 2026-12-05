package zues.app.compliance

import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Configuration
import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.Repository
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import zues.app.assembly.HeldInYear
import zues.app.assembly.YearlyAssembly
import zues.app.registry.RegistryService
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** A statutory task the sweep raised, once per entrance, rule and subject (Rule: PM-SYS-011). Insert-only (Rule: PM-SEC-004). */
@Table("statutory_task")
data class StatutoryTask(
    @Id val id: UUID,
    val entranceId: UUID,
    val ruleId: String,
    /** what within the rule: for PM-GA-001, the calendar year */
    val subject: String,
    val dueOn: LocalDate,
    val basis: String,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val raisedAt: Instant,
)

/** A task a later sweep found met, once, with what showed it. Insert-only. */
@Table("statutory_task_met")
data class StatutoryTaskMet(@Id val taskId: UUID, val metOn: LocalDate, val basis: String, val recordedAt: Instant)

/** One night's sweep: what it raised, found met and failed on — what the staleness watchdog reads (STAGE1-ADDENDUM §3). */
@Table("sweep_run")
data class SweepRun(
    @Id val id: UUID,
    val sweptOn: LocalDate,
    val startedAt: Instant,
    val finishedAt: Instant,
    val entrances: Int,
    val raised: Int,
    val met: Int,
    val failed: Int,
)

interface StatutoryTaskRepository : Repository<StatutoryTask, UUID> {
    fun findByEntranceIdOrderByDueOnAscSubjectAsc(entranceId: UUID): List<StatutoryTask>
    fun findByEntranceIdAndRuleId(entranceId: UUID, ruleId: String): List<StatutoryTask>
}

interface StatutoryTaskMetRepository : Repository<StatutoryTaskMet, UUID> {
    fun findAllById(ids: Iterable<UUID>): List<StatutoryTaskMet>
}

enum class TaskState { UPCOMING, OVERDUE, MET }

/** A task as it stands on a day: MET once a sweep found it met by then, else OVERDUE past its due day, else UPCOMING. */
data class TaskOnDay(val task: StatutoryTask, val state: TaskState, val metOn: LocalDate?)

// Rule: PM-SYS-011
fun stateOn(task: StatutoryTask, met: StatutoryTaskMet?, on: LocalDate): TaskOnDay = when {
    met != null && met.metOn <= on -> TaskOnDay(task, TaskState.MET, met.metOn)
    on > task.dueOn -> TaskOnDay(task, TaskState.OVERDUE, null)
    else -> TaskOnDay(task, TaskState.UPCOMING, null)
}

/**
 * The compliance sweep (Rule: PM-SYS-011): every entrance's statutory tasks, raised without anyone remembering to.
 * Each entrance is swept in its own transaction, so one that fails does not hold back the rest; the run is recorded.
 * Its first and only source is the year's general assembly (PM-GA-001).
 */
@Service
class ComplianceSweep(
    private val registry: RegistryService,
    private val yearly: YearlyAssembly,
    private val tasks: StatutoryTaskRepository,
    private val met: StatutoryTaskMetRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val transactions: TransactionTemplate,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // Rule: PM-SYS-011
    fun run(): SweepRun {
        val started = clock.instant()
        val today = LocalDate.parse(toSofiaDate(started))      // the Sofia day (PM-SYS-004)
        val entrances = registry.listEntrances()
        var raised = 0
        var found = 0
        var failed = 0
        entrances.forEach { entrance ->
            try {
                val (r, m) = transactions.execute { sweep(entrance.id, today, started) }!!
                raised += r
                found += m
            } catch (e: RuntimeException) {
                failed++
                log.error("compliance sweep failed for entrance {} on {}", entrance.id, today, e)
            }
        }
        return aggregates.insert(SweepRun(UUID.randomUUID(), today, started, clock.instant(), entrances.size, raised, found, failed))
    }

    /**
     * One entrance on [today]: each open year's task is asked again and recorded met once an assembly was held in it;
     * then the year of [today] gets its task, due 31 December, unless it has one or its assembly is already held. A year
     * the entrance was never swept in gets none: the platform holds no record of assemblies before it. Returns how many
     * tasks were raised and how many found met.
     */
    // Rule: PM-GA-001
    internal fun sweep(entranceId: UUID, today: LocalDate, at: Instant): Pair<Int, Int> {
        val known = tasks.findByEntranceIdAndRuleId(entranceId, GA_YEARLY)
        val metIds = met.findAllById(known.map { it.id }).map { it.taskId }.toSet()
        var found = 0
        known.filter { it.id !in metIds }.forEach { task ->
            val held = yearly.heldIn(entranceId, task.subject.toInt())
            if (held.met) {
                aggregates.insert(StatutoryTaskMet(task.id, today, "held ${held.held} of ${held.required}; first on ${held.firstHeldOn} (assembly ${held.firstAssemblyId})", at))
                found++
            }
        }
        if (known.any { it.subject == today.year.toString() }) return 0 to found
        val held = yearly.heldIn(entranceId, today.year)
        if (held.met) return 0 to found
        aggregates.insert(yearTask(entranceId, held, today, at))
        return 1 to found
    }

    /** The entrance's tasks as they stand on [on], by due day — for compliance reporting. */
    // Rule: PM-SYS-011
    @Transactional(readOnly = true)
    fun of(entranceId: UUID, on: LocalDate): List<TaskOnDay> {
        val all = tasks.findByEntranceIdOrderByDueOnAscSubjectAsc(entranceId)
        val metById = met.findAllById(all.map { it.id }).associateBy { it.taskId }
        return all.map { stateOn(it, metById[it.id], on) }
    }

    companion object {
        const val GA_YEARLY = "PM-GA-001"

        /** The year's task: due on the last day of the calendar year the law counts in (PM-GA-001), with how it was reached. */
        // Rule: PM-GA-001
        fun yearTask(entranceId: UUID, held: HeldInYear, today: LocalDate, at: Instant): StatutoryTask {
            val due = LocalDate.of(held.year, 12, 31)
            val basis = "GA_ASSEMBLIES_PER_YEAR ${held.required} in calendar year ${held.year} (${held.requiredSource}); " +
                "held ${held.held} as swept on $today; due $due"
            val hash = MessageDigest.getInstance("SHA-256").digest(basis.toByteArray()).joinToString("") { "%02x".format(it) }
            return StatutoryTask(UUID.randomUUID(), entranceId, GA_YEARLY, held.year.toString(), due, basis, hash, CATALOGUE_VERSION, ENGINE_VERSION, at)
        }
    }
}

/**
 * The worker's night (ADR-003): the same application started with `DOMUVAI_WORKER_SWEEP=on` sweeps at 00:15 Sofia time,
 * so on 1 January the past year's open task already reads OVERDUE. The api leaves it off.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = ["domuvai.worker.sweep"], havingValue = "on")
class NightlySweep(private val sweep: ComplianceSweep) {
    // Rule: PM-SYS-011
    @Scheduled(cron = "0 15 0 * * *", zone = "Europe/Sofia")
    fun nightly() {
        sweep.run()
    }
}
