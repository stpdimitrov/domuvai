package zues.app.identity_org

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import zues.app.policy.Asking
import zues.app.policy.Login
import zues.app.policy.Policy
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

private const val ISSUER = "https://id.example.test/realms/domuvai"

/** An entrance has two bodies — the general assembly and the board or the sole manager — and no third (PM-GOV-002). Tables mocked, no Spring. */
class GovernanceTest {

    private val store: MandateStore = mock()
    private val acts: MandateActLog = mock()
    private val entrance = UUID.randomUUID()
    private val governance = Governance(store)
    private val operator = Asking(Login(ISSUER, "operator"), null)
    private val clock = Clock.fixed(Instant.parse("2026-05-31T21:30:00Z"), ZoneOffset.UTC)
    private val administration = MandateAdministration(store, Policy(listOf(Administrators(ISSUER, "operator"))), acts, clock, { _, _, _ -> true })

    private fun day(d: String) = LocalDate.parse(d)
    private fun mandate(body: String, from: String, to: String) = Mandate(UUID.randomUUID(), entrance, body, UUID.randomUUID(), day(from), day(to), null)

    @Test
    fun `PM-GOV-002 the entrance's governance exposes exactly two bodies — the general assembly, deliberative, and the executive`() {
        whenever(store.ofEntrance(entrance)).thenReturn(emptyList())
        val governed = governance.of(entrance, day("2026-06-01"))
        assertThat(governed.bodies).containsExactly(GoverningBody.GENERAL_ASSEMBLY, GoverningBody.EXECUTIVE)
        assertThat(governed.bodies.map { it.function }).containsExactly(BodyFunction.DELIBERATIVE, BodyFunction.EXECUTIVE)
        assertThat(governed.executive).describedAs("no executive mandate on record").isNull()
    }

    @Test
    fun `PM-GOV-002 the executive is the board or the sole manager — a firm acts as the manager, the controller and the cashier are no body`() {
        assertThat(ExecutiveForm.entries).containsExactly(ExecutiveForm.BOARD, ExecutiveForm.MANAGER)
        assertThat(ExecutiveForm.of("MB")).isEqualTo(ExecutiveForm.BOARD)
        assertThat(ExecutiveForm.of("BM")).isEqualTo(ExecutiveForm.MANAGER)
        assertThat(ExecutiveForm.of("PMC")).isEqualTo(ExecutiveForm.MANAGER)
        for (office in listOf("CTL", "CSH", "GA", "XYZ", "")) assertThat(ExecutiveForm.of(office)).describedAs(office).isNull()
    }

    @Test
    fun `PM-GOV-002 on any date the executive is the board's or the manager's, never both — a board elected after a manager takes its place`() {
        val manager = mandate("BM", "2024-03-01", "2026-03-01")
        val member = mandate("MB", "2026-05-10", "2028-05-10")
        val controller = mandate("CTL", "2024-03-01", "2027-03-01")
        whenever(store.ofEntrance(entrance)).thenReturn(listOf(manager, controller, member))
        assertThat(governance.of(entrance, day("2024-02-29")).executive).isNull()
        assertThat(governance.of(entrance, day("2026-05-09")).executive).describedAs("the manager acts past the term until a successor").isEqualTo(ExecutiveForm.MANAGER)
        assertThat(governance.of(entrance, day("2026-05-10")).executive).isEqualTo(ExecutiveForm.BOARD)
        // a firm delegated beside a board acts for it — the board stays the executive; alone, the firm is the manager
        val board = mandate("MB", "2024-03-01", "2026-03-01")
        val firm = mandate("PMC", "2025-01-01", "2029-03-01")
        whenever(store.ofEntrance(entrance)).thenReturn(listOf(firm))
        assertThat(governance.of(entrance, day("2025-06-01")).executive).isEqualTo(ExecutiveForm.MANAGER)
        // a record that held a board and a sole manager on one day is no governance the law knows: said, never resolved by a pick
        whenever(store.ofEntrance(entrance)).thenReturn(listOf(board, mandate("BM", "2024-03-01", "2026-03-01")))
        assertThatThrownBy { governance.of(entrance, day("2025-01-01")) }.isInstanceOf(IllegalStateException::class.java).hasMessageContaining("PM-GOV-002")
    }

    @Test
    fun `PM-GOV-002 no third body type is creatable — a mandate under any other office is refused, nothing stored or entered`() {
        for (third in listOf("GA", "GENERAL_ASSEMBLY", "EXECUTIVE", "AUDIT", "mb", " BM", "")) {
            assertThatThrownBy { administration.record(operator, entrance, RecordMandate(third, UUID.randomUUID(), day("2026-05-10"), day("2028-05-10"), "Протокол № 3")) }
                .describedAs(third).isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-GOV-002")
        }
        verify(store, never()).add(any(), any(), any(), any(), any(), any(), any(), any(), anyOrNull())
        verifyNoInteractions(acts)
    }

    @Test
    fun `PM-GOV-002 a board and a manager do not stand side by side — the recorder refuses either beside or behind the other`() {
        val from = day("2026-05-10")
        whenever(store.beginsNoEarlier(entrance, listOf("BM", "MB"), from)).thenReturn(true)
        assertThatThrownBy { administration.record(operator, entrance, RecordMandate("BM", UUID.randomUUID(), from, day("2028-05-10"), "Протокол № 3")) }.isInstanceOf(MandateOutOfOrder::class.java)
        whenever(store.beginsNoEarlier(entrance, listOf("BM"), from)).thenReturn(true)
        assertThatThrownBy { administration.record(operator, entrance, RecordMandate("MB", UUID.randomUUID(), from, day("2028-05-10"), "Протокол № 3")) }.isInstanceOf(MandateOutOfOrder::class.java)
        verify(store, never()).add(any(), any(), any(), any(), any(), any(), any(), any(), anyOrNull())
    }
}
