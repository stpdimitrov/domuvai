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
import org.mockito.kotlin.whenever
import zues.app.policy.Asking
import zues.app.policy.Login
import zues.app.policy.Policy
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

private const val DPA_ISSUER = "https://id.example.test/realms/domuvai"

/** The firm's data agreement on its onboarding checklist (PM-SEC-006). */
class DataAgreementTest {

    private fun day(iso: String) = LocalDate.parse(iso)
    private val firm = UUID.randomUUID()
    private val document = UUID.randomUUID()
    private fun agreement(role: DataRole?, doc: UUID?, at: String = "2026-03-10T08:00:00Z") = DataAgreement(UUID.randomUUID(), firm, role, doc, Instant.parse(at))

    @Test
    fun `PM-SEC-006 onboarding checklist includes the data agreement, open until both the role and the agreement are present`() {
        assertThat(dataAgreementItem(null).let { Triple(it.item, it.open, it.missing) })
            .isEqualTo(Triple(DATA_AGREEMENT_ITEM, true, listOf(OnboardingGap.DATA_ROLE, OnboardingGap.AGREEMENT)))
        assertThat(dataAgreementItem(agreement(DataRole.PROCESSOR, null)).missing).containsExactly(OnboardingGap.AGREEMENT)
        assertThat(dataAgreementItem(agreement(null, document)).missing).containsExactly(OnboardingGap.DATA_ROLE)
        val done = dataAgreementItem(agreement(DataRole.CONTROLLER, document))
        assertThat(done.open).isFalse()
        assertThat(done.missing).isEmpty()
        assertThat(done.rule).isEqualTo("PM-SEC-006")
    }

    // --- recording and reading, with the real policy and administrators, the tables mocked ---

    private val store: DataAgreementStore = mock()
    private val mandates: MandateStore = mock()
    private val acts: MandateActLog = mock()
    private val entrance = UUID.randomUUID()
    private val operator = Asking(Login(DPA_ISSUER, "operator"), null)
    private val stranger = Asking(Login(DPA_ISSUER, "stranger"), null)
    private val policy = Policy(listOf(Administrators(DPA_ISSUER, "operator")))
    private val clock = Clock.fixed(Instant.parse("2026-03-31T21:30:00Z"), ZoneOffset.UTC)   // 1 April in Sofia
    private val service = DataAgreements(store, mandates, policy, acts, clock, Deployment.PROFESSIONAL)
    private val firms = Mandate(firm, entrance, "PMC", null, day("2026-01-01"), day("2027-01-01"), null)

    @Test
    fun `PM-SEC-006 the administrator records the data role and agreement on the firm's mandate only, anybody else is refused on the record`() {
        val managers = Mandate(UUID.randomUUID(), entrance, "BM", UUID.randomUUID(), day("2026-01-01"), day("2027-01-01"), null)
        whenever(mandates.ofEntrance(entrance)).thenReturn(listOf(firms, managers))
        val done = (service.record(operator, entrance, firm, RecordDataAgreement(DataRole.PROCESSOR, document)) as MandateAnswer.Done).value
        assertThat(done.role).isEqualTo(DataRole.PROCESSOR)
        verify(store).add(eq(entrance), eq(done), eq(operator.login))
        assertThat(service.record(stranger, entrance, firm, RecordDataAgreement(DataRole.PROCESSOR, document))).isInstanceOf(MandateAnswer.Refused::class.java)
        verify(acts).record(argThat { act == "RECORD_REFUSED" && by == stranger.login })
        assertThatThrownBy { service.record(operator, entrance, managers.id, RecordDataAgreement(DataRole.PROCESSOR, document)) }.isInstanceOf(NotTheFirmsMandate::class.java)
        assertThatThrownBy { service.record(operator, entrance, firm, RecordDataAgreement()) }.isInstanceOf(IllegalArgumentException::class.java)
        verify(store, never()).add(any(), argThat { mandateId == managers.id }, anyOrNull())
        val selfManaged = DataAgreements(store, mandates, policy, acts, clock, Deployment.SELF_MANAGED)
        assertThatThrownBy { selfManaged.record(operator, entrance, firm, RecordDataAgreement(DataRole.PROCESSOR, document)) }.isInstanceOf(NotInThisDeployment::class.java)
    }

    @Test
    fun `PM-SEC-006 the checklist reads the last record made by the day asked, and has no items without a firm in force`() {
        whenever(mandates.ofEntrance(entrance)).thenReturn(listOf(firms))
        val roleOnly = agreement(DataRole.PROCESSOR, null, "2026-03-10T08:00:00Z")
        val both = agreement(DataRole.PROCESSOR, document, "2026-03-19T22:30:00Z")   // 20 March in Sofia
        whenever(store.ofMandate(entrance, firm)).thenReturn(listOf(roleOnly, both))
        fun on(d: String) = (service.onboarding(operator, entrance, day(d)) as MandateAnswer.Done).value
        assertThat(on("2026-03-19").items.single().missing).containsExactly(OnboardingGap.AGREEMENT)
        assertThat(on("2026-03-20").items.single().open).isFalse()
        assertThat(on("2026-03-01").items.single().missing).containsExactly(OnboardingGap.DATA_ROLE, OnboardingGap.AGREEMENT)
        assertThat(on("2027-02-01").let { it.mandateId to it.items }).isEqualTo(null to emptyList<OnboardingItem>())
        assertThat(service.onboarding(stranger, entrance, null)).isInstanceOf(MandateAnswer.Refused::class.java)
    }

    @Test
    fun `PM-SEC-006 the processing agreement is on file only with the role and the agreement both recorded by that day, and never without a firm`() {
        whenever(mandates.ofEntrance(entrance)).thenReturn(listOf(firms))
        whenever(store.ofMandate(entrance, firm)).thenReturn(listOf(agreement(DataRole.PROCESSOR, null), agreement(DataRole.PROCESSOR, document, "2026-03-19T22:30:00Z")))
        assertThat(listOf("2026-03-19", "2026-03-20", "2027-02-01").map { service.onFile(entrance, day(it)) }).containsExactly(false, true, false)
        assertThat(DataAgreements(store, mandates, policy, acts, clock, Deployment.SELF_MANAGED).onFile(entrance, day("2026-03-20"))).isFalse()
    }
}
