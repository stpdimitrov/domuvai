package zues.app.identity_org

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argThat
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Role
import zues.app.policy.RoleSource
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

private const val REFUSAL_ISSUER = "https://id.example.test/realms/domuvai"

/** Recording and reading refusals to serve with the real policy and administrators, the tables mocked (PM-GOV-009, PM-SEC-001, PM-SEC-004). */
class RefusalToServeTest {

    private val store: RefusalStore = mock()
    private val acts: MandateActLog = mock()
    private val entrance = UUID.randomUUID()
    private val manager = Asking(Login(REFUSAL_ISSUER, "manager"), UUID.randomUUID())
    private val owner = Asking(Login(REFUSAL_ISSUER, "owner"), UUID.randomUUID())
    private val operator = Asking(Login(REFUSAL_ISSUER, "operator"), null)
    private val inTheEntrance = RoleSource { who, at, _ ->
        when (who) { manager -> setOf(Held(Role.BM, at)); owner -> setOf(Held(Role.OWN, at, setOf(UUID.randomUUID()))); else -> emptySet() }
    }
    private val policy = Policy(listOf(inTheEntrance, Administrators(REFUSAL_ISSUER, "operator")))
    // 00:30 on 1 June in Sofia; still 31 May in UTC
    private val clock = Clock.fixed(Instant.parse("2026-05-31T21:30:00Z"), ZoneOffset.UTC)
    private val service = RefusalToServe(store, policy, acts, clock)
    private val ivan = UUID.randomUUID()
    private fun aRefusal(reason: String? = "LASTING_ILLNESS", on: LocalDate? = LocalDate.parse("2026-05-10")) = RecordRefusal(ivan, on, " Протокол № 3 ", reason)

    @Test
    fun `PM-GOV-009 declining a nomination requires a reason code — only a statutory ground is recorded, none or any other is refused naming the rule`() {
        for (ground in listOf("LASTING_ILLNESS", "PROLONGED_ABSENCE")) {
            val done = (service.record(operator, entrance, aRefusal(ground)) as MandateAnswer.Done).value
            assertThat(done.reason.name).isEqualTo(ground)
            assertThat(done.protocolRef).isEqualTo("Протокол № 3")
            verify(store).add(eq(entrance), argThat { refusalId == done.refusalId && partyId == ivan && reason.name == ground }, eq(operator.login))
        }
        for (none in listOf(null, "", "BUSY", "lasting_illness", "OTHER")) {
            assertThatThrownBy { service.record(operator, entrance, aRefusal(none)) }.describedAs("$none")
                .isInstanceOf(RefusalGroundUnlawful::class.java).hasMessageContaining("PM-GOV-009")
        }
        verify(store, org.mockito.kotlin.times(2)).add(any(), any(), anyOrNull())
    }

    @Test
    fun `PM-GOV-009 the day of a refusal is today in Sofia at the latest, and the party and protocol are required`() {
        assertThat(service.record(operator, entrance, aRefusal(on = LocalDate.parse("2026-06-01")))).isInstanceOf(MandateAnswer.Done::class.java)   // today in Sofia, still 31 May in UTC
        assertThatThrownBy { service.record(operator, entrance, aRefusal(on = LocalDate.parse("2026-06-02"))) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { service.record(operator, entrance, aRefusal(on = null)) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { service.record(operator, entrance, aRefusal().copy(partyId = null)) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { service.record(operator, entrance, aRefusal().copy(protocolRef = " ")) }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `PM-SEC-001 only the administrator records a refusal — anybody else is refused before the ground is looked at, a signed-in attempt on the record`() {
        for (who in listOf(manager, owner, Asking(null, null))) {
            assertThat(service.record(who, entrance, RecordRefusal(reason = "BUSY"))).isEqualTo(MandateAnswer.Refused("PM-SEC-001"))
        }
        verifyNoInteractions(store)
        verify(acts).record(argThat { act == "RECORD_REFUSED" && by == manager.login && entranceId == entrance })
        verify(acts).record(argThat { act == "RECORD_REFUSED" && by == owner.login })
        verify(acts, never()).record(argThat { by == null })
    }

    @Test
    fun `PM-GOV-009 the refusals are read by whoever reads the mandates — the manager and the administrator, not an owner`() {
        val one = BoardServiceRefusal(UUID.randomUUID(), ivan, LocalDate.parse("2026-05-10"), "Протокол № 3", RefusalGround.PROLONGED_ABSENCE, Instant.EPOCH)
        whenever(store.ofEntrance(entrance)).thenReturn(listOf(one))
        assertThat(service.read(manager, entrance)).isEqualTo(MandateAnswer.Done(listOf(one)))
        assertThat(service.read(operator, entrance)).isEqualTo(MandateAnswer.Done(listOf(one)))
        assertThat(service.read(owner, entrance)).isInstanceOf(MandateAnswer.Refused::class.java)
    }
}
