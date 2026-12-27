package zues.app.agent

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import zues.app.EntranceScope
import zues.app.agent.internal.ProcessingModeLog
import zues.app.agent.internal.ProviderAgreementStore
import zues.app.compliance.DataCategory
import zues.app.compliance.Register
import zues.app.identity_org.Deployment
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

/** The model provider's processing agreement, and the mode gate that reads it (PM-AI-013, PM-SEC-006, ADR-016 §2.9). */
class ProviderAgreementTest {

    private val entrance = UUID.randomUUID()
    private val clock = Clock.fixed(Instant.parse("2026-12-26T23:30:00Z"), ZoneOffset.UTC)   // still the 26th in UTC, the 27th in Sofia
    private val today = LocalDate.parse("2026-12-27")
    private val iss = "https://id.example.test/realms/domuvai"
    private val manager = Asking(Login(iss, "manager"), UUID.randomUUID())
    private val resident = Asking(Login(iss, "resident"), UUID.randomUUID())
    private val admin = Asking(Login(iss, "operator"), null)

    /** The manager holds BM and the resident OWN in the entrance; the operator administers the deployment. */
    private val policy = Policy(listOf(object : RoleSource {
        override fun held(who: Asking, entranceId: UUID, asAt: LocalDate): Set<Held> = when (who) {
            manager -> setOf(Held(Role.BM, entranceId))
            resident -> setOf(Held(Role.OWN, entranceId))
            else -> emptySet()
        }
        override fun administers(who: Asking, asAt: LocalDate) = who == admin
    }))

    private fun agreement(provider: String = "test", from: String = "2026-01-01", to: String? = null, locality: Locality = Locality.EXTERNAL_EU) =
        ProviderAgreement(UUID.randomUUID(), provider, locality, "DPA-$provider", "b".repeat(64), LocalDate.parse(from), to?.let(LocalDate::parse), iss, "operator", Instant.EPOCH)

    private val log: ProcessingModeLog = mock()
    private fun modes(providers: List<ProviderAgreement>, deployment: Deployment, firmAgreement: Boolean = false) =
        ProcessingModes(log, { _, _ -> firmAgreement }, { on -> inForceOn(providers, on) }, deployment, policy, clock)

    @Test
    fun `PM-AI-013 an external mode needs a provider agreement in force on the legal date`() {
        whenever(log.record(any(), any(), any(), any(), any(), any())).thenReturn(UUID.randomUUID())
        // none at all, one from tomorrow, one that ended on Sofia's today (exclusive) though the UTC date is still the 26th, one LOCAL only
        for (none in listOf(emptyList(), listOf(agreement(from = "2026-12-28")), listOf(agreement(to = "2026-12-27")), listOf(agreement(locality = Locality.LOCAL)))) {
            val refused = runCatching { modes(none, Deployment.SELF_MANAGED).record(manager, entrance, ProcessingMode.EXTERNAL_EU, "доставчик в ЕС") }.exceptionOrNull()
            assertThat(refused).describedAs("$none").isInstanceOf(ProcessingModeRefused::class.java)
            assertThat((refused as ProcessingModeRefused).ruleId).isEqualTo("PM-AI-013")
            whenever(log.recorded(entrance, today)).thenReturn(ProcessingMode.EXTERNAL_EU)
            assertThat(modes(none, Deployment.SELF_MANAGED).inForce(entrance, today)).describedAs("$none").isEqualTo(ProcessingMode.OFF)
        }
        verify(log, never()).record(any(), any(), any(), any(), any(), any())
        // the day it begins, it is in force; the day before, it is not
        val tomorrow = listOf(agreement(from = "2026-12-28"))
        whenever(log.recorded(entrance, today.plusDays(1))).thenReturn(ProcessingMode.EXTERNAL_EU)
        assertThat(modes(tomorrow, Deployment.SELF_MANAGED).inForce(entrance, today.plusDays(1))).isEqualTo(ProcessingMode.EXTERNAL_EU)
        assertThat(modes(tomorrow, Deployment.SELF_MANAGED).inForce(entrance, today)).isEqualTo(ProcessingMode.OFF)
    }

    @Test
    fun `PM-AI-013 a self-managed entrance can be EXTERNAL_EU with a provider agreement - a professional one also needs the firm's`() {
        whenever(log.record(any(), any(), any(), any(), any(), any())).thenReturn(UUID.randomUUID())
        val inForce = listOf(agreement())
        val done = modes(inForce, Deployment.SELF_MANAGED).record(manager, entrance, ProcessingMode.EXTERNAL_EU, "доставчик в ЕС")
        assertThat(done.mode to done.inForceFrom).isEqualTo(ProcessingMode.EXTERNAL_EU to today)
        whenever(log.recorded(entrance, today)).thenReturn(ProcessingMode.EXTERNAL_EU)
        assertThat(modes(inForce, Deployment.SELF_MANAGED).inForce(entrance, today)).isEqualTo(ProcessingMode.EXTERNAL_EU)
        // PROFESSIONAL: the firm–condominium agreement of PM-SEC-006 too
        assertThatThrownBy { modes(inForce, Deployment.PROFESSIONAL).record(manager, entrance, ProcessingMode.EXTERNAL_EU, "доставчик в ЕС") }
            .isInstanceOfSatisfying(ProcessingModeRefused::class.java) { assertThat(it.ruleId).isEqualTo("PM-SEC-006") }
        assertThat(modes(inForce, Deployment.PROFESSIONAL).inForce(entrance, today)).isEqualTo(ProcessingMode.OFF)
        assertThat(modes(inForce, Deployment.PROFESSIONAL, firmAgreement = true).inForce(entrance, today)).isEqualTo(ProcessingMode.EXTERNAL_EU)
    }

    @Test
    fun `PM-AI-013 a resident cannot record or read a mode, and only the administrator records a provider agreement`() {
        assertThatThrownBy { modes(listOf(agreement()), Deployment.SELF_MANAGED).record(resident, entrance, ProcessingMode.LOCAL_ONLY, "локален") }
            .isInstanceOfSatisfying(ProcessingModeRefused::class.java) { assertThat(it.notAllowed).isTrue() }
        assertThatThrownBy { modes(listOf(agreement()), Deployment.SELF_MANAGED).view(resident, entrance) }
            .isInstanceOfSatisfying(ProcessingModeRefused::class.java) { assertThat(it.notAllowed).isTrue() }
        verify(log, never()).record(any(), any(), any(), any(), any(), any())
        val store: ProviderAgreementStore = mock()
        val providers = ProviderAgreements(store, policy, clock)
        val what = RecordProviderAgreement("ЕС доставчик", Locality.EXTERNAL_EU, "DPA-2026-1", "c".repeat(64), today)
        for (who in listOf(manager, resident, Asking(null, null))) {
            assertThatThrownBy { providers.record(who, what) }.isInstanceOfSatisfying(ProviderAgreementRefused::class.java) { assertThat(it.notAllowed).isTrue() }
            assertThatThrownBy { providers.history(who) }.isInstanceOf(ProviderAgreementRefused::class.java)
        }
        verify(store, never()).add(any())
        val kept = providers.record(admin, what)
        verify(store).add(kept)
        assertThat(kept.recordedBySubject to kept.validFrom).isEqualTo("operator" to today)
        assertThatThrownBy { providers.record(admin, what.copy(documentHash = "not-a-hash")) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { providers.record(admin, what.copy(validTo = today.minusDays(1))) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThat(providers.record(admin, what.copy(validTo = today)).validTo).isEqualTo(today)   // ending on its first day: a withdrawal
    }

    @Test
    fun `PM-AI-013 a record dated before the provider's latest is refused, so an end recorded after a renewal always takes effect`() {
        val store: ProviderAgreementStore = mock()
        val renewal = agreement(provider = "ЕС доставчик", from = "2027-01-01")
        whenever(store.all()).thenReturn(listOf(agreement(provider = "ЕС доставчик", from = "2026-01-01"), renewal))
        val providers = ProviderAgreements(store, policy, clock)
        val end = RecordProviderAgreement("ЕС доставчик", Locality.EXTERNAL_EU, "DPA-ЕС доставчик", "b".repeat(64), LocalDate.parse("2026-01-01"), today)
        assertThatThrownBy { providers.record(admin, end) }
            .isInstanceOfSatisfying(ProviderAgreementRefused::class.java) { assertThat(it.notAllowed to it.ruleId).isEqualTo(false to "PM-AI-013") }
        verify(store, never()).add(any())
        // dated from the latest's own day, it is the later row of that day and ends the renewal
        val withdrawn = providers.record(admin, end.copy(validFrom = renewal.validFrom, validTo = renewal.validFrom))
        assertThat(inForceOn(listOf(renewal, withdrawn), LocalDate.parse("2027-01-01"))).isEmpty()
        // another provider's latest does not hold this one back
        providers.record(admin, end.copy(provider = "друг"))
    }

    @Test
    fun `PM-AI-013 a provider stands as its latest row from on or before the day - an ending row ends it, a later one is not yet`() {
        val first = agreement(from = "2026-01-01")
        val ended = first.copy(id = UUID.randomUUID(), validTo = LocalDate.parse("2026-06-01"))
        val renewed = agreement(from = "2026-09-01")
        val other = agreement(provider = "друг", from = "2026-03-01", to = "2026-04-01")
        val all = listOf(first, other, ended, renewed)
        assertThat(inForceOn(all, LocalDate.parse("2026-03-15"))).containsExactlyInAnyOrder(ended, other)
        assertThat(inForceOn(all, LocalDate.parse("2026-06-01"))).isEmpty()   // valid_to is exclusive
        assertThat(inForceOn(all, LocalDate.parse("2026-09-01"))).containsExactly(renewed)
        assertThat(inForceOn(all, LocalDate.parse("2025-12-31"))).isEmpty()
    }

    // ---- the dispatcher: a lapsed agreement stops the external port

    private class External(provider: String) : ModelPort {
        val sent = mutableListOf<String>()
        override val identity = ModelIdentity(provider, "m", "1")
        override val locality = Locality.EXTERNAL_EU
        override fun complete(prompt: String): String = prompt.also { sent += it }
    }

    private val source = UUID.randomUUID()
    private val handler = object : CapabilityHandler {
        override val capability = Capability.ANSWER_GROUNDED_QUESTION
        override fun handle(request: CapabilityRequest, call: AgentCall): Output? {
            call.retrieved(listOf(source))
            return Output.Answer(call.complete(request.input) ?: return null, Grounding(listOf(source), listOf("PM-AI-013")))
        }
    }

    private var before: EntranceScope? = null
    @BeforeEach fun scoped() { before = EntranceScope.enter(EntranceScope.of(entrance)) }
    @AfterEach fun unscoped() = EntranceScope.restore(before)

    @Test
    fun `PM-AI-013 a lapsed provider agreement stops the external port - a refusal, never a call`() {
        // the mode says EXTERNAL_EU (as if resolved before the lapse); the dispatcher reads the agreements itself, on Sofia's day
        // none; one that ended on Sofia's today; another provider's; the same provider's for a LOCAL model only; one withdrawn by a later row of its day
        val withdrawals = listOf(agreement(), agreement(from = "2026-01-01", to = "2026-01-01"))
        for (agreements in listOf(emptyList(), listOf(agreement(to = "2026-12-27")), listOf(agreement(provider = "друг")), listOf(agreement(locality = Locality.LOCAL)), withdrawals)) {
            val port = External("test")
            val asked = mutableListOf<LocalDate>()
            val done = CapabilityDispatcher(
                listOf(handler), { _, _, _ -> null }, clock, { _, _ -> UUID.randomUUID() }, { true }, { UUID.randomUUID() }, port, { it() },
                DemotionTest.SET, modes = { _, _ -> ProcessingMode.EXTERNAL_EU }, providers = { on -> asked += on; inForceOn(agreements, on) },
            ).dispatch(CapabilityRequest(Capability.ANSWER_GROUNDED_QUESTION, entrance, RequestingSubject(iss, "resident"), "въпрос"))
            assertThat(done).describedAs("$agreements").isEqualTo(Dispatched.Refused(CapabilityClass.AUTONOMOUS, listOf("PM-AI-013"), "refused by the processing mode", NOT_IN_RECORDS))
            assertThat(port.sent).isEmpty()
            assertThat(asked).containsOnly(today)
        }
    }

    @Test
    fun `PM-SEC-005 the provider agreement is in the records-of-processing register`() {
        assertThat(Register.TABLES.getValue(DataCategory.ACCESS_AUDIT)).contains("agent.provider_agreement")
    }
}
