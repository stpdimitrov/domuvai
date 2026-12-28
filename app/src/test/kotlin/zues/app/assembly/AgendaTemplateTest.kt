package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.app.identity_org.MandateStanding
import zues.app.identity_org.StandingMandate
import zues.app.policy.Role
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** The agenda template over mocked stores: when the controller's report is put on an agenda, and how it leaves it (PM-GOV-007). */
class AgendaTemplateTest {

    private val entranceId = UUID.randomUUID()
    private val by = Actor(UUID.randomUUID(), "https://id.example.test/realms/domuvai", "login")
    private val clock = Clock.fixed(Instant.parse("2026-10-09T09:00:00Z"), ZoneOffset.UTC)
    private val aggregates: JdbcAggregateTemplate = mock { on { insert(any<Any>()) } doAnswer { it.arguments[0] } }
    private val assemblies: AssemblyRepository = mock()
    private val agenda: AgendaItemRepository = mock()
    private val service = AssemblyService(aggregates, assemblies, agenda, LawMajorities(), clock, ManagementForms { "GA" }, RowsOnAggregates(aggregates))
    private val standing: MandateStanding = mock()
    private val removals: AgendaRemovalStore = mock()
    private var report: CitedCashboxReport? = null
    private val template = AgendaTemplate(standing, CashboxReportSource { report }, service, removals, clock)

    private fun assembly(urgent: Boolean = false, body: DecidingBody = DecidingBody.GENERAL_ASSEMBLY) = Assembly(
        UUID.randomUUID(), entranceId, by.party, "BM", Instant.parse("2026-11-20T17:00:00Z"), "фоайето", "IN_PERSON",
        "DRAFT", urgent, if (urgent) "теч" else null, decidingBody = body.name,
    ).also { whenever(assemblies.lock(it.id, entranceId)).thenReturn(it) }

    private fun inOffice(role: Role) {
        val mandate = mock<StandingMandate> { on { this.role }.thenReturn(role) }
        whenever(standing.of(eq(entranceId), any())).thenReturn(listOf(mandate))
    }

    private fun added(): AgendaItem = argumentCaptor<Any>().also { verify(aggregates, org.mockito.kotlin.atLeastOnce()).insert(it.capture()) }
        .allValues.filterIsInstance<AgendaItem>().single()

    @Test
    fun `PM-GOV-007 an ordinary assembly with a controller in office gets their report, citing the latest cashbox audit`() {
        inOffice(Role.CTL)
        report = CitedCashboxReport(UUID.randomUUID(), LocalDate.parse("2026-09-30"), LocalDate.parse("2026-01-01"), LocalDate.parse("2026-09-30"))
        assertThat(template.apply(assembly())).isTrue()
        val item = added()
        assertThat(item.templateRef).isEqualTo(CONTROLLER_REPORT)
        assertThat(item.citedReportId).isEqualTo(report!!.id)
        assertThat(item.text).contains("контрольора", "2026-09-30", "2026-01-01")
    }

    @Test
    fun `PM-GOV-007 with no report filed yet the item is there and cites none`() {
        inOffice(Role.CTL)
        assertThat(template.apply(assembly())).isTrue()
        assertThat(added().citedReportId).isNull()
    }

    @Test
    fun `PM-GOV-007 no controller in office, an urgent assembly or the association's gets no report item`() {
        inOffice(Role.BM)
        assertThat(template.apply(assembly())).isFalse()
        inOffice(Role.CTL)
        assertThat(template.apply(assembly(urgent = true))).isFalse()
        assertThat(template.apply(assembly(body = DecidingBody.ASSOCIATION))).isFalse()
        verify(aggregates, never()).insert(any<Any>())
    }

    @Test
    fun `PM-GOV-007 the report item is removed only with a reason, which is kept, and no other item is removed`() {
        val assembly = assembly()
        val item = AgendaItem(UUID.randomUUID(), entranceId, assembly.id, 1, "Доклад", "GENERAL", "M", templateRef = CONTROLLER_REPORT)
        val other = item.copy(id = UUID.randomUUID(), ordinal = 2, templateRef = null)
        whenever(agenda.findByAssemblyIdOrderByOrdinal(assembly.id)).thenReturn(listOf(item, other))

        assertThatThrownBy { template.remove(entranceId, assembly.id, item.id, "  ", by) }.hasMessageContaining("PM-GOV-007")
        assertThatThrownBy { template.remove(entranceId, assembly.id, other.id, "причина", by) }.isInstanceOf(IllegalStateException::class.java)
        verify(agenda, never()).delete(any<AgendaItem>())
        verify(removals, never()).add(any(), any(), anyOrNull())

        val removed = template.remove(entranceId, assembly.id, item.id, " няма контрольор ", by)
        assertThat(removed.reason).isEqualTo("няма контрольор")
        assertThat(removed.removedBy).isEqualTo(by.party)
        verify(agenda).delete(item)
        verify(removals).add(entranceId, removed, by)
    }
}
