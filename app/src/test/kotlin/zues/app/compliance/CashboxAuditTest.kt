package zues.app.compliance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.app.evidence.Documents
import zues.app.evidence.StoredDocument
import zues.app.identity_org.Standing
import zues.app.identity_org.StandingKind
import zues.app.identity_org.StandingMandate
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Policy
import zues.app.policy.Role
import zues.app.policy.RoleSource
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** The controller's cashbox audit report over an in-memory store, roles from a stub source (PM-GOV-007, PM-GOV-008). */
class CashboxAuditTest {

    private val entrance = UUID.randomUUID()
    private val controller = Asking(null, UUID.randomUUID())
    private val manager = Asking(null, UUID.randomUUID())
    private var controllerFrom = LocalDate.parse("2026-01-01")
    private val stored = mutableListOf<StatutoryTask>()
    private val metRows = mutableListOf<StatutoryTaskMet>()
    private val filed = mutableListOf<CashboxReport>()
    private val document = UUID.randomUUID()

    private val reports = mock<CashboxReportRepository>()
    private val tasks = mock<StatutoryTaskRepository>()
    private val met = mock<StatutoryTaskMetRepository>()
    private val documents = mock<Documents>()
    private val aggregates = mock<JdbcAggregateTemplate>()
    private val policy = Policy(listOf(RoleSource { who, entranceId, asAt ->
        when {
            who.party == controller.party && !asAt.isBefore(controllerFrom) -> setOf(Held(Role.CTL, entranceId))
            who.party == manager.party -> setOf(Held(Role.BM, entranceId))
            else -> emptySet()
        }
    }))

    init {
        whenever(reports.findByEntranceIdOrderByAuditedOnAsc(any())).thenAnswer { filed.sortedBy { it.auditedOn } }
        whenever(tasks.findByEntranceIdAndRuleId(any(), any())).thenAnswer { a -> stored.filter { it.ruleId == a.arguments[1] } }
        whenever(met.findAllById(any())).thenAnswer { a -> val ids = (a.arguments[0] as Iterable<*>).toSet(); metRows.filter { it.taskId in ids } }
        whenever(documents.find(any(), any())).thenAnswer { a -> if (a.arguments[1] == document) mock<StoredDocument>() else null }
        whenever(aggregates.insert(any<Any>())).thenAnswer { a ->
            when (val row = a.arguments[0]) {
                is CashboxReport -> filed += row
                is StatutoryTaskMet -> metRows += row
            }
            a.arguments[0]
        }
    }

    private val audits = CashboxAudits(reports, tasks, met, documents, policy, aggregates, Clock.fixed(Instant.parse("2026-11-20T08:00:00Z"), ZoneOffset.UTC))

    private fun yearTask(year: Int = 2026): StatutoryTask {
        val ctl = StandingMandate(UUID.randomUUID(), controller.party, Role.CTL, controllerFrom, controllerFrom.plusYears(2), Standing(StandingKind.IN_TERM))
        return ComplianceSweep.auditTask(entrance, year, auditsOwed(year)!!, listOf(ctl), 0, LocalDate.parse("$year-01-01"), Instant.EPOCH).also { stored += it }
    }

    private fun report(on: String = "2026-11-15", from: String = "2025-11-16", to: String = on, findings: String? = "the cashbox agrees with the ledger", doc: UUID? = document) =
        FileCashboxReport(LocalDate.parse(on), LocalDate.parse(from), LocalDate.parse(to), findings, doc)

    @Test
    fun `PM-GOV-007 the controller's report is recorded with its basis and closes the year's audit task`() {
        val task = yearTask()
        val r = audits.file(entrance, report(), controller)
        assertThat(r.filedBy).isEqualTo(controller.party)
        assertThat(r.auditedOn to (r.periodFrom to r.periodTo)).isEqualTo(LocalDate.parse("2026-11-15") to (LocalDate.parse("2025-11-16") to LocalDate.parse("2026-11-15")))
        assertThat(r.documentId).isEqualTo(document)
        assertThat(r.basis).contains("cashbox audited on 2026-11-15", "as CTL", "CASHBOX_AUDITS_PER_YEAR 1 (чл. 24 ЗУЕС)", "evidence document $document", "filed on 2026-11-20")
        assertThat(r.basisHash).isEqualTo(ComplianceSweep.sha256(r.basis))
        assertThat(r.lawVersion to r.engineVersion).isEqualTo(zues.law.CATALOGUE_VERSION to zues.law.ENGINE_VERSION)
        val done = metRows.single { it.taskId == task.id }
        assertThat(done.metOn).isEqualTo(LocalDate.parse("2026-11-20"))
        assertThat(done.basis).contains("1 cashbox audit report(s) of 2026", r.id.toString())
        assertThat(stateOn(task, metRows.single(), LocalDate.parse("2027-01-01")).state).isEqualTo(TaskState.MET)
    }

    @Test
    fun `PM-GOV-007 a report of another year's audit leaves this year's task open`() {
        val task = yearTask(2025)
        yearTask(2026)
        audits.file(entrance, report(on = "2026-01-10", from = "2025-01-01", to = "2025-12-31"), controller)
        assertThat(metRows.map { it.taskId }).doesNotContain(task.id).hasSize(1)
    }

    @Test
    fun `PM-GOV-008 only the controller files a cashbox report, and only one in office on the audit day`() {
        assertThatThrownBy { audits.file(entrance, report(), manager) }.isInstanceOf(CashboxReportForbidden::class.java)
            .hasMessageContaining("control board or controller").extracting("ruleId").isEqualTo("PM-GOV-007")
        assertThatThrownBy { audits.file(entrance, report(), Asking(null, null)) }.isInstanceOf(CashboxReportForbidden::class.java)
        controllerFrom = LocalDate.parse("2026-11-16")
        assertThatThrownBy { audits.file(entrance, report(on = "2026-11-15"), controller) }.isInstanceOf(CashboxReportForbidden::class.java)
            .hasMessageContaining("on the audit day, 2026-11-15")
        assertThat(filed).isEmpty()
    }

    @Test
    fun `PM-GOV-007 a report without its findings, its document or a period ending by the audit is refused`() {
        yearTask()
        listOf(
            report(findings = "  ") to "findings",
            report(doc = null) to "document in evidence",
            report(doc = UUID.randomUUID()) to "no document",
            report(to = "2026-11-16") to "does not end on or before",
            report(from = "2026-11-16", to = "2026-11-15") to "does not end on or before",
            report(on = "2026-11-21") to "after today",
            FileCashboxReport(null, LocalDate.parse("2026-01-01"), LocalDate.parse("2026-02-01"), "x", document) to "audited is required",
        ).forEach { (request, why) ->
            assertThatThrownBy { audits.file(entrance, request, controller) }.isInstanceOf(CashboxReportRefused::class.java).hasMessageContaining(why)
        }
        assertThat(filed).isEmpty()
        assertThat(metRows).isEmpty()
    }

    @Test
    fun `PM-GOV-008 the reports are read by the manager and the controller, not by anyone else`() {
        audits.file(entrance, report(), controller)
        assertThat(audits.of(entrance, manager)).hasSize(1)
        assertThat(audits.of(entrance, controller).single().findings).isEqualTo("the cashbox agrees with the ledger")
        assertThatThrownBy { audits.of(entrance, Asking(null, UUID.randomUUID())) }.isInstanceOf(CashboxReportForbidden::class.java)
    }
}
