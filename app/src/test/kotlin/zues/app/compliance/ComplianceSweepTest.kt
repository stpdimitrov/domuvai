package zues.app.compliance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.transaction.support.TransactionCallback
import org.springframework.transaction.support.TransactionTemplate
import zues.app.assembly.HeldInYear
import zues.app.assembly.MinutesDue
import zues.app.assembly.MinutesOwed
import zues.app.assembly.YearlyAssembly
import zues.app.identity_org.TermStart
import zues.app.identity_org.AssociationReading
import zues.app.identity_org.EndedKeeping
import zues.app.identity_org.FoundedAssociation
import zues.app.identity_org.EndedMandates
import zues.app.identity_org.EntranceGovernance
import zues.app.identity_org.FirmInForce
import zues.app.identity_org.FirmMandate
import zues.app.identity_org.ExecutiveForm
import zues.app.identity_org.FirmRegistration
import zues.app.identity_org.Governance
import zues.app.identity_org.InsurancePolicy
import zues.app.identity_org.MandateStanding
import zues.app.identity_org.PmRegistrationEntries
import zues.app.identity_org.PmRegistrationEntry
import zues.app.identity_org.Standing
import zues.app.identity_org.StandingKind
import zues.app.identity_org.StandingMandate
import zues.app.identity_org.FollowingMandate
import zues.app.money.FundHandovers
import zues.app.money.HandedOver
import zues.app.money.JournalEntry
import zues.app.money.JournalView
import zues.app.money.LedgerReads
import zues.app.money.MonthlyReports
import zues.app.policy.Role
import zues.app.registry.ClosedComplexContracts
import zues.app.registry.ContractStanding
import zues.app.registry.DeclarationsOwed
import zues.app.registry.DeclaredDataChange
import zues.app.registry.DeclaredDataChangeKind
import zues.app.registry.DeclaredDataChanges
import zues.app.registry.OwedDeclaration
import zues.app.registry.ContactEntered
import zues.app.registry.Entrance
import zues.app.registry.FilingParticulars
import zues.app.registry.OwnershipChanges
import zues.app.registry.RegistryService
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.UUID

/** The sweep over an in-memory store, assembly's answer stubbed — no Spring, no database (PM-SYS-011, PM-GA-001). */
class ComplianceSweepTest {

    private val entrance = UUID.randomUUID()
    private val stored = mutableListOf<StatutoryTask>()
    private val metRows = mutableListOf<StatutoryTaskMet>()
    private val runs = mutableListOf<SweepRun>()
    private val heldBy = mutableMapOf<Int, Int>()            // year → assemblies held
    private val failing = mutableSetOf<UUID>()

    private val registry = mock<RegistryService>()
    private val yearly = mock<YearlyAssembly>()
    private val ended = mock<EndedMandates>()
    private val handovers = mock<FundHandovers>()
    private val keepings = mutableListOf<EndedKeeping>()
    private val acts = mutableMapOf<UUID, HandedOver>()          // outgoing party → the act naming them
    private val ledger = mock<LedgerReads>()
    private val reports = mock<MonthlyReports>()
    private val journalsOn = mutableListOf<LocalDate>()           // the entrance's journals, by value date
    private val posted = mutableSetOf<YearMonth>()               // months whose report is posted
    private val contracts = mock<ClosedComplexContracts>()
    private val ownership = mock<OwnershipChanges>()
    private var form = "ASSOCIATION"
    private val enteredOn = mutableListOf<LocalDate>()            // the closed complex's contract entered on that day
    private var notarisedOn: LocalDate? = null                    // the closed complex's contract notarised on that day
    private val changes = mutableListOf<LocalDate>()             // days ownership changed hands
    private val standing = mock<MandateStanding>()
    private val offices = mutableListOf<Triple<Role, LocalDate, LocalDate?>>()   // a mandate: its role, first day, first day out of force
    private val registrations = mock<PmRegistrationEntries>()
    private val firms = mutableListOf<FirmRegistration>()              // the firm's mandates, each with its latest register entry
    private val minutesDue = mock<MinutesDue>()
    private val owedMinutes = mutableListOf<MinutesOwed>()             // the assemblies that met, with their minutes' last day
    private val owing = mutableListOf<Pair<StandingMandate, LocalDate>>()   // a mandate whose election is owed, from that day
    private val successors = mutableMapOf<UUID, FollowingMandate>()           // mandate → the successor on record
    private val cashbox = mock<CashboxReportRepository>()
    private val audited = mutableListOf<LocalDate>()                          // the cashbox audits reported, by audit day
    private val particulars = mock<FilingParticulars>()
    private val entered = mutableListOf<ContactEntered>()                     // the contact entries, whose and when
    private val governance = mock<Governance>()
    private var firmManagerFrom: LocalDate? = null                            // a firm alone the manager from that day
    private val holders = mutableMapOf<Int, UUID?>()     // the [i]th office's party where not [partyOf]; null: unnamed
    private val firmsInForce = mock<FirmInForce>()
    private val engaged = mutableListOf<Triple<UUID, LocalDate, LocalDate?>>()  // the firm's own mandates: firm, from, ends on
    private val acknowledgements = mock<FilingAcknowledgementRepository>()
    private val acks = mutableListOf<FilingAcknowledgement>()
    private val tasks = mock<StatutoryTaskRepository>()
    private val met = mock<StatutoryTaskMetRepository>()
    private val aggregates = mock<JdbcAggregateTemplate>()
    private val transactions = mock<TransactionTemplate>()
    private val declarations = mock<DeclarationsOwed>()
    private val owedDeclarations = mutableListOf<OwedDeclaration>()     // as the registry's read lists them on a day
    private var declaredOn: LocalDate? = null                           // a declaration counted as filed from that day
    private val associations = mock<AssociationReading>()
    private val declaredChanges = mock<DeclaredDataChanges>()
    private val changedData = mutableListOf<DeclaredDataChange>()        // each unit's undeclared change
    private var redeclaredOn: LocalDate? = null                          // a newer declaration counted from that day
    private var founded: FoundedAssociation? = null

    init {
        whenever(declaredChanges.changedSinceDeclared(any(), any())).thenAnswer { a ->
            val on = a.arguments[1] as LocalDate
            changedData.filter { c -> c.changedOn <= on && redeclaredOn?.let { d -> d > on || d < c.changedOn } != false }
        }
        whenever(tasks.findByEntranceIdAndRuleId(any(), any())).thenAnswer { a -> stored.filter { it.entranceId == a.arguments[0] && it.ruleId == a.arguments[1] } }
        whenever(tasks.findByEntranceIdOrderByDueOnAscSubjectAsc(any())).thenAnswer { a -> stored.filter { it.entranceId == a.arguments[0] }.sortedBy { it.dueOn } }
        whenever(met.findAllById(any())).thenAnswer { a -> val ids = (a.arguments[0] as Iterable<*>).toSet(); metRows.filter { it.taskId in ids } }
        whenever(yearly.heldIn(any(), any())).thenAnswer { a ->
            val id = a.arguments[0] as UUID
            if (id in failing) throw IllegalStateException("assembly unreachable")
            val year = a.arguments[1] as Int
            val held = heldBy[year] ?: 0
            HeldInYear(id, year, held, 1, "чл. 12 ЗУЕС", null, if (held > 0) LocalDate.of(year, 6, 1) else null)
        }
        whenever(ended.endedBy(any(), any())).thenAnswer { a -> keepings.filter { !it.endedOn.isAfter(a.arguments[1] as LocalDate) } }
        whenever(handovers.firstBy(any(), any(), any())).thenAnswer { a -> acts[a.arguments[1] as UUID] }
        whenever(ledger.journal(any(), any(), any(), anyOrNull())).thenAnswer { a ->
            val from = a.arguments[1] as LocalDate
            val to = a.arguments[2] as LocalDate
            JournalView(a.arguments[0] as UUID, from, to, null, journalsOn.filter { it in from..to }.sorted().map { JournalEntry(UUID.randomUUID(), it, null, emptyList(), a.arguments[0] as UUID, null, null) })
        }
        whenever(reports.postedMonths(any())).thenAnswer { posted.toSet() }
        whenever(contracts.standing(any(), any())).thenAnswer { a ->
            val on = a.arguments[1] as LocalDate
            when {
                form != "CLOSED_COMPLEX" -> ContractStanding.NOT_CLOSED_COMPLEX
                notarisedOn == null || notarisedOn!! > on -> ContractStanding.NO_CONTRACT
                enteredOn.any { it <= on } -> ContractStanding.REGISTERED
                else -> ContractStanding.UNREGISTERED
            }
        }
        whenever(standing.of(any(), any())).thenAnswer { a ->
            val on = a.arguments[1] as LocalDate
            offices.withIndex().filter { (_, o) -> o.second <= on && (o.third == null || on < o.third!!) }
                .map { (i, o) -> StandingMandate(UUID(1, i.toLong()), if (i in holders) holders[i] else partyOf(i), o.first, o.second, o.second.plusYears(3), Standing(StandingKind.IN_TERM)) } +
                owing.filter { (m, owedFrom) -> owedFrom <= on && m.mandateId !in successors }.map { it.first }
        }
        whenever(governance.of(any(), any())).thenAnswer { a ->
            val on = a.arguments[1] as LocalDate
            val roles = offices.filter { (_, from, out) -> from <= on && (out == null || on < out) }.map { it.first }
            val form = when {
                Role.MB in roles -> ExecutiveForm.BOARD
                Role.BM in roles || firmManagerFrom?.let { it <= on } == true -> ExecutiveForm.MANAGER
                else -> null
            }
            EntranceGovernance(a.arguments[0] as UUID, on, form)
        }
        whenever(firmsInForce.of(any(), any())).thenAnswer { a ->
            val on = a.arguments[1] as LocalDate
            engaged.lastOrNull { (_, from, out) -> from <= on && (out == null || on < out) }?.let { FirmMandate(UUID.randomUUID(), it.first) }
        }
        whenever(particulars.contactsEntered(any())).thenAnswer { entered.toList() }
        whenever(acknowledgements.findByTaskIdIn(any())).thenAnswer { a -> val ids = (a.arguments[0] as Collection<*>).toSet(); acks.filter { it.taskId in ids } }
        whenever(standing.successorOf(any(), any())).thenAnswer { a -> successors[a.arguments[1] as UUID] }
        whenever(minutesDue.of(any())).thenAnswer { owedMinutes.toList() }
        whenever(cashbox.findByEntranceIdOrderByAuditedOnAsc(any())).thenAnswer { a ->
            audited.sorted().map { CashboxReport(UUID.randomUUID(), a.arguments[0] as UUID, it, it.minusMonths(6), it, "in order", UUID.randomUUID(), UUID.randomUUID(), Instant.EPOCH, "b", "h", "v", "e") }
        }
        whenever(associations.foundedBy(any(), any())).thenAnswer { a -> founded?.takeIf { it.agreedOn <= a.arguments[1] as LocalDate } }
        whenever(registrations.standingOf(any())).thenAnswer { firms.toList() }
        whenever(declarations.owed(any(), any())).thenAnswer { a ->
            val on = a.arguments[1] as LocalDate
            owedDeclarations.filter { on > it.dueOn && declaredOn?.let { d -> d > on } != false }
        }
        whenever(declarations.filedSince(any(), any(), any(), any(), any())).thenAnswer { a -> declaredOn?.takeIf { it <= a.arguments[4] as LocalDate } }
        whenever(tasks.findById(any())).thenAnswer { a -> stored.firstOrNull { it.id == a.arguments[0] } }
        whenever(ownership.changedOn(any(), any())).thenAnswer { a -> changes.filter { it <= a.arguments[1] as LocalDate }.sorted() }
        whenever(aggregates.insert(any<Any>())).thenAnswer { a ->
            when (val row = a.arguments[0]) {
                is StatutoryTask -> stored += row
                is StatutoryTaskMet -> metRows += row
                is SweepRun -> runs += row
            }
            a.arguments[0]
        }
        whenever(transactions.execute(anyOrNull<TransactionCallback<Any>>())).thenAnswer { a -> (a.arguments[0] as TransactionCallback<*>).doInTransaction(mock()) }
    }

    private fun entrances(vararg ids: UUID) =
        whenever(registry.listEntrances()).thenReturn(ids.map { Entrance(it, UUID.randomUUID(), "A", "ASSOCIATION") })

    /** A sweep at [instant] (UTC), as the worker runs it. */
    private fun sweepAt(instant: String) =
        ComplianceSweep(registry, yearly, ended, handovers, ledger, reports, contracts, ownership, standing, registrations, minutesDue, cashbox, particulars, governance, acknowledgements, tasks, met, aggregates, transactions, Clock.fixed(Instant.parse(instant), ZoneOffset.UTC), declarations, associations, firmsInForce, mock(), declaredChanges).run()

    private fun stateOn(day: String) =
        ComplianceSweep(registry, yearly, ended, handovers, ledger, reports, contracts, ownership, standing, registrations, minutesDue, cashbox, particulars, governance, acknowledgements, tasks, met, aggregates, transactions, Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), declarations, associations, firmsInForce, mock(), declaredChanges).of(entrance, LocalDate.parse(day))

    @Test
    fun `PM-SYS-011 the nightly sweep raises the year's assembly task without anyone creating it, once, with its basis`() {
        entrances(entrance)
        val first = sweepAt("2026-03-01T22:15:00Z")                      // 00:15 on 2 March in Sofia
        sweepAt("2026-03-02T22:15:00Z")

        assertThat(stored).hasSize(1)
        val task = stored.single()
        assertThat(task.ruleId).isEqualTo("PM-GA-001")
        assertThat(task.subject).isEqualTo("2026")
        assertThat(task.dueOn).isEqualTo(LocalDate.parse("2026-12-31"))
        assertThat(task.basis).contains("GA_ASSEMBLIES_PER_YEAR 1", "чл. 12 ЗУЕС", "swept on 2026-03-02", "due 2026-12-31")
        assertThat(task.basisHash).hasSize(64)
        assertThat(task.lawVersion).isEqualTo(zues.law.CATALOGUE_VERSION)
        assertThat(task.engineVersion).isEqualTo(zues.law.ENGINE_VERSION)
        assertThat(first.sweptOn).isEqualTo(LocalDate.parse("2026-03-02"))   // the Sofia day, not the UTC one (PM-SYS-004)
        assertThat(runs.map { it.raised }).containsExactly(1, 0)
        assertThat(stateOn("2026-03-02").single().state).isEqualTo(TaskState.UPCOMING)
    }

    @Test
    fun `PM-GA-001 no assembly held by 31 December shows the year's task overdue on 1 January`() {
        entrances(entrance)
        sweepAt("2026-06-10T08:00:00Z")
        sweepAt("2026-12-31T22:15:00Z")                                   // 00:15 on 1 January 2027 in Sofia

        assertThat(stored.map { it.subject }).containsExactlyInAnyOrder("2026", "2027")
        assertThat(stateOn("2026-12-31").first { it.task.subject == "2026" }.state).isEqualTo(TaskState.UPCOMING)
        assertThat(stateOn("2027-01-01").first { it.task.subject == "2026" }.state).isEqualTo(TaskState.OVERDUE)
        assertThat(stateOn("2027-01-01").first { it.task.subject == "2027" }.state).isEqualTo(TaskState.UPCOMING)
    }

    @Test
    fun `PM-GA-001 a year's task is met once an assembly is held in it, and a year already held raises none`() {
        entrances(entrance)
        sweepAt("2026-03-02T08:00:00Z")
        heldBy[2026] = 1
        sweepAt("2026-06-02T08:00:00Z")
        sweepAt("2026-06-03T08:00:00Z")

        assertThat(metRows).hasSize(1)
        assertThat(metRows.single().basis).contains("held 1 of 1", "2026-06-01")
        assertThat(stateOn("2027-01-01").single().state).isEqualTo(TaskState.MET)
        assertThat(stateOn("2026-05-01").single().state).isEqualTo(TaskState.UPCOMING)    // not met before the day it was found
        assertThat(runs.map { it.met }).containsExactly(0, 1, 0)

        heldBy[2027] = 1
        sweepAt("2027-02-01T08:00:00Z")
        assertThat(stored.map { it.subject }).containsExactly("2026")
    }

    @Test
    fun `PM-GA-001 an overdue year found held later reads overdue until the sweep finds it, met from then`() {
        entrances(entrance)
        sweepAt("2026-06-10T08:00:00Z")
        sweepAt("2027-01-02T08:00:00Z")
        heldBy[2026] = 1                                                  // a 2026 sitting entered after the year closed
        sweepAt("2027-01-05T08:00:00Z")

        assertThat(stateOn("2027-01-03").first { it.task.subject == "2026" }.state).isEqualTo(TaskState.OVERDUE)
        assertThat(stateOn("2027-01-05").first { it.task.subject == "2026" }.metOn).isEqualTo(LocalDate.parse("2027-01-05"))
    }

    @Test
    fun `PM-SYS-011 one entrance that fails does not hold back the rest, and the run records it`() {
        val other = UUID.randomUUID()
        failing += other
        entrances(other, entrance)
        val run = sweepAt("2026-03-02T08:00:00Z")

        assertThat(stored.map { it.entranceId }).containsExactly(entrance)
        assertThat(run.entrances).isEqualTo(2)
        assertThat(run.failed).isEqualTo(1)
        assertThat(run.raised).isEqualTo(1)
    }

    @Test
    fun `PM-SYS-011 the sweep runs only in the worker, nightly in Sofia`() {
        assertThat(NightlySweep::class.java.getAnnotation(ConditionalOnProperty::class.java).name).containsExactly("domuvai.worker.sweep")
        val scheduled = NightlySweep::class.java.getMethod("nightly").getAnnotation(Scheduled::class.java)
        assertThat(scheduled.cron).isEqualTo("0 15 0 * * *")
        assertThat(scheduled.zone).isEqualTo("Europe/Sofia")
    }

    @Test
    fun `PM-SEC-005 the outbox is purged nightly in Sofia, through the retention`() {
        val scheduled = NightlySweep::class.java.getMethod("purgeOutbox").getAnnotation(Scheduled::class.java)
        assertThat(scheduled.cron).isEqualTo("0 45 0 * * *")
        assertThat(scheduled.zone).isEqualTo("Europe/Sofia")
        val retention = mock<OutboxRetention>()
        NightlySweep(mock(), retention).purgeOutbox()
        org.mockito.kotlin.verify(retention).purge()
    }

    @Test
    fun `PM-GOV-018 a manager's mandate ended without a handover act raises a task that reads overdue until the act is recorded`() {
        entrances(entrance)
        heldBy[2026] = 1
        val ivan = UUID.randomUUID()
        val mandate = UUID.randomUUID()
        keepings += EndedKeeping(mandate, ivan, Role.BM, LocalDate.parse("2023-04-01"), LocalDate.parse("2026-05-10"))
        sweepAt("2026-05-08T22:15:00Z")                                    // 9 May in Sofia: not yet ended
        assertThat(stored.filter { it.ruleId == "PM-GOV-018" }).isEmpty()

        sweepAt("2026-05-09T22:15:00Z")                                    // 10 May: ended, nothing handed over
        sweepAt("2026-05-10T22:15:00Z")
        val task = stored.single { it.ruleId == "PM-GOV-018" }
        assertThat(task.subject).isEqualTo(mandate.toString())
        assertThat(task.dueOn).isEqualTo(LocalDate.parse("2026-05-10"))
        assertThat(task.basis).contains("outgoing BM", ivan.toString(), "ended on record on 2026-05-10")
        assertThat(task.basisHash).hasSize(64)
        assertThat(stateOn("2026-05-10").single { it.task.id == task.id }.state).isEqualTo(TaskState.UPCOMING)
        assertThat(stateOn("2026-05-11").single { it.task.id == task.id }.state).isEqualTo(TaskState.OVERDUE)

        val act = UUID.randomUUID()
        acts[ivan] = HandedOver(act, LocalDate.parse("2026-05-10"), LocalDate.parse("2026-05-14"))
        val run = sweepAt("2026-05-15T22:15:00Z")
        assertThat(run.met).isEqualTo(1)
        assertThat(metRows.single { it.taskId == task.id }.metOn).isEqualTo(LocalDate.parse("2026-05-14"))   // the day the act was recorded
        assertThat(metRows.single { it.taskId == task.id }.basis).contains(act.toString())
        assertThat(stateOn("2026-05-13").single { it.task.id == task.id }.state).isEqualTo(TaskState.OVERDUE)
        assertThat(stateOn("2026-05-14").single { it.task.id == task.id }.state).isEqualTo(TaskState.MET)
        sweepAt("2026-05-16T22:15:00Z")
        assertThat(metRows.filter { it.taskId == task.id }).hasSize(1)                                 // met once
    }

    @Test
    fun `PM-GOV-018 a mandate already handed over when its end is swept raises no task`() {
        entrances(entrance)
        heldBy[2026] = 1
        val maria = UUID.randomUUID()
        keepings += EndedKeeping(UUID.randomUUID(), maria, Role.MB, LocalDate.parse("2023-04-01"), LocalDate.parse("2026-05-10"))
        acts[maria] = HandedOver(UUID.randomUUID(), LocalDate.parse("2026-05-10"), LocalDate.parse("2026-05-10"))
        val run = sweepAt("2026-05-10T22:15:00Z")
        assertThat(stored.filter { it.ruleId == "PM-GOV-018" }).isEmpty()
        assertThat(run.raised).isZero()
    }

    private fun reportTasks() = stored.filter { it.ruleId == "PM-REG-009" }

    @Test
    fun `PM-REG-009 an ended month with no posted report raises a task, overdue from the next day until the report is posted`() {
        entrances(entrance)
        heldBy[2026] = 1
        journalsOn += LocalDate.parse("2026-03-14")
        sweepAt("2026-03-31T08:00:00Z")                                    // March not yet ended
        assertThat(reportTasks()).isEmpty()

        sweepAt("2026-03-31T22:15:00Z")                                    // 1 April in Sofia: March ended, nothing posted
        sweepAt("2026-04-01T22:15:00Z")
        val task = reportTasks().single()
        assertThat(task.subject).isEqualTo("2026-03")
        assertThat(task.dueOn).isEqualTo(LocalDate.parse("2026-03-31"))
        assertThat(task.basis).contains("report of 2026-03", "first journal on 2026-03-14", "swept on 2026-04-01", "due 2026-03-31")
        assertThat(task.basisHash).hasSize(64)
        assertThat(task.lawVersion).isEqualTo(zues.law.CATALOGUE_VERSION)
        assertThat(task.engineVersion).isEqualTo(zues.law.ENGINE_VERSION)
        assertThat(stateOn("2026-04-01").single { it.task.id == task.id }.state).isEqualTo(TaskState.OVERDUE)

        posted += YearMonth.parse("2026-03")
        val run = sweepAt("2026-04-09T08:00:00Z")
        assertThat(run.met).isEqualTo(1)
        assertThat(stateOn("2026-04-09").single { it.task.id == task.id }.state).isEqualTo(TaskState.MET)
        assertThat(stateOn("2026-04-08").single { it.task.id == task.id }.state).isEqualTo(TaskState.OVERDUE)
        sweepAt("2026-04-10T08:00:00Z")
        assertThat(metRows.filter { it.taskId == task.id }).hasSize(1)                                 // met once
        assertThat(reportTasks()).hasSize(1)                                                           // raised once
    }

    @Test
    fun `PM-REG-009 a month whose report is posted raises no task`() {
        entrances(entrance)
        heldBy[2026] = 1
        journalsOn += LocalDate.parse("2026-02-03")
        posted += YearMonth.parse("2026-02")
        posted += YearMonth.parse("2026-03")
        val run = sweepAt("2026-04-02T08:00:00Z")
        assertThat(reportTasks()).isEmpty()
        assertThat(run.raised).isZero()
    }

    @Test
    fun `PM-REG-009 no task for a month before the entrance's first journal on the platform, nor for an entrance with none`() {
        entrances(entrance)
        heldBy[2026] = 1
        sweepAt("2026-05-02T08:00:00Z")                                    // no journal yet: the platform keeps no accounts
        assertThat(reportTasks()).isEmpty()

        journalsOn += LocalDate.parse("2026-03-20")
        posted += YearMonth.parse("2026-04")
        sweepAt("2026-05-03T08:00:00Z")
        assertThat(reportTasks().map { it.subject }).containsExactly("2026-03")              // not January or February; April posted
    }

    private fun entryTasks() = stored.filter { it.ruleId == "PM-ORG-007" }

    @Test
    fun `PM-ORG-007 an ownership change in a closed complex with its contract unentered raises a flag, met once the entry is recorded`() {
        entrances(entrance)
        heldBy[2026] = 1
        form = "CLOSED_COMPLEX"
        notarisedOn = LocalDate.parse("2026-02-01")
        sweepAt("2026-03-01T08:00:00Z")                                    // no change yet: nothing to flag
        assertThat(entryTasks()).isEmpty()

        changes += LocalDate.parse("2026-03-10")
        sweepAt("2026-03-11T08:00:00Z")
        sweepAt("2026-03-12T08:00:00Z")
        val task = entryTasks().single()                                    // raised once
        assertThat(task.subject).isEqualTo("2026-03-10")
        assertThat(task.dueOn).isEqualTo(LocalDate.parse("2026-03-10"))
        assertThat(task.basis).contains("ownership changed on 2026-03-10", "no Registry Agency entry", "swept on 2026-03-11")
        assertThat(task.basisHash).hasSize(64)
        assertThat(task.engineVersion).isEqualTo(zues.law.ENGINE_VERSION)
        assertThat(stateOn("2026-03-12").single { it.task.id == task.id }.state).isEqualTo(TaskState.OVERDUE)

        changes += LocalDate.parse("2026-03-20")                           // a second change while the flag is open
        sweepAt("2026-03-21T08:00:00Z")
        assertThat(entryTasks()).hasSize(1)

        enteredOn += LocalDate.parse("2026-03-25")
        val run = sweepAt("2026-03-26T08:00:00Z")
        assertThat(run.met).isEqualTo(1)
        assertThat(stateOn("2026-03-26").single { it.task.id == task.id }.state).isEqualTo(TaskState.MET)
        sweepAt("2026-03-27T08:00:00Z")
        assertThat(metRows.filter { it.taskId == task.id }).hasSize(1)
        assertThat(entryTasks()).hasSize(1)
    }

    @Test
    fun `PM-ORG-007 a change with no contract at all is flagged too`() {
        entrances(entrance)
        heldBy[2026] = 1
        form = "CLOSED_COMPLEX"
        changes += LocalDate.parse("2026-04-02")
        sweepAt("2026-04-03T08:00:00Z")
        assertThat(entryTasks().single().basis).contains("no management contract on record")
    }

    @Test
    fun `PM-ORG-007 no flag when the contract was entered by the day of the change`() {
        entrances(entrance)
        heldBy[2026] = 1
        form = "CLOSED_COMPLEX"
        notarisedOn = LocalDate.parse("2026-02-01")
        enteredOn += LocalDate.parse("2026-02-15")
        changes += LocalDate.parse("2026-03-10")
        val run = sweepAt("2026-03-11T08:00:00Z")
        assertThat(entryTasks()).isEmpty()
        assertThat(run.raised).isZero()
    }

    @Test
    fun `PM-ORG-007 no flag on an entrance of another management form`() {
        entrances(entrance)
        heldBy[2026] = 1
        changes += LocalDate.parse("2026-03-10")
        sweepAt("2026-03-11T08:00:00Z")
        assertThat(entryTasks()).isEmpty()
    }

    private fun filings() = stored.filter { it.ruleId in setOf("PM-REG-001", "PM-REG-002") }

    @Test
    fun `PM-REG-001 the election of a manager raises a filing task due a month on, with its evidence slot open`() {
        entrances(entrance)
        heldBy[2026] = 1
        offices += Triple(Role.BM, LocalDate.parse("2026-03-15"), null)
        sweepAt("2026-03-15T22:15:00Z")
        sweepAt("2026-03-16T22:15:00Z")
        val task = filings().single()
        assertThat(task.ruleId).isEqualTo("PM-REG-001")
        assertThat(task.subject).isEqualTo("2026-03-15")
        assertThat(task.dueOn).isEqualTo(LocalDate.parse("2026-04-15"))                  // MUNICIPAL_FILING_TERM_MONTHS in force on the election
        assertThat(task.basis).contains("MUNICIPAL_FILING_TERM_MONTHS 1", "чл. 46б ЗУЕС", "unconfirmed", "due 2026-04-15")
        assertThat(task.basis).contains("ЕИСЕС starts operating", "1 under Наредба РД-02-20-1/2026 чл. 21 ал. 1")   // named, not applied: its start is open
        assertThat(task.basisHash).hasSize(64)
        assertThat(stateOn("2026-04-15").single { it.task.id == task.id }.state).isEqualTo(TaskState.UPCOMING)
        assertThat(stateOn("2026-04-16").single { it.task.id == task.id }.state).isEqualTo(TaskState.OVERDUE)
        assertThat(metRows).isEmpty()                                                     // the sweep never files it itself
    }

    @Test
    fun `PM-REG-001 a board elected together raises one filing, and a filing term ending on a weekend rolls to Monday`() {
        entrances(entrance)
        heldBy[2026] = 1
        repeat(3) { offices += Triple(Role.MB, LocalDate.parse("2026-01-31"), null) }
        offices += Triple(Role.CTL, LocalDate.parse("2026-01-31"), null)                // the controller is not filed for here
        sweepAt("2026-02-01T22:15:00Z")
        assertThat(filings().single().dueOn).isEqualTo(LocalDate.parse("2026-03-02"))   // 28 February is a Saturday
    }

    @Test
    fun `PM-REG-002 a new manager after an earlier one re-opens the filing as a change due within 14 days`() {
        entrances(entrance)
        heldBy[2026] = 1
        offices += Triple(Role.BM, LocalDate.parse("2026-01-05"), LocalDate.parse("2026-06-01"))
        sweepAt("2026-01-05T22:15:00Z")
        offices += Triple(Role.BM, LocalDate.parse("2026-06-01"), null)
        sweepAt("2026-06-01T22:15:00Z")
        sweepAt("2026-06-02T22:15:00Z")
        assertThat(filings().map { it.ruleId to it.subject }).containsExactlyInAnyOrder("PM-REG-001" to "2026-01-05", "PM-REG-002" to "2026-06-01")
        val change = filings().single { it.ruleId == "PM-REG-002" }
        assertThat(change.dueOn).isEqualTo(LocalDate.parse("2026-06-15"))               // MUNICIPAL_CHANGE_TERM_DAYS, a Monday
        assertThat(change.basis).contains("change of the filed data", "MUNICIPAL_CHANGE_TERM_DAYS 14", "1 manager or board mandate(s) in force the day before")
        assertThat(change.basis).contains("14 under Наредба РД-02-20-1/2026 чл. 21 ал. 2 и 3")
    }

    /** The party holding the [i]th office on record. */
    private fun partyOf(i: Int) = UUID(0, i + 1L)

    /** The filing task [task] acknowledged by the administration on [on] (PM-REG-008). */
    private fun acknowledge(task: StatutoryTask, on: String) {
        acks += FilingAcknowledgement(UUID.randomUUID(), task.id, entrance, "ref-${acks.size}", null, LocalDate.parse(on), UUID.randomUUID(), Instant.EPOCH)
        metRows += StatutoryTaskMet(task.id, LocalDate.parse(on), "acknowledged", Instant.EPOCH)
    }

    @Test
    fun `PM-REG-002 a member's contact changed after the filing re-opens it as a change due within 14 days, once`() {
        entrances(entrance)
        heldBy[2026] = 1
        offices += Triple(Role.BM, LocalDate.parse("2026-01-05"), null)
        sweepAt("2026-01-05T22:15:00Z")
        entered += ContactEntered(partyOf(0), Instant.parse("2026-01-10T09:00:00Z"))   // entered while the filing is open: it goes with it
        sweepAt("2026-01-10T22:15:00Z")
        assertThat(filings().map { it.ruleId }).containsExactly("PM-REG-001")
        acknowledge(filings().single(), "2026-01-20")

        entered += ContactEntered(UUID.randomUUID(), Instant.parse("2026-03-09T09:00:00Z"))   // no member of the body: not filed
        sweepAt("2026-03-09T22:15:00Z")
        assertThat(filings()).hasSize(1)
        entered += ContactEntered(partyOf(0), Instant.parse("2026-03-10T21:30:00Z"))   // 23:30 in Sofia, still 10 March
        sweepAt("2026-03-10T22:15:00Z")
        sweepAt("2026-03-11T22:15:00Z")
        val change = filings().single { it.ruleId == "PM-REG-002" }
        assertThat(change.subject).isEqualTo("2026-03-10")
        assertThat(change.dueOn).isEqualTo(LocalDate.parse("2026-03-24"))               // MUNICIPAL_CHANGE_TERM_DAYS
        assertThat(change.basis).contains("change of the filed data", "the contact of party ${partyOf(0)}", "after the filing acknowledged on 2026-01-20",
            "MUNICIPAL_CHANGE_TERM_DAYS 14", "due 2026-03-24")
        assertThat(change.basisHash).hasSize(64)
        assertThat(change.lawVersion).isNotBlank()
        assertThat(change.engineVersion).isNotBlank()
        entered += ContactEntered(partyOf(0), Instant.parse("2026-03-12T09:00:00Z"))   // the open notice carries a later change
        sweepAt("2026-03-12T22:15:00Z")
        assertThat(filings()).hasSize(2)
        acknowledge(change, "2026-03-13")
        sweepAt("2026-03-13T22:15:00Z")
        assertThat(filings()).hasSize(2)                                                 // filed with it: nothing after the 13th
    }

    @Test
    fun `PM-REG-002 a change of the form of management after the filing re-opens it from the day it changed`() {
        entrances(entrance)
        heldBy[2026] = 1
        repeat(3) { offices += Triple(Role.MB, LocalDate.parse("2026-01-05"), LocalDate.parse("2026-06-01")) }
        sweepAt("2026-01-05T22:15:00Z")
        acknowledge(filings().single(), "2026-01-20")
        firmManagerFrom = LocalDate.parse("2026-06-01")                                  // the board's place taken by a firm, no election
        sweepAt("2026-06-03T22:15:00Z")                                                  // the nights before were missed
        val change = filings().single { it.ruleId == "PM-REG-002" }
        assertThat(change.subject).isEqualTo("2026-06-01")
        assertThat(change.dueOn).isEqualTo(LocalDate.parse("2026-06-15"))
        assertThat(change.basis).contains("the executive's form BOARD became MANAGER on 2026-06-01", "after the filing acknowledged on 2026-01-20")
        sweepAt("2026-06-04T22:15:00Z")
        assertThat(filings()).hasSize(2)
    }

    @Test
    fun `PM-REG-002 a new manager after the filing re-opens it from the day the mandate began, once`() {
        entrances(entrance)
        heldBy[2026] = 1
        offices += Triple(Role.BM, LocalDate.parse("2026-01-05"), LocalDate.parse("2026-06-01"))
        sweepAt("2026-01-05T22:15:00Z")
        acknowledge(filings().single(), "2026-01-20")
        val firm = UUID.randomUUID()
        firmManagerFrom = LocalDate.parse("2026-07-01")                                  // a month with no executive between
        engaged += Triple(firm, LocalDate.parse("2026-07-01"), null)
        sweepAt("2026-07-03T22:15:00Z")                                                  // the nights before were missed
        sweepAt("2026-07-04T22:15:00Z")
        val change = filings().single { it.ruleId == "PM-REG-002" }
        assertThat(change.subject).isEqualTo("2026-07-01")
        assertThat(change.basis).contains("the executive's holder changed from ${partyOf(0)} to $firm on 2026-07-01")
    }

    @Test
    fun `PM-REG-002 the same manager elected again re-opens nothing`() {
        entrances(entrance)
        heldBy[2026] = 1
        offices += Triple(Role.BM, LocalDate.parse("2026-01-05"), LocalDate.parse("2026-06-01"))
        sweepAt("2026-01-05T22:15:00Z")
        acknowledge(filings().single(), "2026-01-20")
        offices += Triple(Role.BM, LocalDate.parse("2026-06-01"), null)
        holders[1] = partyOf(0)
        sweepAt("2026-06-03T22:15:00Z")
        assertThat(filings()).hasSize(1)
    }

    @Test
    fun `PM-REG-002 one unnamed manager after another is a change, and naming the holder later is none`() {
        entrances(entrance)
        heldBy[2026] = 1
        offices += Triple(Role.BM, LocalDate.parse("2026-01-05"), LocalDate.parse("2026-06-01"))
        holders[0] = null
        sweepAt("2026-01-05T22:15:00Z")
        acknowledge(filings().single(), "2026-01-20")
        offices += Triple(Role.BM, LocalDate.parse("2026-06-01"), null)
        holders[1] = null
        sweepAt("2026-06-03T22:15:00Z")
        val change = filings().single { it.ruleId == "PM-REG-002" }
        assertThat(change.subject).isEqualTo("2026-06-01")
        acknowledge(change, "2026-06-05")
        holders[1] = UUID.randomUUID()
        sweepAt("2026-06-06T22:15:00Z")
        assertThat(filings()).hasSize(2)
    }

    @Test
    fun `PM-REG-002 another firm beside the board after the filing re-opens it from the day its mandate began`() {
        entrances(entrance)
        heldBy[2026] = 1
        repeat(3) { offices += Triple(Role.MB, LocalDate.parse("2026-01-05"), null) }
        val (first, second) = UUID.randomUUID() to UUID.randomUUID()
        engaged += Triple(first, LocalDate.parse("2026-01-05"), LocalDate.parse("2026-06-01"))
        sweepAt("2026-01-05T22:15:00Z")
        acknowledge(filings().single(), "2026-01-20")
        engaged += Triple(second, LocalDate.parse("2026-07-01"), null)
        sweepAt("2026-07-03T22:15:00Z")
        val change = filings().single { it.ruleId == "PM-REG-002" }
        assertThat(change.subject).isEqualTo("2026-07-01")
        assertThat(change.basis).contains("the executive's holder changed from $first to $second on 2026-07-01")
    }

    @Test
    fun `PM-REG-002 a firm replacing the manager, or another firm, after the filing re-opens it from the day its mandate began`() {
        entrances(entrance)
        heldBy[2026] = 1
        offices += Triple(Role.BM, LocalDate.parse("2026-01-05"), LocalDate.parse("2026-06-01"))
        sweepAt("2026-01-05T22:15:00Z")
        acknowledge(filings().single(), "2026-01-20")
        val (first, second) = UUID.randomUUID() to UUID.randomUUID()
        firmManagerFrom = LocalDate.parse("2026-06-01")
        engaged += Triple(first, LocalDate.parse("2026-06-01"), null)
        sweepAt("2026-06-03T22:15:00Z")
        sweepAt("2026-06-04T22:15:00Z")
        val change = filings().single { it.ruleId == "PM-REG-002" }
        assertThat(change.subject).isEqualTo("2026-06-01")
        assertThat(change.dueOn).isEqualTo(LocalDate.parse("2026-06-15"))
        assertThat(change.basis).contains("the executive's holder changed from ${partyOf(0)} to $first on 2026-06-01")
        acknowledge(change, "2026-06-05")

        engaged += Triple(second, LocalDate.parse("2026-09-01"), null)
        sweepAt("2026-09-02T22:15:00Z")
        assertThat(filings().map { it.subject }).containsExactlyInAnyOrder("2026-01-05", "2026-06-01", "2026-09-01")
    }

    @Test
    fun `PM-REG-002 the same firm under a new mandate re-opens nothing`() {
        entrances(entrance)
        heldBy[2026] = 1
        offices += Triple(Role.BM, LocalDate.parse("2026-01-05"), null)
        val firm = UUID.randomUUID()
        engaged += Triple(firm, LocalDate.parse("2026-01-05"), LocalDate.parse("2026-06-01"))
        sweepAt("2026-01-05T22:15:00Z")
        acknowledge(filings().single(), "2026-01-20")
        engaged += Triple(firm, LocalDate.parse("2026-06-01"), null)
        sweepAt("2026-06-03T22:15:00Z")
        assertThat(filings()).hasSize(1)
    }

    private val firmMandate = UUID.randomUUID()

    /** The firm's mandate from 2025-01-01, ending on [endsOn] (null: in force), its latest entry valid until [validUntil]. */
    private fun firm(validUntil: String?, endsOn: String? = null) {
        firms.removeIf { it.mandateId == firmMandate }
        val entry = validUntil?.let { PmRegistrationEntry(UUID.randomUUID(), firmMandate, "123456789", "R-7", LocalDate.parse(it), Instant.EPOCH) }
        firms += FirmRegistration(firmMandate, LocalDate.parse("2025-01-01"), LocalDate.parse("2027-12-31"), endsOn?.let(LocalDate::parse), entry)
    }

    private fun renewals() = stored.filter { it.ruleId == "PM-PMC-002" }

    @Test
    fun `PM-PMC-002 the renewal task is raised 180 days before the last day to apply, one month before expiry, due on its valid-until`() {
        entrances(entrance)
        heldBy[2026] = 1
        firm("2027-01-31")
        sweepAt("2026-07-02T22:15:00Z")                                                  // 3 July: 181 days before 31 December
        assertThat(renewals()).isEmpty()
        sweepAt("2026-07-03T22:15:00Z")                                                  // 4 July: 180 days before the last day to apply
        sweepAt("2026-07-04T22:15:00Z")
        val task = renewals().single()
        assertThat(task.subject).isEqualTo("$firmMandate/2027-01-31")
        assertThat(task.dueOn).isEqualTo(LocalDate.parse("2027-01-31"))                  // the entry's own valid-until, not recomputed
        assertThat(task.basis).contains("register no. R-7", "REGISTRATION_RENEWAL_REMINDER_DAYS 180,90,30", "unconfirmed", "due 2027-01-31")
        assertThat(task.basis).contains("the last day to apply, 2026-12-31", "REGISTRATION_RENEWAL_APPLY_BEFORE_MONTHS 1", "чл. 15 ал. 6", "ЕИСЕС")
        assertThat(task.basisHash).hasSize(64)
    }

    @Test
    fun `PM-PMC-002 the task shows its 180, 90 and 30-day reminder stage before the last day to apply and reads overdue after expiry`() {
        entrances(entrance)
        firm("2027-01-31")
        sweepAt("2026-08-10T22:15:00Z")                                                  // the year's assembly task too, unheld
        val stage = { day: String -> stateOn(day).single { it.task.ruleId == "PM-PMC-002" } }
        assertThat(stage("2026-08-11").reminderDays).isEqualTo(180)
        assertThat(stage("2026-10-02").reminderDays).isEqualTo(90)                       // 90 days before the last day to apply, 31 December
        assertThat(stage("2026-10-01").reminderDays).isEqualTo(180)                      // 91 days before
        assertThat(stage("2026-12-01").reminderDays).isEqualTo(30)                       // 30 days before: a month ahead of the expiry
        assertThat(stage("2026-11-30").reminderDays).isEqualTo(90)
        assertThat(stage("2027-01-01").reminderDays).isEqualTo(30)
        assertThat(stage("2027-01-31").state).isEqualTo(TaskState.UPCOMING)
        assertThat(stage("2027-02-01").state).isEqualTo(TaskState.OVERDUE)
        assertThat(stateOn("2027-01-01").single { it.task.ruleId == "PM-GA-001" }.reminderDays).isNull()
    }

    @Test
    fun `PM-PMC-002 the renewal is read with its last day to apply, reminder stage and the ordinance's coming term`() {
        val read = RegistrationRenewalDates().of(LocalDate.parse("2027-01-31"), LocalDate.parse("2026-10-02"))
        assertThat(read.dueOn).isEqualTo(LocalDate.parse("2027-01-31"))
        assertThat(read.lastDay).isEqualTo(LocalDate.parse("2026-12-31"))
        assertThat(read.reminderDays).isEqualTo(90)
        assertThat(read.term).isNull()                                                 // its start is open: nothing in force
        assertThat(read.coming!!.let { it.length to it.start }).isEqualTo(1 to TermStart.NOT_SET)
        assertThat(read.coming!!.source).contains("чл. 15 ал. 6")
    }

    @Test
    fun `PM-PMC-002 a later entry valid past the old one meets the task, and the renewed entry gets its own in its turn`() {
        entrances(entrance)
        heldBy[2026] = 1
        heldBy[2027] = 1
        heldBy[2031] = 1
        firm("2027-01-31")
        sweepAt("2026-12-01T22:15:00Z")
        firm("2032-01-31")
        sweepAt("2026-12-10T22:15:00Z")
        val old = renewals().single()
        assertThat(metRows.single { it.taskId == old.id }.basis).contains("valid until 2032-01-31")
        assertThat(stateOn("2027-03-01").single { it.task.id == old.id }.let { it.state to it.reminderDays }).isEqualTo(TaskState.MET to null)
        sweepAt("2031-08-10T22:15:00Z")
        assertThat(renewals().map { it.subject }).containsExactly("$firmMandate/2027-01-31", "$firmMandate/2032-01-31")
    }

    @Test
    fun `PM-PMC-002 no renewal for an ended firm's mandate, one with no entry, or an entrance no firm manages`() {
        entrances(entrance)
        heldBy[2026] = 1
        sweepAt("2026-12-10T22:15:00Z")                                                  // self-managed: no firm at all
        firm(null)
        sweepAt("2026-12-11T22:15:00Z")                                                  // no entry: PM-PMC-001's banner, not a renewal
        firm("2027-01-31", endsOn = "2026-12-01")
        sweepAt("2026-12-12T22:15:00Z")                                                  // the mandate ended before the sweep day
        assertThat(renewals()).isEmpty()
    }

    private fun renewalMet() = renewals().single().let { task -> metRows.filter { it.taskId == task.id } }

    @Test
    fun `PM-PMC-002 the renewal task is closed by the first sweep after the firm's mandate ends before expiry, once`() {
        entrances(entrance)
        firm("2027-01-31")
        sweepAt("2026-12-01T22:15:00Z")
        firm("2027-01-31", endsOn = "2026-12-20")                                        // last day in force 19 December
        sweepAt("2026-12-18T22:15:00Z")                                                  // 19 December: still in force
        assertThat(renewalMet()).isEmpty()
        sweepAt("2026-12-19T22:15:00Z")                                                  // 20 December, Sofia: out of force
        sweepAt("2026-12-20T22:15:00Z")
        val closed = renewalMet().single()
        assertThat(closed.metOn).isEqualTo(LocalDate.parse("2026-12-20"))
        assertThat(closed.basis).contains("the firm's mandate ended on 2026-12-19", "valid-until 2027-01-31", "renewal not required (PM-PMC-002)")
        assertThat(stateOn("2027-03-01").single { it.task.ruleId == "PM-PMC-002" }.state).isEqualTo(TaskState.MET)
    }

    @Test
    fun `PM-PMC-002 the renewal task stays open, and overdue after expiry, while the mandate is in force or outran the certificate`() {
        entrances(entrance)
        firm("2027-01-31")
        sweepAt("2026-12-01T22:15:00Z")
        sweepAt("2027-02-04T22:15:00Z")                                                  // in force past expiry, unrenewed
        assertThat(renewalMet()).isEmpty()
        assertThat(stateOn("2027-02-05").single { it.task.ruleId == "PM-PMC-002" }.state).isEqualTo(TaskState.OVERDUE)
        firm("2027-01-31", endsOn = "2027-03-01")                                        // ended, but after the certificate did
        sweepAt("2027-03-04T22:15:00Z")
        assertThat(renewalMet()).isEmpty()
        assertThat(stateOn("2027-03-05").single { it.task.ruleId == "PM-PMC-002" }.state).isEqualTo(TaskState.OVERDUE)
    }

    @Test
    fun `PM-PMC-002 a renewal recorded before the mandate ends closes the task as renewed, not as ended`() {
        entrances(entrance)
        firm("2027-01-31")
        sweepAt("2026-12-01T22:15:00Z")
        firm("2032-01-31", endsOn = "2026-12-20")
        sweepAt("2026-12-10T22:15:00Z")
        sweepAt("2026-12-21T22:15:00Z")
        val closed = renewals().first { it.subject == "$firmMandate/2027-01-31" }.let { task -> metRows.single { it.taskId == task.id } }
        assertThat(closed.basis).contains("valid until 2032-01-31").doesNotContain("mandate ended")
        assertThat(closed.metOn).isEqualTo(LocalDate.parse("2026-12-11"))
    }

    /** The firm's mandate from 2025-01-01, its certificate received on 2025-01-10, with [policies]; ending on [endsOn] (null: in force). */
    private fun insuredFirm(vararg policies: InsurancePolicy, endsOn: String? = null) {
        firms.removeIf { it.mandateId == firmMandate }
        val entry = PmRegistrationEntry(UUID.randomUUID(), firmMandate, "123456789", "R-7", LocalDate.parse("2030-01-10"), Instant.EPOCH, LocalDate.parse("2025-01-10"))
        firms += FirmRegistration(firmMandate, LocalDate.parse("2025-01-01"), LocalDate.parse("2027-12-31"), endsOn?.let(LocalDate::parse), entry, policies.toList())
    }

    /** A policy concluded on 2025-01-20 (within 15 days of receipt), submitted on 2025-01-25 (within 7), covering [from]..[to]. */
    private fun policy(from: String, to: String, concluded: String = "2025-01-20", submitted: String? = "2025-01-25") = InsurancePolicy(
        UUID.randomUUID(), firmMandate, "ЗД Пример", "P-$from", LocalDate.parse(from), LocalDate.parse(to),
        LocalDate.parse(concluded), submitted?.let(LocalDate::parse), null, Instant.EPOCH,
    )

    private fun insurance() = stored.filter { it.ruleId == "PM-PMC-003" }
    private fun insuranceMet() = insurance().flatMap { t -> metRows.filter { it.taskId == t.id } }

    @Test
    fun `PM-PMC-003 a gap in the firm's insurance raises one task, due the day it was found, with its basis, and none while covered`() {
        entrances(entrance)
        heldBy[2026] = 1
        val first = policy("2025-01-20", "2026-01-19")
        insuredFirm(first)
        sweepAt("2025-12-31T22:15:00Z")                                                  // 1 January 2026: covered
        assertThat(insurance()).isEmpty()
        insuredFirm(first, policy("2026-01-25", "2027-01-24", concluded = "2026-01-15", submitted = "2026-01-16"))
        sweepAt("2026-01-20T22:15:00Z")                                                  // 21 January: the old cover ran out on the 19th
        sweepAt("2026-01-21T22:15:00Z")                                                  // still a gap: no second task
        val task = insurance().single()
        assertThat(task.subject).isEqualTo("$firmMandate/GAP/2026-01-21")
        assertThat(task.dueOn).isEqualTo(LocalDate.parse("2026-01-21"))                  // the day found: no term invented
        assertThat(task.basis).contains("NON_COMPLIANT on 2026-01-21: GAP", "PMC_INSURANCE_CONCLUDE_DAYS 15", "PMC_INSURANCE_SUBMIT_DAYS 7", "unconfirmed", "certificate received 2025-01-10")
        assertThat(task.basisHash).hasSize(64)
        assertThat(stateOn("2026-01-23").single { it.task.ruleId == "PM-PMC-003" }.state).isEqualTo(TaskState.OVERDUE)
    }

    @Test
    fun `PM-PMC-003 the task is met by the sweep that finds the insurance compliant again, and a new gap raises a new task`() {
        entrances(entrance)
        heldBy[2026] = 1
        val first = policy("2025-01-20", "2026-01-19")
        val second = policy("2026-01-25", "2027-01-24", concluded = "2026-01-15", submitted = "2026-01-16")
        insuredFirm(first, second)
        sweepAt("2026-01-21T22:15:00Z")                                                  // 22 January: gap
        sweepAt("2026-01-24T22:15:00Z")                                                  // 25 January: the new cover begins
        val met = insuranceMet().single()
        assertThat(met.metOn).isEqualTo(LocalDate.parse("2026-01-25"))
        assertThat(met.basis).contains("no longer shows GAP", "COMPLIANT")
        sweepAt("2026-01-25T22:15:00Z")
        assertThat(insuranceMet()).hasSize(1)
        assertThat(stateOn("2026-02-01").single { it.task.ruleId == "PM-PMC-003" }.state).isEqualTo(TaskState.MET)
        sweepAt("2027-01-25T22:15:00Z")                                                  // 26 January 2027: uncovered again
        assertThat(insurance().map { it.subject }).containsExactly("$firmMandate/GAP/2026-01-22", "$firmMandate/GAP/2027-01-26")
    }

    @Test
    fun `PM-PMC-003 a late conclusion or submission raises its own task per breach and stays open while the mandate is in force`() {
        entrances(entrance)
        heldBy[2025] = 1
        insuredFirm(policy("2025-02-01", "2026-01-31", concluded = "2025-02-01", submitted = "2025-02-20"))   // concluded after 25 Jan; submitted after 8 Feb
        sweepAt("2025-03-01T22:15:00Z")
        assertThat(insurance().map { it.subject.split('/')[1] }).containsExactlyInAnyOrder("LATE_CONCLUSION", "LATE_SUBMISSION")
        sweepAt("2025-06-01T22:15:00Z")                                                  // the rule names no cure: still open, none raised again
        assertThat(insurance()).hasSize(2)
        assertThat(insuranceMet()).isEmpty()
    }

    @Test
    fun `PM-PMC-003 the task is closed as not required by the first sweep after the firm's mandate ends, and an ended mandate raises none`() {
        entrances(entrance)
        heldBy[2026] = 1
        insuredFirm(policy("2025-01-20", "2026-01-19"))
        sweepAt("2026-02-01T22:15:00Z")
        insuredFirm(policy("2025-01-20", "2026-01-19"), endsOn = "2026-02-10")
        sweepAt("2026-02-08T22:15:00Z")                                                  // 9 February: still in force
        assertThat(insuranceMet()).isEmpty()
        sweepAt("2026-02-09T22:15:00Z")                                                  // 10 February: out of force
        sweepAt("2026-02-10T22:15:00Z")
        val closed = insuranceMet().single()
        assertThat(closed.metOn).isEqualTo(LocalDate.parse("2026-02-10"))
        assertThat(closed.basis).contains("the firm's mandate ended on 2026-02-09", "no longer required (PM-PMC-003)")
        assertThat(insurance()).hasSize(1)
    }

    @Test
    fun `PM-PMC-003 an entrance no firm manages raises no insurance task`() {
        entrances(entrance)
        heldBy[2026] = 1
        sweepAt("2026-06-01T22:15:00Z")
        assertThat(insurance()).isEmpty()
    }

    private val assemblyId = UUID.randomUUID()
    private fun minutesTasks() = stored.filter { it.ruleId == "PM-GA-019" }

    /** An assembly that met on 1 December 2026, its minutes due on 8 December, posted on [postedOn]. */
    private fun met(postedOn: String? = null) {
        owedMinutes.clear()
        owedMinutes += MinutesOwed(assemblyId, LocalDate.parse("2026-12-01"), LocalDate.parse("2026-12-08"), postedOn?.let(LocalDate::parse), "GA_MINUTES_DAYS", 7, "чл. 16 ЗУЕС")
    }

    @Test
    fun `PM-GA-019 day 8 without minutes raises an overdue compliance task, met on the day the protocol is posted`() {
        entrances(entrance)
        heldBy[2026] = 1
        met()
        sweepAt("2026-12-07T22:15:00Z")                                                  // 00:15 on 8 December, the last day
        assertThat(minutesTasks()).isEmpty()
        sweepAt("2026-12-08T22:15:00Z")                                                  // day 8 in Sofia
        sweepAt("2026-12-09T22:15:00Z")
        val task = minutesTasks().single()
        assertThat(task.subject).isEqualTo(assemblyId.toString())
        assertThat(task.dueOn).isEqualTo(LocalDate.parse("2026-12-08"))
        assertThat(task.basis).contains("met on 2026-12-01", "GA_MINUTES_DAYS 7", "чл. 16 ЗУЕС", "not posted", "swept on 2026-12-09", "due 2026-12-08")
        assertThat(task.basisHash).hasSize(64)
        assertThat(task.lawVersion to task.engineVersion).isEqualTo(zues.law.CATALOGUE_VERSION to zues.law.ENGINE_VERSION)
        assertThat(stateOn("2026-12-09").single { it.task.id == task.id }.state).isEqualTo(TaskState.OVERDUE)
        met(postedOn = "2026-12-11")
        sweepAt("2026-12-11T22:15:00Z")
        sweepAt("2026-12-12T22:15:00Z")
        assertThat(metRows.single { it.taskId == task.id }.metOn).isEqualTo(LocalDate.parse("2026-12-11"))
        assertThat(stateOn("2026-12-10").single { it.task.id == task.id }.state).isEqualTo(TaskState.OVERDUE)
        assertThat(stateOn("2026-12-11").single { it.task.id == task.id }.state).isEqualTo(TaskState.MET)
        assertThat(minutesTasks()).hasSize(1)
    }

    @Test
    fun `PM-GA-019 minutes posted by the last day raise no task, and minutes posted late still raise one, met when posted`() {
        entrances(entrance)
        heldBy[2026] = 1
        met(postedOn = "2026-12-08")
        sweepAt("2026-12-14T22:15:00Z")
        assertThat(minutesTasks()).isEmpty()
        met(postedOn = "2026-12-10")                                                     // late, and posted before any sweep saw day 8
        sweepAt("2026-12-15T22:15:00Z")
        val task = minutesTasks().single()
        assertThat(task.basis).contains("posted on 2026-12-10")
        assertThat(metRows.single { it.taskId == task.id }.metOn).isEqualTo(LocalDate.parse("2026-12-10"))
        assertThat(stateOn("2026-12-09").single { it.task.id == task.id }.state).isEqualTo(TaskState.OVERDUE)
    }

    private fun elections() = stored.filter { it.ruleId == "PM-GOV-004" }

    /** A manager's mandate 2025-03-01..2027-03-01 whose election is [kind] from [from], with the day the office is left. */
    private fun owes(kind: StandingKind, from: String, role: Role = Role.BM): StandingMandate {
        val leaves = LocalDate.parse("2027-03-01")
        val m = StandingMandate(UUID.randomUUID(), UUID.randomUUID(), role, LocalDate.parse("2025-03-01"), leaves,
            Standing(kind, electBy = leaves, actingSince = leaves.takeIf { kind == StandingKind.EXPIRED_ACTING }))
        owing += m to LocalDate.parse(from)
        return m
    }

    @Test
    fun `PM-GOV-004 an election task is raised when the election falls due before expiry, once, due the day the office is left`() {
        entrances(entrance)
        heldBy[2026] = 1
        heldBy[2027] = 1
        val m = owes(StandingKind.ELECTION_DUE, "2026-12-31")                            // 60 days before 1 March 2027 (the law module's reminder)
        sweepAt("2026-12-29T22:15:00Z")
        assertThat(elections()).isEmpty()
        sweepAt("2026-12-30T22:15:00Z")                                                  // 31 December in Sofia
        sweepAt("2026-12-31T22:15:00Z")
        val task = elections().single()
        assertThat(task.subject).isEqualTo(m.mandateId.toString())
        assertThat(task.dueOn).isEqualTo(LocalDate.parse("2027-03-01"))
        assertThat(task.basis).contains("ELECTION_DUE on 2026-12-31", "MANDATE_ELECTION_REMINDER_DAYS 60", "unconfirmed", "incumbent continues", "due 2027-03-01")
        assertThat(task.basisHash).hasSize(64)
        assertThat(task.lawVersion to task.engineVersion).isEqualTo(zues.law.CATALOGUE_VERSION to zues.law.ENGINE_VERSION)
        assertThat(stateOn("2027-03-01").single { it.task.id == task.id }.state).isEqualTo(TaskState.UPCOMING)
        assertThat(stateOn("2027-03-02").single { it.task.id == task.id }.state).isEqualTo(TaskState.OVERDUE)
    }

    @Test
    fun `PM-GOV-004 a mandate acting past term raises the task too, met only once a successor is on record`() {
        entrances(entrance)
        heldBy[2027] = 1
        val m = owes(StandingKind.EXPIRED_ACTING, "2027-03-01")
        owes(StandingKind.ELECTION_DUE, "2027-03-01", role = Role.CTL)                   // the controller does not continue: no election task
        sweepAt("2027-03-04T22:15:00Z")
        val task = elections().single()
        assertThat(task.basis).contains("EXPIRED_ACTING on 2027-03-05")
        sweepAt("2027-03-05T22:15:00Z")
        assertThat(metRows.filter { it.taskId == task.id }).isEmpty()
        val next = FollowingMandate(UUID.randomUUID(), LocalDate.parse("2027-04-01"))
        successors[m.mandateId] = next
        sweepAt("2027-03-09T22:15:00Z")
        val done = metRows.single { it.taskId == task.id }
        assertThat(done.metOn).isEqualTo(LocalDate.parse("2027-03-10"))
        assertThat(done.basis).contains("mandate ${next.mandateId} from 2027-04-01 succeeds mandate ${m.mandateId}")
        sweepAt("2027-03-10T22:15:00Z")
        assertThat(elections()).hasSize(1)
        assertThat(metRows.filter { it.taskId == task.id }).hasSize(1)
    }

    @Test
    fun `PM-GOV-004 a mandate already succeeded on record raises no election task`() {
        entrances(entrance)
        heldBy[2027] = 1
        val m = owes(StandingKind.EXPIRED_ACTING, "2027-03-01")
        successors[m.mandateId] = FollowingMandate(UUID.randomUUID(), LocalDate.parse("2027-03-10"))
        whenever(standing.of(any(), any())).thenAnswer { listOf(m) }                     // still read as acting until the successor begins
        sweepAt("2027-03-04T22:15:00Z")
        assertThat(elections()).isEmpty()
    }

    private fun audits() = stored.filter { it.ruleId == "PM-GOV-007" }

    @Test
    fun `PM-GOV-007 annual audit task auto-created for a controller in office, once a year, due 31 December`() {
        entrances(entrance)
        heldBy[2026] = 1
        heldBy[2027] = 1
        offices += Triple(Role.BM, LocalDate.parse("2026-01-01"), null)
        sweepAt("2026-03-01T22:15:00Z")
        assertThat(audits()).isEmpty()                                                    // no controller in office: none owed
        offices += Triple(Role.CTL, LocalDate.parse("2026-04-01"), null)
        sweepAt("2026-04-01T22:15:00Z")
        sweepAt("2026-04-02T22:15:00Z")
        val task = audits().single()
        assertThat(task.subject).isEqualTo("2026")
        assertThat(task.dueOn).isEqualTo(LocalDate.parse("2026-12-31"))
        assertThat(task.basis).contains("CASHBOX_AUDITS_PER_YEAR 1", "чл. 24 ЗУЕС", "reported to the general assembly", "0 report(s) audited in 2026", "due 2026-12-31")
        assertThat(task.basisHash).isEqualTo(ComplianceSweep.sha256(task.basis))
        assertThat(task.lawVersion to task.engineVersion).isEqualTo(zues.law.CATALOGUE_VERSION to zues.law.ENGINE_VERSION)
        assertThat(stateOn("2026-12-31").single { it.task.id == task.id }.state).isEqualTo(TaskState.UPCOMING)
        assertThat(stateOn("2027-01-01").single { it.task.id == task.id }.state).isEqualTo(TaskState.OVERDUE)
        sweepAt("2027-01-01T22:15:00Z")
        assertThat(audits().map { it.subject to it.dueOn }).containsExactly("2026" to LocalDate.parse("2026-12-31"), "2027" to LocalDate.parse("2027-12-31"))
    }

    @Test
    fun `PM-GOV-007 a year whose cashbox audit is already reported raises no task`() {
        entrances(entrance)
        heldBy[2026] = 1
        offices += Triple(Role.CTL, LocalDate.parse("2026-01-01"), null)
        audited += LocalDate.parse("2026-02-10")
        audited += LocalDate.parse("2025-11-30")                                          // another year's audit counts for that year only
        sweepAt("2026-02-11T22:15:00Z")
        assertThat(audits()).isEmpty()
    }

    @Test
    fun `PM-BOOK-003 day 16 without a declaration raises one overdue task for the manager, met when it is filed`() {
        entrances(entrance)
        val owed = OwedDeclaration(UUID.randomUUID(), UUID.randomUUID(), LocalDate.parse("2026-06-01"), LocalDate.parse("2026-06-16"), false)
        owedDeclarations += owed
        fun mine() = stored.filter { it.ruleId == "PM-BOOK-003" }

        sweepAt("2026-06-15T22:15:00Z")                                   // 00:15 on 16 June in Sofia, the last day to file
        assertThat(mine()).isEmpty()
        sweepAt("2026-06-16T22:15:00Z")                                   // day 16
        sweepAt("2026-06-17T22:15:00Z")

        val task = mine().single()
        assertThat(task.subject).isEqualTo("${owed.unitId}/${owed.partyId}/2026-06-01")
        assertThat(task.dueOn).isEqualTo(LocalDate.parse("2026-06-16"))
        assertThat(task.basis).contains("owed to the manager", "BOOK_DECLARATION_DAYS 15", "чл. 7 ал. 3 ЗУЕС", "none filed", "swept on 2026-06-17")
        assertThat(task.basisHash).isEqualTo(ComplianceSweep.sha256(task.basis))
        assertThat(stateOn("2026-06-17").single { it.task.id == task.id }.state).isEqualTo(TaskState.OVERDUE)

        declaredOn = LocalDate.parse("2026-06-20")
        sweepAt("2026-06-20T22:15:00Z")
        sweepAt("2026-06-21T22:15:00Z")
        assertThat(mine()).hasSize(1)
        val closed = metRows.single { it.taskId == task.id }
        assertThat(closed.metOn).isEqualTo(LocalDate.parse("2026-06-20"))
    }

    @Test
    fun `PM-GOV-012 the founding meeting raises one register filing task, due fourteen days after it`() {
        entrances(entrance)
        founded = FoundedAssociation(UUID.randomUUID(), "Сдружение", LocalDate.parse("2026-03-02"), null)
        sweepAt("2026-03-03T12:00:00Z")
        sweepAt("2026-03-04T12:00:00Z")
        val task = stored.single { it.ruleId == ComplianceSweep.GOV_FOUNDING }
        assertThat(task.dueOn).isEqualTo(LocalDate.parse("2026-03-16"))
        assertThat(task.subject).startsWith("register/")
        assertThat(task.basis).contains("FOUNDING_FILING_TERM_DAYS 14", "чл. 29 ЗУЕС", "unconfirmed")
    }

    @Test
    fun `PM-GOV-012 an association already registered with BULSTAT raises no filing task`() {
        entrances(entrance)
        founded = FoundedAssociation(UUID.randomUUID(), "Сдружение", LocalDate.parse("2026-03-02"), LocalDate.parse("2026-03-02"))
        sweepAt("2026-03-03T12:00:00Z")
        assertThat(stored.filter { it.ruleId == ComplianceSweep.GOV_FOUNDING }).isEmpty()
    }

    private fun changeTasks() = stored.filter { it.ruleId == "PM-BOOK-003" }

    @Test
    fun `PM-BOOK-003 a change 16 days old and undeclared raises the manager's task once, 15 days nothing`() {
        entrances(entrance)
        heldBy[2026] = 1
        val unit = UUID.randomUUID()
        changedData += DeclaredDataChange(unit, DeclaredDataChangeKind.ANIMAL_BEGAN, LocalDate.parse("2026-03-02"))
        sweepAt("2026-03-17T08:00:00Z")                                    // day 15: still in time
        assertThat(changeTasks()).isEmpty()

        sweepAt("2026-03-18T08:00:00Z")
        val again = sweepAt("2026-03-19T08:00:00Z")
        val task = changeTasks().single()
        assertThat(again.raised).isZero()
        assertThat(task.subject).isEqualTo("change/$unit/2026-03-02")
        assertThat(task.dueOn).isEqualTo(LocalDate.parse("2026-03-17"))
        assertThat(task.basis).contains("owed to the manager", "ANIMAL_BEGAN on 2026-03-02", "BOOK_DECLARATION_DAYS 15")
        assertThat(stateOn("2026-03-18").single { it.task.id == task.id }.state).isEqualTo(TaskState.OVERDUE)
        assertThat(metRows).isEmpty()
    }

    @Test
    fun `PM-BOOK-003 a change whose day 15 is a Saturday is due the Monday after`() {
        entrances(entrance)
        heldBy[2026] = 1
        changedData += DeclaredDataChange(UUID.randomUUID(), DeclaredDataChangeKind.ANIMAL_BEGAN, LocalDate.parse("2026-03-06"))
        sweepAt("2026-03-23T08:00:00Z")                                    // the Monday 21 March rolls to: still in time
        assertThat(changeTasks()).isEmpty()

        sweepAt("2026-03-24T08:00:00Z")
        assertThat(changeTasks().single().dueOn).isEqualTo(LocalDate.parse("2026-03-23"))
    }

    @Test
    fun `PM-BOOK-003 a newer declaration closes the change's task, on the day it counted`() {
        entrances(entrance)
        heldBy[2026] = 1
        changedData += DeclaredDataChange(UUID.randomUUID(), DeclaredDataChangeKind.HOUSEHOLD_MEMBER_ENDED, LocalDate.parse("2026-03-02"))
        sweepAt("2026-03-18T08:00:00Z")
        val task = changeTasks().single()
        redeclaredOn = LocalDate.parse("2026-03-20")

        val run = sweepAt("2026-03-23T08:00:00Z")
        sweepAt("2026-03-24T08:00:00Z")
        assertThat(run.met).isEqualTo(1)
        assertThat(metRows.single().metOn).isEqualTo(LocalDate.parse("2026-03-20"))
        assertThat(metRows.single().basis).contains("no longer undeclared per the registry")
        assertThat(stateOn("2026-03-23").single { it.task.id == task.id }.state).isEqualTo(TaskState.MET)
        assertThat(changeTasks()).hasSize(1)
    }
}
