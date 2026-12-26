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
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import org.springframework.context.ApplicationEventPublisher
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

    private val late = PaperworkPrecondition.LATE_UPLOAD.code

    private fun deviation(by: String = manager.toString(), reason: String = "the minutes went up a day late", precondition: String = late) =
        checkPrecondition(precondition, met = false, PreconditionOutcome.Deviation(precondition, reason, by, at)) as PreconditionOutcome.Deviation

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
    fun `PM-SYS-006 a paperwork deviation is accepted and published with its basis, basis hash, law and engine versions`() {
        val events = mock<ApplicationEventPublisher>()
        for (paperwork in PaperworkPrecondition.entries) {
            val actId = UUID.randomUUID()
            val taken = DeviationGate(events).take(entrance, "maintenance", "close-work-order", actId, deviation(precondition = paperwork.code))
            verify(events).publishEvent(taken)
            assertThat(taken.deviation.precondition).isEqualTo(paperwork.code)
            assertThat(taken.basis).contains(paperwork.code, "maintenance", "close-work-order", actId.toString(), "the minutes went up a day late", "PM-SYS-006")
            assertThat(taken.basisHash).isEqualTo(ComplianceSweep.sha256(taken.basis)).matches("[0-9a-f]{64}")
            assertThat(taken.lawVersion).isEqualTo(CATALOGUE_VERSION)
            assertThat(taken.engineVersion).isEqualTo(ENGINE_VERSION)
        }
        assertThatThrownBy { taken().copy(basis = "something else") }.hasMessageContaining("basis hash").hasMessageContaining("PM-SYS-006")
    }

    @Test
    fun `PM-SYS-006 a notice, quorum or majority deviation is refused, names the rule, and nothing is published`() {
        val events = mock<ApplicationEventPublisher>()
        for (precondition in listOf("notice", "notice posted 7 days before", "quorum", "majority", "LATE_UPLOAD", "late-upload ")) {
            assertThatThrownBy { DeviationGate(events).take(entrance, "assembly", "convene", UUID.randomUUID(), deviation(precondition = precondition)) }
                .isInstanceOf(DeviationRefused::class.java).hasMessageContaining("PM-SYS-006").hasMessageContaining("never notice, quorum or majority")
            assertThatThrownBy { taken(d = deviation(precondition = precondition)) }.isInstanceOf(DeviationRefused::class.java)
        }
        verify(events, never()).publishEvent(any<Any>())
    }

    @Test
    fun `PM-SYS-006 PM-SEC-004 a published deviation is kept once, with its act, however often it is delivered`() {
        val event = taken()
        whenever(repository.existsById(event.deviationId)).thenReturn(false)
        deviations.on(event)
        verify(aggregates).insert(DeviationView(
            event.deviationId, entrance, "assembly", "convene", event.actId, late, "the minutes went up a day late", manager, at,
            event.basis, event.basisHash, CATALOGUE_VERSION, ENGINE_VERSION,
        ))

        val again = mock<JdbcAggregateTemplate>()
        whenever(repository.existsById(event.deviationId)).thenReturn(true)
        Deviations(repository, again, policy, Clock.fixed(at, ZoneOffset.UTC), transactions).on(event)
        verify(again, never()).insert(any<DeviationView>())
    }

    @Test
    fun `PM-GOV-008 the manager, the board and the controller read an entrance's deviations, and an owner, a user and the administrator are refused`() {
        val kept = listOf(DeviationView(UUID.randomUUID(), entrance, "assembly", "convene", UUID.randomUUID(), late, "r", manager, at, "b", "0".repeat(64), "1.9", "0"))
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
