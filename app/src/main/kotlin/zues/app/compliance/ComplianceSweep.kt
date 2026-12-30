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
import zues.app.EntranceScope
import zues.app.assembly.HeldInYear
import zues.app.assembly.MinutesDue
import zues.app.assembly.MinutesOwed
import zues.app.assembly.YearlyAssembly
import zues.app.identity_org.AssociationReading
import zues.app.identity_org.EndedKeeping
import zues.app.identity_org.FoundedAssociation
import zues.app.identity_org.EndedMandates
import zues.app.identity_org.FirmRegistration
import zues.app.identity_org.ExecutiveForm
import zues.app.identity_org.FirmInForce
import zues.app.identity_org.Governance
import zues.app.identity_org.InsuranceBreach
import zues.app.identity_org.InsuranceStanding
import zues.app.identity_org.InsuranceStatus
import zues.app.identity_org.MandateStanding
import zues.app.identity_org.PmRegistrationEntries
import zues.app.identity_org.StandingKind
import zues.app.identity_org.StandingMandate
import zues.app.money.FundHandovers
import zues.app.money.LedgerReads
import zues.app.money.MonthlyReports
import zues.app.registry.ClosedComplexContracts
import zues.app.registry.ContractStanding
import zues.app.registry.DeclaredDataChange
import zues.app.registry.DeclaredDataChanges
import zues.app.registry.DeclarationsOwed
import zues.app.registry.OwedDeclaration
import zues.app.registry.FilingParticulars
import zues.app.registry.OwnershipChanges
import zues.app.registry.RegistryService
import zues.app.policy.Role
import zues.kernel.calendarDaysBetween
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.Constant
import zues.law.FOUNDING_BULSTAT_TERM_DAYS
import zues.law.FOUNDING_FILING_TERM_DAYS
import zues.law.ENGINE_VERSION
import zues.law.MUNICIPAL_CHANGE_TERM_DAYS
import zues.law.MUNICIPAL_FILING_TERM_MONTHS
import zues.law.PMC_INSURANCE_CONCLUDE_DAYS
import zues.law.PMC_INSURANCE_SUBMIT_DAYS
import zues.law.REGISTRATION_RENEWAL_APPLY_BEFORE_MONTHS
import zues.law.REGISTRATION_RENEWAL_REMINDER_DAYS
import zues.law.awaitingStart
import zues.law.constantInForce
import zues.law.statutoryDeadline
import zues.law.statutoryMonthDeadline
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/** What a change task's subject begins with, apart from an acquisition's (Rule: PM-BOOK-003). */
private const val CHANGE_SUBJECT = "change/"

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

/**
 * A task as it stands on a day: MET once a sweep found it met by then, else OVERDUE past its due day, else UPCOMING.
 * [reminderDays] is the reminder stage an open renewal task is in that day (PM-PMC-002) — none for any other task.
 */
data class TaskOnDay(val task: StatutoryTask, val state: TaskState, val metOn: LocalDate?, val reminderDays: Int? = null)

/**
 * The reminder stage on [on] of a renewal due on [dueOn] (Rule: PM-PMC-002): the nearest of [reminders] (days before the
 * due day) already reached — none before the earliest, the last one from then to the due day and past it.
 */
// Rule: PM-PMC-002
fun reminderStage(dueOn: LocalDate, on: LocalDate, reminders: List<Int>): Int? {
    val left = calendarDaysBetween(on, dueOn)                  // the one day count (PM-SYS-005)
    return reminders.filter { left <= it }.minOrNull()
}

/** The reminder periods in force on [on] (PM-SYS-002), days before the expiry, or none on a day the law holds none for. */
// Rule: PM-PMC-002
// TODO(legal): PM-PMC-002 — REGISTRATION_RENEWAL_REMINDER_DAYS is the catalogue's 180/90/30, unconfirmed.
internal fun renewalReminders(on: LocalDate): Pair<Constant, List<Int>>? =
    constantInForce(REGISTRATION_RENEWAL_REMINDER_DAYS, on.toString())?.let { c -> c to c.value.split(",").map { it.trim().toInt() } }

/**
 * The last day to apply for renewing a registration valid until [validUntil] (Rule: PM-PMC-002), with its basis: the
 * term in force on [on], else the term of Наредба РД-02-20-1 чл. 15 ал. 6 still waiting for its start — the strictest
 * reading, since the reminders only move earlier for it and the due day stays the expiry. None where neither is held.
 * A reminder's anchor, not a deadline: it is counted back from the expiry, never rolled off a non-working day.
 */
// Rule: PM-PMC-002
// TODO(legal): PM-PMC-002 — REGISTRATION_RENEWAL_APPLY_BEFORE_MONTHS waits for the day ЕИСЕС starts operating.
internal fun renewalApplyBy(validUntil: LocalDate, on: LocalDate): Pair<LocalDate, String>? {
    constantInForce(REGISTRATION_RENEWAL_APPLY_BEFORE_MONTHS, on.toString())?.let { c ->
        return validUntil.minusMonths(c.value.toLong()) to "${c.code} ${c.value} (${c.source}${if (c.verified) "" else ", unconfirmed"})"
    }
    val w = awaitingStart(REGISTRATION_RENEWAL_APPLY_BEFORE_MONTHS) ?: return null
    return validUntil.minusMonths(w.value.toLong()) to "${w.code} ${w.value} (${w.source}; from ${w.startsWhen}; unconfirmed)"
}

/** The day the renewal's reminders count back to: the last day to apply where one is held, else the expiry. */
// Rule: PM-PMC-002
internal fun renewalAnchor(validUntil: LocalDate, on: LocalDate): LocalDate = renewalApplyBy(validUntil, on)?.first ?: validUntil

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
 * after an election of a manager or a board (PM-REG-001, PM-REG-002) and the notice of a later change of a member's contact
 * or of the executive's form or holder (PM-REG-002), and the renewal of the managing firm's registration
 * before its certificate expires (PM-PMC-002), and the firm's professional liability insurance (PM-PMC-003), and the
 * minutes of an assembly that met (PM-GA-019), and the election of a manager's or a board member's successor (PM-GOV-004),
 * and the controller's yearly cashbox audit (PM-GOV-007), and an owner's or user's overdue declaration for the book,
 * on acquiring or on a change of the declared data (PM-BOOK-003), and the municipal-register filing owed after an owners' association's founding meeting
 * (PM-GOV-012; its BULSTAT task follows the certificate, [FoundingFilings]), and an association's reporting task for an
 * ended year with no declaration of activity (PM-REG-012; kept by [AssociationActivities], it has no due day).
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
    private val registrations: PmRegistrationEntries,
    private val minutesDue: MinutesDue,
    private val cashbox: CashboxReportRepository,
    private val particulars: FilingParticulars,
    private val governance: Governance,
    private val acknowledgements: FilingAcknowledgementRepository,
    private val tasks: StatutoryTaskRepository,
    private val met: StatutoryTaskMetRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val transactions: TransactionTemplate,
    private val clock: Clock,
    private val declarations: DeclarationsOwed,
    private val associations: AssociationReading,
    private val firmsInForce: FirmInForce,
    private val activities: AssociationActivities,
    private val declaredChanges: DeclaredDataChanges,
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
        val filingRaised = sweepMunicipalFiling(entranceId, today, at) + sweepFiledChanges(entranceId, today, at)
        val (renewalRaised, renewalMet) = sweepRenewals(entranceId, today, at)
        val (insuranceRaised, insuranceMet) = sweepInsurance(entranceId, today, at)
        val (minutesRaised, minutesMet) = sweepMinutes(entranceId, today, at)
        val (electionRaised, electionMet) = sweepElections(entranceId, today, at)
        val auditRaised = sweepCashboxAudit(entranceId, today, at)
        val (declarationRaised, declarationMet) = sweepDeclarations(entranceId, today, at)
        val (changeRaised, changeMet) = sweepDeclaredChanges(entranceId, today, at)
        val foundingRaised = sweepFounding(entranceId, today, at)
        val activityRaised = activities.sweep(entranceId, today, at)               // PM-REG-012
        return (changeRaised + activityRaised + foundingRaised + declarationRaised + yearRaised + handoverRaised + reportRaised + entryRaised + filingRaised + renewalRaised + insuranceRaised + minutesRaised + electionRaised + auditRaised) to
            (changeMet + declarationMet + yearMet + handoverMet + reportMet + entryMet + renewalMet + insuranceMet + minutesMet + electionMet)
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
     * (PM-REG-002), so a change re-opens the filing as a task of its own — unless it leaves a manager's holder as it was
     * the day before ([executiveOn]): the same manager elected again changes nothing filed. Both rules reach a later election; the change's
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
            val now = executiveOn(entranceId, electedOn)
            if (now.form == ExecutiveForm.MANAGER && now == executiveOn(entranceId, electedOn.minusDays(1))) return@forEach
            val before = standing.of(entranceId, electedOn.minusDays(1)).count { it.role in EXECUTIVE }
            filingTask(entranceId, electedOn, before, today, at)?.let {
                aggregates.insert(it)
                raised++
            }
        }
        return raised
    }

    /**
     * A change of the filed data that is no election (Rule: PM-REG-002) on [today]. Once the data stand filed — every
     * filing task acknowledged (PM-REG-008), none open — the latest acknowledgement's day is what was filed; an open
     * filing carries any later change, as it is filed with what stands when it is made. After that day, a contact
     * entered for a member of the management body in office that day ([FilingParticulars], registry's published read),
     * the executive's form changing from the one in force that day ([Governance], identity_org's published read — a
     * board's place taken by a firm alone, or no executive left), or another holder of it ([executiveOn]), re-opens the
     * filing as a change notice dated the first day changed — where a vacancy came before a new holder, the day the new
     * holder's mandate began — due within the change term in force that day. The same holder under a new mandate is no
     * change of holder. An election on a day is [sweepMunicipalFiling]'s. The
     * registry holds no change of the entrance's own management form: it is set once, when the entrance is registered,
     * so there is none to read. Returns how many it raised.
     */
    // Rule: PM-REG-002
    private fun sweepFiledChanges(entranceId: UUID, today: LocalDate, at: Instant): Int {
        val filings = tasks.findByEntranceIdAndRuleId(entranceId, REG_FILING) + tasks.findByEntranceIdAndRuleId(entranceId, REG_CHANGE)
        if (filings.isEmpty()) return 0
        val acks = acknowledgements.findByTaskIdIn(filings.map { it.id }).associateBy { it.taskId }
        if (filings.any { it.id !in acks }) return 0
        val filedOn = acks.values.maxOf { it.acknowledgedOn }
        val contacts = particulars.contactsEntered(entranceId)
            .map { it.partyId to LocalDate.parse(toSofiaDate(it.enteredAt)) }           // the Sofia day entered (PM-SYS-004)
            .filter { (party, on) -> on > filedOn && on <= today && standing.of(entranceId, on).any { it.role in EXECUTIVE && it.partyId == party } }
        val filed = executiveOn(entranceId, filedOn)
        val executiveChangedOn = if (executiveOn(entranceId, today) == filed) null else {
            val changed = generateSequence(filedOn.plusDays(1)) { it.plusDays(1) }.takeWhile { it <= today }
                .map { it to executiveOn(entranceId, it) }.filter { it.second != filed }
            // A vacancy is not the new holder: the notice is dated the new mandate's first day, where one has begun.
            (changed.firstOrNull { (_, e) -> e.form != null && !(e.form == filed.form && e.holders.isEmpty()) } ?: changed.first()).first
        }
        val changedOn = (contacts.map { it.second } + listOfNotNull(executiveChangedOn)).minOrNull() ?: return 0
        val what = contacts.filter { it.second == changedOn }.map { it.first }.distinct().map { "the contact of party $it, a member of the management body, entered on $changedOn" } +
            listOfNotNull(executiveChangedOn?.takeIf { it == changedOn }?.let { executiveChange(filed, executiveOn(entranceId, it), it) })
        val task = changeTask(entranceId, changedOn, "${what.joinToString("; ")}, after the filing acknowledged on $filedOn", today, at) ?: return 0
        aggregates.insert(task)
        return 1
    }

    /**
     * The executive on a day: its form and who holds it — under a manager the `BM` mandates and the firm in force, under
     * a board the firm in force beside it (the board's own members change by election). A holder is the party, or the
     * mandate itself where it names none.
     */
    private data class Executive(val form: ExecutiveForm?, val holders: Set<UUID>)

    // Rule: PM-REG-002
    private fun executiveOn(entranceId: UUID, on: LocalDate): Executive {
        val form = governance.of(entranceId, on).executive ?: return Executive(null, emptySet())
        val managers = if (form != ExecutiveForm.MANAGER) emptyList()
        else standing.of(entranceId, on).filter { it.role == Role.BM }.map { it.partyId ?: it.mandateId }
        return Executive(form, (managers + listOfNotNull(firmsInForce.of(entranceId, on)?.firmId)).toSet())
    }

    // Rule: PM-REG-002
    private fun executiveChange(filed: Executive, now: Executive, on: LocalDate) =
        if (now.form != filed.form) "the executive's form ${filed.form ?: "none"} became ${now.form ?: "none"} on $on"
        else "the executive's holder changed from ${filed.holders.joinToString().ifEmpty { "none" }} to ${now.holders.joinToString().ifEmpty { "none" }} on $on"

    /**
     * The managing firm's registration on [today] (Rule: PM-PMC-002): the certificate is time-limited, so each firm's
     * mandate in force that day whose register entry ([PmRegistrationEntries], identity_org's published read) expires
     * within the earliest reminder period raises one renewal task, due the entry's valid-until day — once per mandate and
     * valid-until day. An open task is recorded met by the sweep that finds a later entry of the same mandate valid past
     * it, or, the renewal no longer required, by the first sweep on or after the day the mandate ended, where it ended
     * while the certificate still held. A mandate with no entry is PM-PMC-001's, not a renewal; an entrance no firm manages raises none. Returns how many
     * were raised and how many found met.
     */
    // Rule: PM-PMC-002
    private fun sweepRenewals(entranceId: UUID, today: LocalDate, at: Instant): Pair<Int, Int> {
        val firms = registrations.standingOf(entranceId)
        if (firms.isEmpty()) return 0 to 0
        val known = tasks.findByEntranceIdAndRuleId(entranceId, PMC_RENEWAL)
        val metIds = met.findAllById(known.map { it.id }).map { it.taskId }.toSet()
        val latest = firms.associateBy { it.mandateId.toString() }
        var found = 0
        known.filter { it.id !in metIds }.forEach { task ->
            val firm = latest[task.subject.substringBefore('/')] ?: return@forEach
            val basis = renewedBy(firm, task.dueOn, today) ?: endedBy(firm, task.dueOn, today) ?: return@forEach
            aggregates.insert(StatutoryTaskMet(task.id, today, basis, at))
            found++
        }
        val (reminders, offsets) = renewalReminders(today) ?: return 0 to found
        val subjects = known.map { it.subject }.toSet()
        var raised = 0
        firms.filter { it.validFrom <= today && (it.endsOn == null || today < it.endsOn) }.forEach { firm ->
            val entry = firm.entry ?: return@forEach
            if (renewalSubject(firm.mandateId, entry.validUntil) in subjects) return@forEach
            if (reminderStage(renewalAnchor(entry.validUntil, today), today, offsets) == null) return@forEach
            aggregates.insert(renewalTask(entranceId, firm, reminders, today, at))
            raised++
        }
        return raised to found
    }

    /** The met basis where a later register entry of [firm]'s mandate is valid past [dueOn] — the registration renewed. */
    // Rule: PM-PMC-002
    private fun renewedBy(firm: FirmRegistration, dueOn: LocalDate, today: LocalDate): String? {
        val entry = firm.entry ?: return null
        if (entry.validUntil <= dueOn) return null
        return "register entry ${entry.entryId} (no. ${entry.registerNo}) valid until ${entry.validUntil}, past $dueOn, as swept on $today"
    }

    /**
     * The met basis where [firm]'s mandate ended by [today] with its last day on or before [dueOn], the certificate's
     * valid-until (Rule: PM-PMC-002): the firm no longer manages the entrance, so the renewal is not required. Never while
     * the mandate is in force; a mandate that outran its certificate leaves the task open, overdue.
     */
    // Rule: PM-PMC-002
    private fun endedBy(firm: FirmRegistration, dueOn: LocalDate, today: LocalDate): String? {
        val out = firm.endsOn ?: return null                                         // the first day out of force
        val lastDay = out.minusDays(1)
        if (today < out || lastDay > dueOn) return null
        return "the firm's mandate ended on $lastDay (mandate ${firm.mandateId}, out of force from $out), on or before the " +
            "registration's valid-until $dueOn: renewal not required (PM-PMC-002), as swept on $today"
    }

    /**
     * The managing firm's liability insurance on [today] (Rule: PM-PMC-003): each firm's mandate in force that day is read
     * through identity_org's published [FirmRegistration.insuranceOn]; a NON_COMPLIANT standing raises one task per
     * mandate and breach (GAP, LATE_CONCLUSION, LATE_SUBMISSION) that has no open task, due the day it was first found —
     * the rule's terms are already spent in the finding, so no new one is added. An open task is recorded met by the
     * sweep that finds its breach gone from the standing (none left is COMPLIANT), or, no longer required, by the first
     * sweep on or after the day the firm's mandate ended. A breach that returns after its task was met raises a new one.
     * An entrance no firm manages raises none. Returns how many were raised and how many found met.
     */
    // Rule: PM-PMC-003
    private fun sweepInsurance(entranceId: UUID, today: LocalDate, at: Instant): Pair<Int, Int> {
        val firms = registrations.standingOf(entranceId)
        if (firms.isEmpty()) return 0 to 0
        val known = tasks.findByEntranceIdAndRuleId(entranceId, PMC_INSURANCE)
        val metIds = met.findAllById(known.map { it.id }).map { it.taskId }.toSet()
        val byMandate = firms.associateBy { it.mandateId.toString() }
        val inForce = firms.filter { it.validFrom <= today && (it.endsOn == null || today < it.endsOn) }
        val standings = inForce.associate { it.mandateId.toString() to it.insuranceOn(today) }
        var found = 0
        val open = known.filter { it.id !in metIds }.filterNot { task ->
            val (mandate, breach) = task.subject.split('/').let { it[0] to InsuranceBreach.valueOf(it[1]) }
            val firm = byMandate[mandate] ?: return@filterNot false
            val basis = insuranceEndedBy(firm, today) ?: standings[mandate]?.let { insuranceCured(it, breach, firm) } ?: return@filterNot false
            aggregates.insert(StatutoryTaskMet(task.id, today, basis, at))
            found++
            true
        }
        val openSubjects = open.map { it.subject.substringBeforeLast('/') }.toSet()
        var raised = 0
        inForce.forEach { firm ->
            val standing = standings.getValue(firm.mandateId.toString())
            if (standing.status != InsuranceStatus.NON_COMPLIANT) return@forEach
            standing.breaches.filter { insuranceKey(firm.mandateId, it) !in openSubjects }.forEach { breach ->
                aggregates.insert(insuranceTask(entranceId, firm, standing, breach, today, at))
                raised++
            }
        }
        return raised to found
    }

    /** The met basis where [standing] no longer holds [breach] — the firm's insurance cured of it (Rule: PM-PMC-003). */
    // Rule: PM-PMC-003
    private fun insuranceCured(standing: InsuranceStanding, breach: InsuranceBreach, firm: FirmRegistration): String? {
        if (breach in standing.breaches) return null
        return "the firm's liability insurance (mandate ${firm.mandateId}) no longer shows $breach: ${standing.status} with " +
            "${standing.policies.size} policy record(s) as swept on ${standing.on}"
    }

    /** The met basis where [firm]'s mandate is out of force by [today]: the firm no longer manages the entrance (Rule: PM-PMC-003). */
    // Rule: PM-PMC-003
    private fun insuranceEndedBy(firm: FirmRegistration, today: LocalDate): String? {
        val out = firm.endsOn ?: return null
        if (today < out) return null
        return "the firm's mandate ended on ${out.minusDays(1)} (mandate ${firm.mandateId}, out of force from $out): " +
            "its liability insurance is no longer required (PM-PMC-003), as swept on $today"
    }

    /**
     * The minutes of every assembly that met, on [today] (Rule: PM-GA-019): "day 8 without minutes raises an overdue
     * compliance task". Once the last day ([MinutesDue], counted under the period in force on the day it met) has passed
     * with no protocol posted by it, the assembly gets one task, due that last day, so it reads OVERDUE at once. Minutes
     * posted late, after the last day, still get it — the breach was on record on day 8, whenever the sweep ran — and an
     * open task is recorded met on the day the protocol was posted. Minutes posted in time raise none. Returns how many
     * tasks were raised and how many found met.
     */
    // Rule: PM-GA-019
    private fun sweepMinutes(entranceId: UUID, today: LocalDate, at: Instant): Pair<Int, Int> {
        val known = tasks.findByEntranceIdAndRuleId(entranceId, GA_MINUTES).associateBy { it.subject }
        val metIds = met.findAllById(known.values.map { it.id }).map { it.taskId }.toSet()
        var raised = 0
        var found = 0
        minutesDue.of(entranceId).filter { today > it.dueOn && (it.postedOn == null || it.postedOn > it.dueOn) }.forEach { owed ->
            val task = known[owed.assemblyId.toString()] ?: minutesTask(entranceId, owed, today, at).also { aggregates.insert(it); raised++ }
            if (task.id in metIds || owed.postedOn == null) return@forEach
            aggregates.insert(StatutoryTaskMet(task.id, owed.postedOn, "the protocol of assembly ${owed.assemblyId} was posted on ${owed.postedOn}, after its last day ${owed.dueOn}; as swept on $today", at))
            found++
        }
        return raised to found
    }

    /**
     * The election of a successor, on [today] (Rule: PM-GOV-004): "an election task is raised 60 days before expiry". A
     * manager's or a board member's mandate whose standing ([MandateStanding]) is ELECTION_DUE — within the reminder
     * period of the day the office is left — or EXPIRED_ACTING — past its term, the incumbent continuing — with no
     * successor on record gets one task, due that day ([Standing.electBy]). An open task is recorded met on the sweep
     * that finds a successor on record ([MandateStanding.successorOf], the one reading of "a successor is elected"); a
     * recorded end with nobody to follow meets nothing, since the office still needs its election. Returns how many
     * tasks were raised and how many found met.
     */
    // Rule: PM-GOV-004
    private fun sweepElections(entranceId: UUID, today: LocalDate, at: Instant): Pair<Int, Int> {
        val known = tasks.findByEntranceIdAndRuleId(entranceId, GOV_ELECTION)
        val metIds = met.findAllById(known.map { it.id }).map { it.taskId }.toSet()
        var found = 0
        known.filter { it.id !in metIds }.forEach { task ->
            val successor = standing.successorOf(entranceId, UUID.fromString(task.subject)) ?: return@forEach
            aggregates.insert(StatutoryTaskMet(task.id, today, "mandate ${successor.mandateId} from ${successor.validFrom} succeeds mandate ${task.subject}, on record as swept on $today", at))
            found++
        }
        val subjects = known.map { it.subject }.toSet()
        var raised = 0
        standing.of(entranceId, today)
            .filter { it.role in EXECUTIVE && it.standing.kind in ELECTION_OWED && it.mandateId.toString() !in subjects }
            .filter { standing.successorOf(entranceId, it.mandateId) == null }
            .forEach { m ->
                aggregates.insert(electionTask(entranceId, m, today, at))
                raised++
            }
        return raised to found
    }

    /**
     * The controller's cashbox audit on [today] (Rule: PM-GOV-007): "annual audit task auto-created". In a calendar year
     * in which a control board or controller is in office on a sweep day ([MandateStanding], CTL), the entrance gets one
     * task, due the year's last day, unless the reports audited in that year already reach the count the law holds in
     * force on that day ([auditsOwed]). The controller's report meets it ([CashboxAudits.file]); the sweep never does. A
     * year with no controller in office raises none, and none where the law holds no count. Returns how many it raised.
     */
    // Rule: PM-GOV-007
    private fun sweepCashboxAudit(entranceId: UUID, today: LocalDate, at: Instant): Int {
        val year = today.year
        if (tasks.findByEntranceIdAndRuleId(entranceId, GOV_CASHBOX).any { it.subject == year.toString() }) return 0
        val controllers = standing.of(entranceId, today).filter { it.role == Role.CTL }
        if (controllers.isEmpty()) return 0
        val owed = auditsOwed(year) ?: return 0
        val audited = cashbox.findByEntranceIdOrderByAuditedOnAsc(entranceId).count { it.auditedOn.year == year }
        if (audited >= owed.value.toInt()) return 0
        aggregates.insert(auditTask(entranceId, year, owed, controllers, audited, today, at))
        return 1
    }

    /**
     * The declarations for the book on [today] (Rule: PM-BOOK-003): "day 16 without declaration raises an overdue task
     * assigned to the manager". Each one registry's published read ([DeclarationsOwed]) finds owed — past its last day,
     * nothing of the declarant's counted as filed — gets one task per unit, declarant and day of acquisition, due that
     * last day, so it reads OVERDUE at once; it sits on the entrance's calendar, which is the manager's — no assignee is
     * copied onto it (ADR-002). An open task is recorded met on the day a declaration of theirs first counted as filed.
     * A title ending meets nothing: the rule releases nobody. A change of the declared data is [sweepDeclaredChanges]'s.
     * Returns how many were raised and met.
     */
    // Rule: PM-BOOK-003
    private fun sweepDeclarations(entranceId: UUID, today: LocalDate, at: Instant): Pair<Int, Int> {
        val known = tasks.findByEntranceIdAndRuleId(entranceId, BOOK_DECLARATION)
        val metIds = met.findAllById(known.map { it.id }).map { it.taskId }.toSet()
        var found = 0
        known.filter { it.id !in metIds && !it.subject.startsWith(CHANGE_SUBJECT) }.forEach { task ->
            val (unit, party, acquired) = task.subject.split('/')
            val filedOn = declarations.filedSince(entranceId, UUID.fromString(unit), UUID.fromString(party), LocalDate.parse(acquired), today) ?: return@forEach
            aggregates.insert(StatutoryTaskMet(task.id, filedOn, "a declaration of party $party for unit $unit counted as filed on $filedOn; as swept on $today", at))
            found++
        }
        val subjects = known.map { it.subject }.toMutableSet()
        var raised = 0
        declarations.owed(entranceId, today).filter { subjects.add(declarationSubject(it)) }.forEach { owed ->
            aggregates.insert(declarationTask(entranceId, owed, today, at))
            raised++
        }
        return raised to found
    }

    /**
     * A change of the declared data left undeclared on [today] (Rule: PM-BOOK-003): registry's published read
     * ([DeclaredDataChanges]) names each unit's first undeclared change; once the term counted from that day has run, it
     * gets one task per unit and change day. An open task is met once the unit's first undeclared change is later than
     * its day or there is none — no longer undeclared per the registry — dated the first day, from the day it was raised,
     * the read shows that. The read cannot tell an entry the manager made from a declaration from a change (its own caveat).
     * Returns how many were raised and met.
     */
    // Rule: PM-BOOK-003
    private fun sweepDeclaredChanges(entranceId: UUID, today: LocalDate, at: Instant): Pair<Int, Int> {
        val known = tasks.findByEntranceIdAndRuleId(entranceId, BOOK_DECLARATION).filter { it.subject.startsWith(CHANGE_SUBJECT) }
        val metIds = met.findAllById(known.map { it.id }).map { it.taskId }.toSet()
        val undeclared = mutableMapOf<LocalDate, Map<UUID, DeclaredDataChange>>()
        fun undeclaredOn(day: LocalDate) =
            undeclared.getOrPut(day) { declaredChanges.changedSinceDeclared(entranceId, day).associateBy { it.unitId } }
        var found = 0
        known.filter { it.id !in metIds }.forEach { task ->
            val (_, unit, changed) = task.subject.split('/')
            fun covered(day: LocalDate) = undeclaredOn(day)[UUID.fromString(unit)]?.let { it.changedOn > LocalDate.parse(changed) } != false
            if (!covered(today)) return@forEach
            val on = generateSequence(LocalDate.parse(toSofiaDate(task.raisedAt))) { it.plusDays(1) }
                .takeWhile { it < today }.firstOrNull(::covered) ?: today
            aggregates.insert(StatutoryTaskMet(task.id, on, "the change of $changed for unit $unit was no longer undeclared per the registry by $on; as swept on $today", at))
            found++
        }
        val subjects = known.map { it.subject }.toSet()
        val owed = undeclaredOn(today).values
            .filter { changeSubject(it) !in subjects }
            .mapNotNull { changeTask(entranceId, it, today, at) }
            .filter { today > it.dueOn }
        owed.forEach { aggregates.insert(it) }
        return owed.size to found
    }

    /**
     * The founding's filing on [today] (Rule: PM-GOV-012): an association whose founding meeting has been held owes the
     * municipal register its filing, once. One already registered with BULSTAT with no task on record raises none: both
     * steps are behind it. The sweep never finds the task met — only the evidence does ([FoundingFilings]). Returns how
     * many it raised.
     */
    // Rule: PM-GOV-012
    private fun sweepFounding(entranceId: UUID, today: LocalDate, at: Instant): Int {
        val association = associations.foundedBy(entranceId, today) ?: return 0
        if (association.bulstatRegisteredOn != null) return 0
        val subject = foundingSubject(FoundingStep.REGISTER_FILED, association.agreementId)
        if (tasks.findByEntranceIdAndRuleId(entranceId, GOV_FOUNDING).any { it.subject == subject }) return 0
        aggregates.insert(registerFilingTask(entranceId, association, today, at) ?: return 0)
        return 1
    }

    /** The entrance's tasks as they stand on [on], by due day, an open renewal with its reminder stage — for compliance reporting. */
    // Rule: PM-SYS-011
    @Transactional(readOnly = true)
    fun of(entranceId: UUID, on: LocalDate): List<TaskOnDay> {
        val all = tasks.findByEntranceIdOrderByDueOnAscSubjectAsc(entranceId)
        val metById = met.findAllById(all.map { it.id }).associateBy { it.taskId }
        val reminders by lazy { renewalReminders(on)?.second.orEmpty() }
        return all.map { task ->
            val day = stateOn(task, metById[task.id], on)
            if (task.ruleId != PMC_RENEWAL || day.state == TaskState.MET) day else day.copy(reminderDays = reminderStage(renewalAnchor(task.dueOn, on), on, reminders))
        }
    }

    companion object {
        const val GA_YEARLY = "PM-GA-001"
        const val GOV_HANDOVER = "PM-GOV-018"
        const val REG_MONTHLY_REPORT = "PM-REG-009"
        const val ORG_CONTRACT_ENTRY = "PM-ORG-007"
        const val REG_FILING = "PM-REG-001"
        const val REG_CHANGE = "PM-REG-002"
        const val PMC_RENEWAL = "PM-PMC-002"
        const val PMC_INSURANCE = "PM-PMC-003"
        const val GA_MINUTES = "PM-GA-019"
        const val GOV_ELECTION = "PM-GOV-004"
        const val GOV_CASHBOX = "PM-GOV-007"
        const val BOOK_DECLARATION = "PM-BOOK-003"
        const val GOV_FOUNDING = "PM-GOV-012"
        private val EXECUTIVE = setOf(Role.BM, Role.MB)
        private val ELECTION_OWED = setOf(StandingKind.ELECTION_DUE, StandingKind.EXPIRED_ACTING)

        /** The task's subject: the step it waits for and the association's agreement (Rule: PM-GOV-012). */
        fun foundingSubject(step: FoundingStep, agreementId: UUID): String =
            (if (step == FoundingStep.REGISTER_FILED) "register/" else "bulstat/") + agreementId

        /** The first of the founding's two tasks (Rule: PM-GOV-012), due the law's term after the founding meeting; none before the law holds one. */
        // Rule: PM-GOV-012
        // TODO(legal): PM-GOV-012 — FOUNDING_FILING_TERM_DAYS is unconfirmed.
        fun registerFilingTask(entranceId: UUID, a: FoundedAssociation, today: LocalDate, at: Instant): StatutoryTask? =
            foundingTask(
                entranceId, foundingSubject(FoundingStep.REGISTER_FILED, a.agreementId), FOUNDING_FILING_TERM_DAYS, a.agreedOn,
                "the chair files the association ${a.agreementId} for entry in the municipal register, after its founding meeting of ${a.agreedOn}; as of $today", at,
            )

        /** The second task, raised when the certificate is received (Rule: PM-GOV-012): the BULSTAT application, due the law's term after it. */
        // Rule: PM-GOV-012
        // TODO(legal): PM-GOV-012 — FOUNDING_BULSTAT_TERM_DAYS is unconfirmed.
        fun bulstatTask(entranceId: UUID, agreementId: UUID, certificateOn: LocalDate, today: LocalDate, at: Instant): StatutoryTask? =
            foundingTask(
                entranceId, foundingSubject(FoundingStep.BULSTAT_APPLIED, agreementId), FOUNDING_BULSTAT_TERM_DAYS, certificateOn,
                "the chair applies for the BULSTAT registration of the association $agreementId, its register certificate received on $certificateOn; as of $today", at,
            )

        private fun foundingTask(entranceId: UUID, subject: String, code: String, from: LocalDate, what: String, at: Instant): StatutoryTask? {
            val term = constantInForce(code, from.toString()) ?: return null
            val due = LocalDate.parse(statutoryDeadline(from.toString(), term.value.toInt(), from.toString()))   // PM-SYS-005
            val basis = "$what; within ${term.code} ${term.value} (${term.source}${if (term.verified) "" else ", unconfirmed"}), due $due"
            return StatutoryTask(UUID.randomUUID(), entranceId, GOV_FOUNDING, subject, due, basis, sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION, at)
        }

        /**
         * The minutes' task, once per assembly (Rule: PM-GA-019): due the last day to draw them up, counted from the day
         * the assembly met under the period in force that day — the law's number, read from `law`, never restated.
         */
        // Rule: PM-GA-019
        fun minutesTask(entranceId: UUID, owed: MinutesOwed, today: LocalDate, at: Instant): StatutoryTask {
            val basis = "minutes of assembly ${owed.assemblyId}, which met on ${owed.metOn}, drawn up within ${owed.termCode} ${owed.termDays} " +
                "(${owed.termSource}) of that day; protocol ${owed.postedOn?.let { "posted on $it" } ?: "not posted"} as swept on $today; due ${owed.dueOn}"
            return StatutoryTask(UUID.randomUUID(), entranceId, GA_MINUTES, owed.assemblyId.toString(), owed.dueOn, basis, sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION, at)
        }

        /**
         * The election task, once per manager's or board member's mandate (Rule: PM-GOV-004): due the day the office is
         * left — no later than which PM-GOV-005 wants the election — with the reminder period in force that day.
         */
        // Rule: PM-GOV-004
        // TODO(legal): PM-GOV-004 — MANDATE_ELECTION_REMINDER_DAYS is the catalogue's reminder, not a statutory period; unconfirmed.
        fun electionTask(entranceId: UUID, m: StandingMandate, today: LocalDate, at: Instant): StatutoryTask {
            val due = requireNotNull(m.standing.electBy) { "an election owed names the day the office is left" }
            val reminder = constantInForce("MANDATE_ELECTION_REMINDER_DAYS", due.toString())
                ?.let { "${it.code} ${it.value} (${it.source}${if (it.verified) "" else ", unconfirmed"})" } ?: "no reminder period in force"
            val basis = "election of the successor to the ${m.role} (mandate ${m.mandateId}, party ${m.partyId ?: "none named"}; ${m.validFrom}..${m.validTo}), " +
                "${m.standing.kind} on $today, called due $reminder before the office is left on $due; the incumbent continues until a successor " +
                "is elected; no successor on record as swept on $today; due $due"
            return StatutoryTask(UUID.randomUUID(), entranceId, GOV_ELECTION, m.mandateId.toString(), due, basis, sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION, at)
        }

        /**
         * The year's cashbox audit task, once per entrance and calendar year (Rule: PM-GOV-007): due the year's last day,
         * with the count owed as the law holds it then and the controllers in office on the day it was raised.
         */
        // Rule: PM-GOV-007
        fun auditTask(entranceId: UUID, year: Int, owed: Constant, controllers: List<StandingMandate>, audited: Int, today: LocalDate, at: Instant): StatutoryTask {
            val due = LocalDate.of(year, 12, 31)
            val who = controllers.joinToString(", ") { "mandate ${it.mandateId} (party ${it.partyId ?: "none named"}; ${it.validFrom}..${it.validTo})" }
            val basis = "cashbox audit by the control board or controller, reported to the general assembly: ${owed.code} ${owed.value} " +
                "in calendar year $year (${owed.source}); in office on $today: $who; $audited report(s) audited in $year as swept on $today; due $due"
            return StatutoryTask(UUID.randomUUID(), entranceId, GOV_CASHBOX, year.toString(), due, basis, sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION, at)
        }

        /** A declaration task's subject: the unit, the declarant and the day title or use was acquired. */
        fun declarationSubject(owed: OwedDeclaration) = "${owed.unitId}/${owed.partyId}/${owed.acquiredOn}"

        /**
         * The declaration's task (Rule: PM-BOOK-003): due the last day to file, as the registry counted it, with the
         * period in force on the day of acquisition read from `law`. Ids only, no name (PM-BOOK-011).
         */
        // Rule: PM-BOOK-003
        fun declarationTask(entranceId: UUID, owed: OwedDeclaration, today: LocalDate, at: Instant): StatutoryTask {
            val term = constantInForce("BOOK_DECLARATION_DAYS", owed.acquiredOn.toString())
                ?.let { "${it.code} ${it.value} (${it.source}${if (it.verified) "" else ", unconfirmed"})" } ?: "no period in force"
            val basis = "declaration for the book owed to the manager by party ${owed.partyId} for unit ${owed.unitId}, acquired on ${owed.acquiredOn}, " +
                "within $term; ${if (owed.pending) "filed, not yet approved" else "none filed"} as swept on $today; due ${owed.dueOn}"
            return StatutoryTask(UUID.randomUUID(), entranceId, BOOK_DECLARATION, declarationSubject(owed), owed.dueOn, basis, sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION, at)
        }

        /** A change task's subject: the unit and the day its declared data changed. */
        fun changeSubject(change: DeclaredDataChange) = "$CHANGE_SUBJECT${change.unitId}/${change.changedOn}"

        /**
         * The task for a changed declared datum (Rule: PM-BOOK-003): due the term in force on the change day, counted from
         * it; none where the law holds no term then. The unit and the kind of change, never a person (PM-BOOK-011).
         */
        // Rule: PM-BOOK-003
        fun changeTask(entranceId: UUID, change: DeclaredDataChange, today: LocalDate, at: Instant): StatutoryTask? {
            val from = change.changedOn.toString()
            val term = constantInForce("BOOK_DECLARATION_DAYS", from) ?: return null
            val due = LocalDate.parse(statutoryDeadline(from, term.value.toInt(), from))   // PM-SYS-005
            val basis = "declaration for the book owed to the manager on a change of the declared data of unit ${change.unitId}: " +
                "${change.kind} on $from, within ${term.code} ${term.value} (${term.source}${if (term.verified) "" else ", unconfirmed"}); " +
                "none covering it as swept on $today; due $due"
            return StatutoryTask(UUID.randomUUID(), entranceId, BOOK_DECLARATION, changeSubject(change), due, basis, sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION, at)
        }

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
            if (inForceBefore > 0) {
                return changeTask(entranceId, electedOn, "a manager or board elected on $on, with $inForceBefore manager or board mandate(s) in force the day before", today, at)
            }
            val term = constantInForce(MUNICIPAL_FILING_TERM_MONTHS, on) ?: return null
            val due = LocalDate.parse(statutoryMonthDeadline(on, term.value.toInt(), on))
            val basis = "the condominium's data filed after the election of its manager or board on $on" + filedWithin(term, on, today, due)
            return StatutoryTask(UUID.randomUUID(), entranceId, REG_FILING, on, due, basis, sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION, at)
        }

        /**
         * The change notice's task, once per day the filed data changed (Rule: PM-REG-002) — [what] says what changed:
         * an election, a member's contact, the executive's form. Due within the change term in force on [changedOn]
         * (PM-SYS-002), counted through the one deadline utility (PM-SYS-005); none on a day the law holds no term for.
         */
        // Rule: PM-REG-002
        // TODO(legal): PM-REG-002 — MUNICIPAL_CHANGE_TERM_DAYS is unconfirmed (the catalogue's "commonly 14 days").
        fun changeTask(entranceId: UUID, changedOn: LocalDate, what: String, today: LocalDate, at: Instant): StatutoryTask? {
            val on = changedOn.toString()
            val term = constantInForce(MUNICIPAL_CHANGE_TERM_DAYS, on) ?: return null
            val due = LocalDate.parse(statutoryDeadline(on, term.value.toInt(), on))
            val basis = "change of the filed data: $what, notified" + filedWithin(term, on, today, due)
            return StatutoryTask(UUID.randomUUID(), entranceId, REG_CHANGE, on, due, basis, sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION, at)
        }

        /** The filing's term in the basis: the one applied, the ordinance's still waiting for its start, and the due day. */
        private fun filedWithin(term: Constant, on: String, today: LocalDate, due: LocalDate): String {
            val coming = awaitingStart(term.code)?.let { w -> "; from ${w.startsWhen}: ${w.value} under ${w.source}, unconfirmed" }.orEmpty()
            return " to the municipal register within ${term.code} ${term.value} (${term.source}${if (term.verified) "" else ", unconfirmed"}) of $on$coming; " +
                "no acknowledgement as swept on $today; due $due"
        }

        /** A renewal's subject: the firm's mandate and the valid-until day of the entry it renews. */
        fun renewalSubject(mandateId: UUID, validUntil: LocalDate) = "$mandateId/$validUntil"

        /**
         * The renewal's task, once per firm's mandate and valid-until day (Rule: PM-PMC-002): due the day the certificate
         * expires — read off the register entry, never recomputed — with the reminder periods in force on the sweep day.
         */
        // Rule: PM-PMC-002
        // TODO(legal): PM-PMC-002 — REGISTRATION_RENEWAL_REMINDER_DAYS is the catalogue's 180/90/30, unconfirmed.
        fun renewalTask(entranceId: UUID, firm: FirmRegistration, reminders: Constant, today: LocalDate, at: Instant): StatutoryTask {
            val entry = requireNotNull(firm.entry) { "a renewal needs the register entry it renews" }
            val basis = "registration of the managing firm (EIK ${entry.traderEik}, register no. ${entry.registerNo}, entry ${entry.entryId}; " +
                "mandate ${firm.mandateId}) valid until ${entry.validUntil}; renewal reminded ${reminders.code} ${reminders.value} days before " +
                "(${reminders.source}${if (reminders.verified) "" else ", unconfirmed"})" +
                renewalApplyBy(entry.validUntil, today)?.let { (by, why) -> " of the last day to apply, $by: $why" }.orEmpty() +
                "; no later entry as swept on $today; due ${entry.validUntil}"
            return StatutoryTask(UUID.randomUUID(), entranceId, PMC_RENEWAL, renewalSubject(firm.mandateId, entry.validUntil), entry.validUntil, basis, sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION, at)
        }

        /** One open insurance task per firm's mandate and breach: the subject without the day it was found. */
        fun insuranceKey(mandateId: UUID, breach: InsuranceBreach) = "$mandateId/$breach"

        /**
         * The insurance task, once per firm's mandate and breach while open (Rule: PM-PMC-003): subject the mandate, the
         * breach and the day it was found; due that day — the rule's terms are spent in the finding, none is added — with
         * the terms in force on the day, read from the law module, and the policies that stood.
         */
        // Rule: PM-PMC-003
        // TODO(legal): PM-PMC-003 — PMC_INSURANCE_CONCLUDE_DAYS and PMC_INSURANCE_SUBMIT_DAYS are the catalogue's 15 and 7, unconfirmed.
        fun insuranceTask(entranceId: UUID, firm: FirmRegistration, standing: InsuranceStanding, breach: InsuranceBreach, today: LocalDate, at: Instant): StatutoryTask {
            val terms = listOf(PMC_INSURANCE_CONCLUDE_DAYS, PMC_INSURANCE_SUBMIT_DAYS).mapNotNull { constantInForce(it, today.toString()) }
                .joinToString(", ") { "${it.code} ${it.value} (${it.source}${if (it.verified) "" else ", unconfirmed"})" }
            val policies = standing.policies.joinToString("; ") { "${it.insurer} ${it.policyNo} cover ${it.coverFrom}..${it.coverTo}, concluded ${it.concludedOn}, submitted ${it.submittedOn ?: "never"}" }
            val basis = "professional liability insurance of the managing firm (mandate ${firm.mandateId}; certificate received " +
                "${firm.entry?.receivedOn ?: "not recorded"}) ${standing.status} on ${standing.on}: $breach; terms $terms; " +
                "policies: ${policies.ifEmpty { "none" }}; as swept on $today; due $today"
            return StatutoryTask(UUID.randomUUID(), entranceId, PMC_INSURANCE, "${insuranceKey(firm.mandateId, breach)}/$today", today, basis, sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION, at)
        }

        internal fun sha256(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

/**
 * The worker's night (ADR-003): the same application started with `DOMUVAI_WORKER_SWEEP=on` sweeps at 00:15 Sofia time,
 * so on 1 January the past year's open task already reads OVERDUE. The api leaves it off.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = ["domuvai.worker.sweep"], havingValue = "on")
class NightlySweep(private val sweep: ComplianceSweep, private val outbox: OutboxRetention) {
    // Rule: PM-SYS-011
    @Scheduled(cron = "0 15 0 * * *", zone = "Europe/Sofia")
    fun nightly() {
        EntranceScope.within(EntranceScope.System("nightly compliance sweep")) { sweep.run() }   // every entrance's books (ADR-002 §2)
    }

    /** Delivered events past their retention leave the outbox — nothing, while no period is configured ([OutboxRetention]). */
    // Rule: PM-SEC-005
    @Scheduled(cron = "0 45 0 * * *", zone = "Europe/Sofia")
    fun purgeOutbox() {
        EntranceScope.within(EntranceScope.System("outbox retention")) { outbox.purge() }   // one table for every entrance
    }
}
