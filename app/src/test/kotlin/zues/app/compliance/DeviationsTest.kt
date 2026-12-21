package zues.app.compliance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Policy
import zues.app.policy.Role
import zues.app.policy.RoleSource
import zues.kernel.PreconditionOutcome
import zues.kernel.checkPrecondition
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** Deviations kept and read with the real policy, the table mocked — no Spring, no database (PM-SYS-006, PM-SEC-004, PM-GOV-008). */
class DeviationsTest {

    private val entrance = UUID.randomUUID()
    private val manager = UUID.randomUUID()
    private val at = Instant.parse("2026-12-05T10:00:00Z")
    private val repository = mock<DeviationRepository>()
    private val aggregates = mock<JdbcAggregateTemplate>()
    private val roles = mutableMapOf<UUID, Role>()
    private val admin = UUID.randomUUID()
    private val policy = Policy(listOf(object : RoleSource {
        override fun held(who: Asking, entranceId: UUID, asAt: LocalDate) = roles[who.party]?.let { setOf(Held(it, entranceId)) }.orEmpty()
        override fun administers(who: Asking, asAt: LocalDate) = who.party == admin
    }))
    private val transactions = TransactionTemplate(mock<PlatformTransactionManager>())
    private val deviations = Deviations(repository, aggregates, policy, Clock.fixed(at, ZoneOffset.UTC), transactions)

    private fun deviation(by: String = manager.toString(), reason: String = "the notice went up a day late; the owners agreed to sit") =
        checkPrecondition("notice posted 7 days before", met = false, PreconditionOutcome.Deviation("notice posted 7 days before", reason, by, at))
            as PreconditionOutcome.Deviation

    private fun taken(id: UUID = UUID.randomUUID(), module: String = "assembly", act: String = "convene", d: PreconditionOutcome.Deviation = deviation()) =
        DeviationTaken(id, entrance, module, act, UUID.randomUUID(), d)

    @Test
    fun `PM-SYS-006 a deviation reaches compliance only with the act it let through and the party who recorded it`() {
        assertThat(taken().recordedBy).isEqualTo(manager)
        assertThatThrownBy { taken(module = " ") }.hasMessageContaining("module").hasMessageContaining("PM-SYS-006")
        assertThatThrownBy { taken(act = "") }.hasMessageContaining("act").hasMessageContaining("PM-SYS-006")
        assertThatThrownBy { taken(act = "a".repeat(DeviationTaken.NAME_MAX + 1)) }.hasMessageContaining("act")
        assertThatThrownBy { taken(d = deviation(by = "Мария Иванова")) }.hasMessageContaining("recorded by a party")
        assertThatThrownBy { taken(d = deviation(reason = "a".repeat(DeviationTaken.REASON_MAX + 1))) }.hasMessageContaining("reason")
        taken(act = "a".repeat(DeviationTaken.NAME_MAX), d = deviation(reason = "a".repeat(DeviationTaken.REASON_MAX)))
    }

    @Test
    fun `PM-SYS-006 PM-SEC-004 a published deviation is kept once, with its act, however often it is delivered`() {
        val event = taken()
        whenever(repository.existsById(event.deviationId)).thenReturn(false)
        deviations.on(event)
        verify(aggregates).insert(DeviationView(
            event.deviationId, entrance, "assembly", "convene", event.actId, "notice posted 7 days before",
            "the notice went up a day late; the owners agreed to sit", manager, at,
        ))

        val again = mock<JdbcAggregateTemplate>()
        whenever(repository.existsById(event.deviationId)).thenReturn(true)
        Deviations(repository, again, policy, Clock.fixed(at, ZoneOffset.UTC), transactions).on(event)
        verify(again, never()).insert(any<DeviationView>())
    }

    @Test
    fun `PM-GOV-008 the manager, the board and the controller read an entrance's deviations, and an owner, a user and the administrator are refused`() {
        val kept = listOf(DeviationView(UUID.randomUUID(), entrance, "assembly", "convene", UUID.randomUUID(), "p", "r", manager, at))
        whenever(repository.findByEntranceIdOrderByRecordedAtAscIdAsc(entrance)).thenReturn(kept)
        for (role in listOf(Role.BM, Role.MB, Role.CTL)) {
            val reader = UUID.randomUUID().also { roles[it] = role }
            assertThat(deviations.of(entrance, Asking(null, reader))).isEqualTo(kept)
        }
        for (role in Role.entries - setOf(Role.BM, Role.MB, Role.CTL)) {
            val other = UUID.randomUUID().also { roles[it] = role }
            assertThatThrownBy { deviations.of(entrance, Asking(null, other)) }.isInstanceOf(DeviationsForbidden::class.java)
                .extracting("ruleId").isEqualTo("PM-SYS-006")
        }
        assertThatThrownBy { deviations.of(entrance, Asking(null, admin)) }.isInstanceOf(DeviationsForbidden::class.java)
        assertThatThrownBy { deviations.of(entrance, Asking(null, null)) }.isInstanceOf(DeviationsForbidden::class.java)
    }
}
