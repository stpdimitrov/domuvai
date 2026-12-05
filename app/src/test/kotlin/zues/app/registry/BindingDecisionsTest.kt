package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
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

/** The binding-decisions read with the real policy and titles as roles, the assembly's port mocked (PM-ORG-012, PM-SEC-001). */
class BindingDecisionsTest {

    private val entrance = UUID.randomUUID()
    // 00:30 on 1 March in Sofia, still 28 February in UTC: the title's first day is Sofia's
    private val now = Instant.parse("2026-02-28T22:30:00Z")
    private val transferredOn = LocalDate.of(2026, 3, 1)
    private val titles = mutableMapOf<UUID, Pair<Role, LocalDate>>()
    private val policy = Policy(listOf(RoleSource { who, entranceId, asAt ->
        titles[who.party]?.takeIf { entranceId == entrance && !asAt.isBefore(it.second) }?.let { setOf(Held(it.first, entranceId)) }.orEmpty()
    }))
    private val port = mock<BindingDecisions>()
    private val read = BindingDecisionsRead(port, policy, Clock.fixed(now, ZoneOffset.UTC))

    private fun decision(on: String, inForce: Boolean) =
        BindingDecision(UUID.randomUUID(), LocalDate.parse(on), "decided on $on", DecisionSource.SITTING, adopted = true, inForce = inForce)

    @Test
    fun `PM-ORG-012 a new owner reads the entrance's whole decision history from the day the title transfers, oldest first, in force marked`() {
        val newOwner = UUID.randomUUID().also { titles[it] = Role.OWN to transferredOn }
        val older = decision("2019-05-10", inForce = true)
        val annulled = decision("2023-01-20", inForce = false)
        val latest = decision("2025-11-02", inForce = true)
        whenever(port.of(entrance)).thenReturn(listOf(latest, older, annulled))

        assertThat(read.of(entrance, Asking(null, newOwner))).containsExactly(older, annulled, latest)
    }

    @Test
    fun `PM-ORG-012 PM-SEC-001 those who read the entrance's assemblies read it, and nobody else — refused before anything is read`() {
        whenever(port.of(entrance)).thenReturn(emptyList())
        for (role in listOf(Role.OWN, Role.USR, Role.BM, Role.MB, Role.CTL, Role.CSH)) {
            val reader = UUID.randomUUID().also { titles[it] = role to transferredOn }
            assertThat(read.of(entrance, Asking(null, reader))).isEmpty()
        }
        val refusedPort = mock<BindingDecisions>()
        val refusing = BindingDecisionsRead(refusedPort, policy, Clock.fixed(now, ZoneOffset.UTC))
        val tomorrowsOwner = UUID.randomUUID().also { titles[it] = Role.OWN to transferredOn.plusDays(1) }
        val others = (Role.entries - setOf(Role.OWN, Role.USR, Role.BM, Role.MB, Role.CTL, Role.CSH)).map { role -> UUID.randomUUID().also { titles[it] = role to transferredOn } }
        for (party in others + tomorrowsOwner + UUID.randomUUID()) {
            assertThatThrownBy { refusing.of(entrance, Asking(null, party)) }.isInstanceOf(BindingDecisionsForbidden::class.java)
                .extracting("ruleId").isEqualTo("PM-ORG-012")
        }
        verifyNoInteractions(refusedPort)
    }
}
