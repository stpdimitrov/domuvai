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
import zues.app.identity_org.EndedKeeping
import zues.app.identity_org.EndedMandates
import zues.app.identity_org.MandateStanding
import zues.app.money.FundHandovers
import zues.app.money.LedgerReads
import zues.app.money.MonthlyReports
import zues.app.registry.ClosedComplexContracts
import zues.app.registry.ContractStanding
import zues.app.registry.OwnershipChanges
import zues.app.registry.RegistryService
import zues.app.policy.Role
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import zues.law.MUNICIPAL_CHANGE_TERM_DAYS
import zues.law.MUNICIPAL_FILING_TERM_MONTHS
import zues.law.constantInForce
import zues.law.statutoryDeadline
import zues.law.statutoryMonthDeadline
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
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
    fun findById(id: UUID): StatutoryTask?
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
 * Its sources: the year's general assembly (PM-GA-001), the handover owed when a keeper's mandate ends (PM-GOV-018) and
 * the monthly income and expense report owed for every ended month (PM-REG-009), and a closed complex's management
 * contract that changed hands unentered with the Registry Agency (PM-ORG-007), and the municipal register's filing owed
 * after an election of a manager or a board (PM-REG-001, PM-REG-002).
 */
@Service
class ComplianceSweep(
    private val registry: RegistryService,
    private val yearly: YearlyAssembly,
    private val ended: EndedMandates,
    private val handovers: FundHandovers,
    private val ledger: LedgerReads,
    private val reports: MonthlyReports,
    private val contracts: ClosedComplexContracts,
    private val ownership: OwnershipChanges,
    private val standing: MandateStanding,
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

    /** One entrance on [today], each source in turn. Returns how many tasks were raised and how many found met. */
    // Rule: PM-SYS-011
    internal fun sweep(entranceId: UUID, today: LocalDate, at: Instant): Pair<Int, Int> {
        val (yearRaised, yearMet) = sweepYear(entranceId, today, at)
        val (handoverRaised, handoverMet) = sweepHandovers(entranceId, today, at)
        val (reportRaised, reportMet) = sweepReports(entranceId, today, at)
        val (entryRaised, entryMet) = sweepContractEntry(entranceId, today, at)
        val filingRaised = sweepMunicipalFiling(entranceId, today, at)
        return (yearRaised + handoverRaised + reportRaised + entryRaised + filingRaised) to (yearMet + handoverMet + reportMet + entryMet)
    }

    /**
     * The year's assembly on [today]: each open year's task is asked again and recorded met once an assembly was held in it;
     * then the year of [today] gets its task, due 31 December, unless it has one or its assembly is already held. A year
     * the entrance was never swept in gets none: the platform holds no record of assemblies before it. Returns how many
     * tasks were raised and how many found met.
     */
    // Rule: PM-GA-001
    private fun sweepYear(entranceId: UUID, today: LocalDate, at: Instant): Pair<Int, Int> {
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

    /**
     * One entrance's handovers on [today] (Rule: PM-GOV-018): every keeping of the book and fund that has ended on record
     * — the manager's or the board chair's mandate, by its end recorded or its successor begun ([EndedMandates]) — owes a
     * handover act naming its holder as the outgoing side ([FundHandovers]). An open task is recorded met on the day the
     * act was recorded; an ended keeping with no task and no act gets one, due the day it ended, so from the next day it
     * reads OVERDUE until met. One already handed over raises none. Returns how many were raised and how many found met.
     */
    // Rule: PM-GOV-018
    private fun sweepHandovers(entranceId: UUID, today: LocalDate, at: Instant): Pair<Int, Int> {
        val known = tasks.findByEntranceIdAndRuleId(entranceId, GOV_HANDOVER).associateBy { it.subject }
        val metIds = met.findAllById(known.values.map { it.id }).map { it.taskId }.toSet()
        var raised = 0
        var found = 0
        ended.endedBy(entranceId, today).forEach { keeping ->
            val task = known[keeping.mandateId.toString()]
            if (task != null && task.id in metIds) return@forEach
            val act = handovers.firstBy(entranceId, keeping.partyId, keeping.validFrom)
            when {
                task != null && act != null -> {
                    aggregates.insert(StatutoryTaskMet(task.id, act.recordedOn, "handover statement ${act.statementId} names party ${keeping.partyId} as outgoing; handed over on ${act.handoverOn}, recorded on ${act.recordedOn}", at))
                    found++
                }
                task == null && act == null -> {
                    aggregates.insert(handoverTask(entranceId, keeping, today, at))
                    raised++
                }
            }
        }
        return raised to found
    }

    /**
     * One entrance's monthly reports on [today] (Rule: PM-REG-009): an open task is recorded met on the sweep that finds
     * its month's report posted ([MonthlyReports]) — the port names the month, not the day. Then every ended month from
     * the first the entrance keeps its accounts on the platform — the month of its first journal ([LedgerReads]) — to
     * the last one ended, with no posted report and no task, gets one, due the month's last day: the report is owed once
     * the month has ended, and the rule adds no period. An entrance with no journal raises none. Returns how many tasks
     * were raised and how many found met.
     */
    // Rule: PM-REG-009
    private fun sweepReports(entranceId: UUID, today: LocalDate, at: Instant): Pair<Int, Int> {
        val known = tasks.findByEntranceIdAndRuleId(entranceId, REG_MONTHLY_REPORT).associateBy { it.subject }
        val metIds = met.findAllById(known.values.map { it.id }).map { it.taskId }.toSet()
        val posted = reports.postedMonths(entranceId)
        var found = 0
        known.values.filter { it.id !in metIds && YearMonth.parse(it.subject) in posted }.forEach { task ->
            aggregates.insert(StatutoryTaskMet(task.id, today, "the report of ${task.subject} is posted, as swept on $today", at))
            found++
        }
        val lastEnded = YearMonth.from(today).minusMonths(1)
        val first = ledger.journal(entranceId, LocalDate.EPOCH, lastEnded.atEndOfMonth()).journals.firstOrNull()?.valueDate ?: return 0 to found
        var raised = 0
        generateSequence(YearMonth.from(first)) { it.plusMonths(1) }.takeWhile { !it.isAfter(lastEnded) }
            .filter { it !in posted && it.toString() !in known }
            .forEach { month ->
                aggregates.insert(reportTask(entranceId, month, first, today, at))
                raised++
            }
        return raised to found
    }

    /**
     * A closed complex's contract entry on [today] (Rule: PM-ORG-007): an unregistered contract is not opposable to later
     * buyers, so an ownership change ([OwnershipChanges]) on a day the entrance had no contract entered with the Registry
     * Agency ([ClosedComplexContracts] — none at all, or one with no entry by then) raises a task, due that day, one at a
     * time per entrance. An open task is recorded met on the sweep that finds the contract entered; a change after that
     * day with the entry missing again raises a new one. An entrance of any other management form raises none, and none is
     * raised for a past change once the contract stands entered. Returns how many were raised and how many found met.
     */
    // Rule: PM-ORG-007
    private fun sweepContractEntry(entranceId: UUID, today: LocalDate, at: Instant): Pair<Int, Int> {
        val standing = contracts.standing(entranceId, today)
        if (standing == ContractStanding.NOT_CLOSED_COMPLEX) return 0 to 0
        val known = tasks.findByEntranceIdAndRuleId(entranceId, ORG_CONTRACT_ENTRY)
        val metById = met.findAllById(known.map { it.id }).associateBy { it.taskId }
        val open = known.filter { it.id !in metById }
        if (standing == ContractStanding.REGISTERED) {
            open.forEach { aggregates.insert(StatutoryTaskMet(it.id, today, "the management contract stands entered with the Registry Agency, as swept on $today", at)) }
            return 0 to open.size
        }
        if (open.isNotEmpty()) return 0 to 0
        val lastMet = metById.values.maxOfOrNull { it.metOn }
        val change = ownership.changedOn(entranceId, today)
            .filter { lastMet == null || it > lastMet }
            .map { it to contracts.standing(entranceId, it) }
            .firstOrNull { (_, then) -> then == ContractStanding.NO_CONTRACT || then == ContractStanding.UNREGISTERED }
            ?: return 0 to 0
        aggregates.insert(contractEntryTask(entranceId, change.first, change.second, today, at))
        return 1 to 0
    }

    /**
     * The municipal register on [today] (Rule: PM-REG-001, PM-REG-002): every election of a manager or a board whose
     * mandates are in force — the mandates' first day, one task however many seats it filled ([MandateStanding], read
     * through identity_org's published answer) — owes a filing. The first on record, with no manager or board in force the
     * day before, files the condominium's data (PM-REG-001); a later one changes the filed data and is notified
     * (PM-REG-002), so a change re-opens the filing as a task of its own. Both rules reach a later election; the change's
     * term, the shorter, is the strictest reading and is the one applied. A task is FILED only by an authority's
     * acknowledgement ([MunicipalFilings], PM-REG-008): the sweep never finds one met itself. Returns how many it raised.
     */
    // Rule: PM-REG-001
    // Rule: PM-REG-002
    private fun sweepMunicipalFiling(entranceId: UUID, today: LocalDate, at: Instant): Int {
        val known = (tasks.findByEntranceIdAndRuleId(entranceId, REG_FILING) + tasks.findByEntranceIdAndRuleId(entranceId, REG_CHANGE)).map { it.subject }.toSet()
        val elections = standing.of(entranceId, today).filter { it.role in EXECUTIVE }.map { it.validFrom }.distinct().sorted()
        var raised = 0
        elections.filter { it.toString() !in known }.forEach { electedOn ->
            val before = standing.of(entranceId, electedOn.minusDays(1)).count { it.role in EXECUTIVE }
            filingTask(entranceId, electedOn, before, today, at)?.let {
                aggregates.insert(it)
                raised++
            }
        }
        return raised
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
        const val GOV_HANDOVER = "PM-GOV-018"
        const val REG_MONTHLY_REPORT = "PM-REG-009"
        const val ORG_CONTRACT_ENTRY = "PM-ORG-007"
        const val REG_FILING = "PM-REG-001"
        const val REG_CHANGE = "PM-REG-002"
        private val EXECUTIVE = setOf(Role.BM, Role.MB)

        /** The year's task: due on the last day of the calendar year the law counts in (PM-GA-001), with how it was reached. */
        // Rule: PM-GA-001
        fun yearTask(entranceId: UUID, held: HeldInYear, today: LocalDate, at: Instant): StatutoryTask {
            val due = LocalDate.of(held.year, 12, 31)
            val basis = "GA_ASSEMBLIES_PER_YEAR ${held.required} in calendar year ${held.year} (${held.requiredSource}); " +
                "held ${held.held} as swept on $today; due $due"
            return StatutoryTask(UUID.randomUUID(), entranceId, GA_YEARLY, held.year.toString(), due, basis, sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION, at)
        }

        /**
         * The handover's task, once per ended mandate (Rule: PM-GOV-018): due the day the keeping ended — no period of the
         * law's is added — with how it was reached.
         */
        // Rule: PM-GOV-018
        fun handoverTask(entranceId: UUID, keeping: EndedKeeping, today: LocalDate, at: Instant): StatutoryTask {
            val basis = "handover act owed by the outgoing ${keeping.role} (party ${keeping.partyId}; mandate ${keeping.mandateId} from ${keeping.validFrom}), " +
                "whose mandate ended on record on ${keeping.endedOn}; no handover statement names that party as outgoing as swept on $today; due ${keeping.endedOn}"
            return StatutoryTask(UUID.randomUUID(), entranceId, GOV_HANDOVER, keeping.mandateId.toString(), keeping.endedOn, basis, sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION, at)
        }

        /**
         * The month's report task, once per entrance and ended month (Rule: PM-REG-009): due the month's last day — no
         * period of the law's is added — with how it was reached.
         */
        // Rule: PM-REG-009
        fun reportTask(entranceId: UUID, month: YearMonth, firstJournalOn: LocalDate, today: LocalDate, at: Instant): StatutoryTask {
            val due = month.atEndOfMonth()
            val basis = "monthly income and expense report of $month owed once the month ended; accounts kept on the platform " +
                "from the first journal on $firstJournalOn; no posted report as swept on $today; due $due"
            return StatutoryTask(UUID.randomUUID(), entranceId, REG_MONTHLY_REPORT, month.toString(), due, basis, sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION, at)
        }

        /**
         * The contract entry's task, once per flagged ownership change (Rule: PM-ORG-007): due the day ownership changed —
         * no period of the law's is added — with how it was reached.
         */
        // Rule: PM-ORG-007
        fun contractEntryTask(entranceId: UUID, changedOn: LocalDate, then: ContractStanding, today: LocalDate, at: Instant): StatutoryTask {
            val why = if (then == ContractStanding.NO_CONTRACT) "no management contract on record" else "a management contract with no Registry Agency entry"
            val basis = "closed complex: ownership changed on $changedOn with $why, not opposable to the later buyer; " +
                "no entry reference as swept on $today; due $changedOn"
            return StatutoryTask(UUID.randomUUID(), entranceId, ORG_CONTRACT_ENTRY, changedOn.toString(), changedOn, basis, sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION, at)
        }

        /**
         * The municipal filing's task, once per election (Rule: PM-REG-001, PM-REG-002): with no manager or board in
         * force the day before ([inForceBefore] 0), the filing, due within the filing term of the election; otherwise the
         * change's notice, due within the change term. Each term is the one in force on the election day (PM-SYS-002),
         * counted through the one deadline utility (PM-SYS-005). None on a day the law holds no term for.
         */
        // Rule: PM-REG-001
        // Rule: PM-REG-002
        // TODO(legal): PM-REG-001 — MUNICIPAL_FILING_TERM_MONTHS is unconfirmed (one month, or the 14 days some administrations state).
        // TODO(legal): PM-REG-002 — MUNICIPAL_CHANGE_TERM_DAYS is unconfirmed (the catalogue's "commonly 14 days").
        fun filingTask(entranceId: UUID, electedOn: LocalDate, inForceBefore: Int, today: LocalDate, at: Instant): StatutoryTask? {
            val on = electedOn.toString()
            val change = inForceBefore > 0
            val term = constantInForce(if (change) MUNICIPAL_CHANGE_TERM_DAYS else MUNICIPAL_FILING_TERM_MONTHS, on) ?: return null
            val due = LocalDate.parse(
                if (change) statutoryDeadline(on, term.value.toInt(), on) else statutoryMonthDeadline(on, term.value.toInt(), on),
            )
            val what = if (change) "change of the filed data: a manager or board elected on $on, with $inForceBefore manager or board mandate(s) in force the day before, notified"
            else "the condominium's data filed after the election of its manager or board on $on"
            val basis = "$what to the municipal register within ${term.code} ${term.value} (${term.source}${if (term.verified) "" else ", unconfirmed"}) of $on; " +
                "no acknowledgement as swept on $today; due $due"
            return StatutoryTask(UUID.randomUUID(), entranceId, if (change) REG_CHANGE else REG_FILING, on, due, basis, sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION, at)
        }

        private fun sha256(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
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
