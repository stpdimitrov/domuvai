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

private const val INS_ISSUER = "https://id.example.test/realms/domuvai"

/**
 * The firm's liability insurance (PM-PMC-003), judged with the law's own terms — 2 March 2026 is a Monday, so its
 * conclusion term ends Tuesday 17 March, and a policy concluded Tuesday 10 March is submitted by Tuesday 17 March.
 */
class PmInsuranceTest {

    private fun day(iso: String) = LocalDate.parse(iso)
    private val firm = UUID.randomUUID()
    private val received = day("2026-03-02")
    private fun policy(from: String, to: String, concluded: String, submitted: String?, supersedes: UUID? = null) =
        InsurancePolicy(UUID.randomUUID(), firm, "ЗК Пример", "ПО-1", day(from), day(to), day(concluded), submitted?.let(::day), supersedes, Instant.EPOCH)
    private fun standing(on: String, vararg records: InsurancePolicy, receivedOn: LocalDate? = received) = insuranceStandingOn(day(on), receivedOn, records.toList())

    @Test
    fun `PM-PMC-003 continuous cover concluded and submitted in time is COMPLIANT on every day`() {
        val first = policy("2026-03-10", "2027-03-09", "2026-03-10", "2026-03-17")
        val renewal = policy("2027-03-10", "2028-03-09", "2027-03-01", "2027-03-05")
        for (on in listOf("2026-03-05", "2026-03-17", "2026-12-31", "2027-03-09", "2027-03-10", "2028-03-09")) {
            assertThat(standing(on, first, renewal).breaches).describedAs(on).isEmpty()
            assertThat(standing(on, first, renewal).status).isEqualTo(InsuranceStatus.COMPLIANT)
        }
    }

    @Test
    fun `PM-PMC-003 a day between two policies is a GAP and sets the firm NON_COMPLIANT`() {
        val first = policy("2026-03-10", "2027-03-09", "2026-03-10", "2026-03-17")
        val late = policy("2027-03-12", "2028-03-11", "2027-03-01", "2027-03-05")
        assertThat(standing("2027-03-09", first, late).status).isEqualTo(InsuranceStatus.COMPLIANT)
        val gap = standing("2027-03-10", first, late)
        assertThat(gap.status).isEqualTo(InsuranceStatus.NON_COMPLIANT)
        assertThat(gap.breaches).containsExactly(InsuranceBreach.GAP)
        assertThat(standing("2027-03-12", first, late).status).isEqualTo(InsuranceStatus.COMPLIANT)
        assertThat(standing("2028-03-12", first, late).breaches).containsExactly(InsuranceBreach.GAP)   // nothing renewed after the last
        // cover counts from the day concluded, never back-dated before it
        val backDated = policy("2026-03-01", "2027-03-01", "2026-03-20", "2026-03-20")
        assertThat(standing("2026-03-18", backDated).breaches).contains(InsuranceBreach.GAP)
    }

    @Test
    fun `PM-PMC-003 no policy is a grace only until the conclusion term after the certificate has run`() {
        assertThat(standing("2026-03-17").status).isEqualTo(InsuranceStatus.COMPLIANT)            // the term's last day
        assertThat(standing("2026-03-18").breaches).containsExactly(InsuranceBreach.GAP, InsuranceBreach.LATE_CONCLUSION)
        assertThat(standing("2026-03-05", receivedOn = null).breaches).containsExactly(InsuranceBreach.GAP)   // no day of receipt: no grace
    }

    @Test
    fun `PM-PMC-003 a policy concluded after the conclusion term is a LATE_CONCLUSION that stands`() {
        val late = policy("2026-03-18", "2027-03-17", "2026-03-18", "2026-03-18")
        assertThat(standing("2026-03-18", late).breaches).containsExactly(InsuranceBreach.LATE_CONCLUSION)
        assertThat(standing("2026-09-01", late).breaches).containsExactly(InsuranceBreach.LATE_CONCLUSION)
        val inTime = policy("2026-03-17", "2027-03-16", "2026-03-17", "2026-03-17")
        assertThat(standing("2026-09-01", inTime).status).isEqualTo(InsuranceStatus.COMPLIANT)
    }

    @Test
    fun `PM-PMC-003 a policy submitted after the submission term is a LATE_SUBMISSION, unsubmitted too`() {
        val unsubmitted = policy("2026-03-10", "2027-03-09", "2026-03-10", null)
        assertThat(standing("2026-03-17", unsubmitted).status).isEqualTo(InsuranceStatus.COMPLIANT)   // the term's last day
        assertThat(standing("2026-03-18", unsubmitted).breaches).containsExactly(InsuranceBreach.LATE_SUBMISSION)
        val lateSubmitted = policy("2026-03-10", "2027-03-09", "2026-03-10", "2026-03-18")
        assertThat(standing("2026-06-01", lateSubmitted).breaches).containsExactly(InsuranceBreach.LATE_SUBMISSION)
        // a correction recording the day it was submitted supersedes the record without one
        val corrected = policy("2026-03-10", "2027-03-09", "2026-03-10", "2026-03-16", supersedes = unsubmitted.policyId)
        val now = standing("2026-06-01", unsubmitted, corrected)
        assertThat(now.status).isEqualTo(InsuranceStatus.COMPLIANT)
        assertThat(now.policies).containsExactly(corrected)
    }

    // --- recording, with the real policy and administrators, the tables mocked ---

    private val store: PmInsuranceStore = mock()
    private val mandates: MandateStore = mock()
    private val acts: MandateActLog = mock()
    private val entrance = UUID.randomUUID()
    private val operator = Asking(Login(INS_ISSUER, "operator"), null)
    private val stranger = Asking(Login(INS_ISSUER, "stranger"), null)
    private val policy = Policy(listOf(Administrators(INS_ISSUER, "operator")))
    private val clock = Clock.fixed(Instant.parse("2026-03-31T21:30:00Z"), ZoneOffset.UTC)   // 1 April in Sofia
    private val service = PmInsurances(store, mandates, policy, acts, clock, Deployment.PROFESSIONAL)
    private val firms = Mandate(firm, entrance, "PMC", null, day("2026-01-01"), day("2027-01-01"), null)
    private val request = RecordPmInsurance("ЗК Пример", "ПО-1", day("2026-03-10"), day("2027-03-09"), day("2026-03-10"), day("2026-03-17"))

    @Test
    fun `PM-PMC-003 the administrator records a policy on the firm's mandate, anybody else is refused on the record`() {
        whenever(mandates.ofEntrance(entrance)).thenReturn(listOf(firms))
        val done = (service.record(operator, entrance, firm, request) as MandateAnswer.Done).value
        assertThat(done.concludedOn).isEqualTo(day("2026-03-10"))
        verify(store).add(eq(entrance), eq(done), eq(operator.login))
        assertThat(service.record(stranger, entrance, firm, request)).isInstanceOf(MandateAnswer.Refused::class.java)
        verify(acts).record(argThat { act == "RECORD_REFUSED" && by == stranger.login })
    }

    @Test
    fun `PM-PMC-003 only the firm's own mandate carries a policy, concluded not after today in Sofia`() {
        val managers = Mandate(UUID.randomUUID(), entrance, "BM", UUID.randomUUID(), day("2026-01-01"), day("2027-01-01"), null)
        whenever(mandates.ofEntrance(entrance)).thenReturn(listOf(firms, managers))
        assertThatThrownBy { service.record(operator, entrance, managers.id, request) }.isInstanceOf(NotTheFirmsMandate::class.java)
        service.record(operator, entrance, firm, request.copy(concludedOn = day("2026-04-01"), submittedOn = null))   // today in Sofia, UTC still 31 March
        assertThatThrownBy { service.record(operator, entrance, firm, request.copy(concludedOn = day("2026-04-02"), submittedOn = null)) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { service.record(operator, entrance, firm, request.copy(supersedes = UUID.randomUUID())) }.isInstanceOf(IllegalArgumentException::class.java)
        verify(store, never()).add(any(), argThat { mandateId == managers.id }, anyOrNull())
    }
}
