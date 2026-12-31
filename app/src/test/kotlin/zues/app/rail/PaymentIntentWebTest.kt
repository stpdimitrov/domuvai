package zues.app.rail

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.dao.DuplicateKeyException
import org.springframework.http.MediaType
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import zues.app.UnitEntrance
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Role
import zues.app.policy.RoleSource
import zues.app.policy.WhoIsAsking
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** Who may initiate a payment, through the real policy and its matrix, with the roles a test source answers. */
@WebMvcTest(PaymentIntentController::class)
@Import(PaymentIntentAccess::class, Policy::class, PaymentIntentWebTest.Fixture::class)
class PaymentIntentWebTest {

    companion object {
        val entrance: UUID = UUID.randomUUID()
        val other: UUID = UUID.randomUUID()
        val unit: UUID = UUID.randomUUID()
        val neighbour: UUID = UUID.randomUUID()
        val elsewhere: UUID = UUID.randomUUID()
        /** Each asker's party, and the one role it holds in [entrance] — for [unit] where the role is a unit's. */
        val roles = mutableMapOf<UUID, Held>()
    }

    @TestConfiguration
    class Fixture {
        @Bean fun roles() = RoleSource { who, entranceId, _ -> setOfNotNull(roles[who.party]?.takeIf { it.entranceId == entranceId }) }
        @Bean fun units() = UnitEntrance { mapOf(unit to entrance, neighbour to entrance, elsewhere to other)[it] }
        @Bean fun clock(): Clock = Clock.fixed(Instant.parse("2026-12-31T10:00:00Z"), ZoneOffset.UTC)
    }

    @Autowired lateinit var mvc: MockMvc
    @MockitoBean lateinit var intents: PaymentIntents
    @MockitoBean lateinit var who: WhoIsAsking

    private fun asking(role: Role?, units: Set<UUID> = setOf(unit)): Asking {
        val party = UUID.randomUUID()
        role?.let { roles[party] = Held(it, entrance, units) }
        return Asking(Login("https://id.example.test", "s-$party"), party).also { whenever(who.of(anyOrNull())).thenReturn(it) }
    }

    private fun pay(to: UUID = unit, body: String = """{"amountMinor":4250}""", key: String = "k-1") =
        mvc.perform(post("/api/rail/entrances/$entrance/units/$to/payment-intents").header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(body))

    @BeforeEach
    fun answer() {
        whenever(intents.initiate(any(), any(), any(), any(), any())).thenAnswer {
            Initiated(IntentInitiated(UUID.randomUUID(), it.getArgument(0), it.getArgument(1), it.getArgument(2), "5678", "sandbox", "a".repeat(64)), created = true)
        }
    }

    @Test
    fun `PM-SEC-001 an owner, a user and an occupant of the unit initiate its payment, recorded as the login that asked`() {
        listOf(Role.OWN, Role.USR, Role.OCC).forEach { role ->
            val asker = asking(role)
            pay().andExpect(status().isCreated).andExpect(jsonPath("$.amountMinor").value(4250)).andExpect(jsonPath("$.provider").value("sandbox"))
            verify(intents).initiate(eq(entrance), eq(unit), eq(4250L), eq("k-1"), eq(asker.login!!))
        }
    }

    @Test
    fun `PM-SEC-002 an owner may not initiate a payment of a unit not their own, and nothing is initiated`() {
        asking(Role.OWN, setOf(neighbour))
        pay().andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value(Action.INITIATE_PAYMENT.governedBy))
        listOf(Role.BM, Role.MB, Role.CTL, Role.CSH, Role.PMC_STAFF, null).forEach { role ->
            asking(role)
            pay().andExpect(status().isForbidden)
        }
        verify(intents, never()).initiate(any(), any(), any(), any(), any())
    }

    @Test
    fun `PM-AI-008 nothing in the matrix initiates a payment but the unit's own people - no office, no staff, no agent line - and nobody signed in is refused`() {
        assertThatOnly(Policy.MATRIX.filter { it.action == Action.INITIATE_PAYMENT }.map { it.role to it.ownUnitOnly })
        whenever(who.of(anyOrNull())).thenReturn(Asking(null, null))   // nobody signed in
        pay().andExpect(status().isForbidden)
        verify(intents, never()).initiate(any(), any(), any(), any(), any())
    }

    private fun assertThatOnly(lines: List<Pair<Role, Boolean>>) =
        org.assertj.core.api.Assertions.assertThat(lines).containsExactlyInAnyOrder(Role.OWN to true, Role.USR to true, Role.OCC to true)

    @Test
    fun `PM-PMC-007 a unit of another entrance is decided on this entrance alone, and refused`() {
        asking(Role.OWN, setOf(elsewhere))
        pay(to = elsewhere).andExpect(status().isForbidden)
        verify(intents, never()).initiate(any(), any(), any(), any(), any())
    }

    @Test
    fun `PM-FEE-016 an amount with a fraction, as text, or missing is refused, never rounded`() {
        asking(Role.OWN)
        listOf("""{"amountMinor":42.5}""", """{"amountMinor":4.25e3}""", """{"amountMinor":"4250"}""", "{}").forEach { body ->
            pay(body = body).andExpect(status().isBadRequest)
        }
        verify(intents, never()).initiate(any(), any(), any(), any(), any())
    }

    @Test
    fun `PM-SEC-002 a key used for a different intent or by another person is a 409, never someone else's intent`() {
        asking(Role.OWN)
        whenever(intents.initiate(any(), any(), any(), any(), any())).thenThrow(IdempotencyKeyReused())
        pay().andExpect(status().isConflict)
    }

    @Test
    fun `PM-SEC-001 a replay of the same intent by its asker is a 201 with the intent already recorded`() {
        asking(Role.OWN)
        val kept = IntentInitiated(UUID.randomUUID(), entrance, unit, 4250, "5678", "sandbox", "a".repeat(64))
        whenever(intents.initiate(any(), any(), any(), any(), any())).thenReturn(Initiated(kept, created = false))
        pay().andExpect(status().isCreated).andExpect(jsonPath("$.intentId").value(kept.intentId.toString()))
    }

    @Test
    fun `PM-SEC-001 a concurrent request with the key that won the race is answered with its intent, or a 409 when none matches`() {
        val asker = asking(Role.OWN)
        val kept = IntentInitiated(UUID.randomUUID(), entrance, unit, 4250, "5678", "sandbox", "a".repeat(64))
        whenever(intents.initiate(any(), any(), any(), any(), any())).thenThrow(DuplicateKeyException("payment_intent_key_once"))
        whenever(intents.replayed(entrance, unit, 4250L, "k-1", asker.login!!)).thenReturn(kept)
        pay().andExpect(status().isCreated).andExpect(jsonPath("$.intentId").value(kept.intentId.toString()))
        whenever(intents.replayed(entrance, unit, 4250L, "k-1", asker.login!!)).thenReturn(null)
        pay().andExpect(status().isConflict)
    }

    @Test
    fun `PM-PMC-007 a missing Idempotency-Key or a malformed unit id is a 400 of the same shape, and nothing is initiated`() {
        asking(Role.OWN)
        mvc.perform(post("/api/rail/entrances/$entrance/units/$unit/payment-intents").contentType(MediaType.APPLICATION_JSON).content("""{"amountMinor":1}"""))
            .andExpect(status().isBadRequest).andExpect(jsonPath("$.error").exists())
        mvc.perform(post("/api/rail/entrances/$entrance/units/not-a-uuid/payment-intents").header("Idempotency-Key", "k").contentType(MediaType.APPLICATION_JSON).content("""{"amountMinor":1}"""))
            .andExpect(status().isBadRequest).andExpect(jsonPath("$.error").exists())
        verify(intents, never()).initiate(any(), any(), any(), any(), any())
    }
}
