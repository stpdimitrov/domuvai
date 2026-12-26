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

private const val PM_ISSUER = "https://id.example.test/realms/domuvai"

/** The firm's register entry, recorded and read with the real policy and administrators, the tables mocked (PM-PMC-001). */
class PmRegistrationTest {

    private val entries: PmRegistrationStore = mock()
    private val mandates: MandateStore = mock()
    private val acts: MandateActLog = mock()
    private val entrance = UUID.randomUUID()
    private val manager = Asking(Login(PM_ISSUER, "manager"), UUID.randomUUID())
    private val owner = Asking(Login(PM_ISSUER, "owner"), UUID.randomUUID())
    private val operator = Asking(Login(PM_ISSUER, "operator"), null)
    private val inTheEntrance = RoleSource { who, at, _ ->
        when (who) { manager -> setOf(Held(Role.BM, at)); owner -> setOf(Held(Role.OWN, at, setOf(UUID.randomUUID()))); else -> emptySet() }
    }
    private val policy = Policy(listOf(inTheEntrance, Administrators(PM_ISSUER, "operator")))
    // 00:30 on 1 June 2026 in Sofia; still 31 May in UTC
    private val clock = Clock.fixed(Instant.parse("2026-05-31T21:30:00Z"), ZoneOffset.UTC)
    private val insurances: PmInsuranceStore = mock()
    private val service = PmRegistrations(entries, mandates, policy, acts, clock, "", Deployment.PROFESSIONAL, insurances, mock())
    private fun day(iso: String) = LocalDate.parse(iso)

    private val firms = Mandate(UUID.randomUUID(), entrance, "PMC", null, day("2026-01-01"), day("2027-01-01"), null)
    private val managers = Mandate(UUID.randomUUID(), entrance, "BM", UUID.randomUUID(), day("2025-01-01"), day("2027-01-01"), null)
    private fun entry(until: String, recorded: String = "2026-01-05T10:00:00Z") =
        PmRegistrationEntry(UUID.randomUUID(), firms.id, "131234567", "ПУ-0042", day(until), Instant.parse(recorded))
    private fun read(on: LocalDate? = null) = (service.read(operator, entrance, on) as MandateAnswer.Done).value

    @Test
    fun `PM-PMC-001 a firm's register entry is VALID up to and including its last day`() {
        whenever(mandates.ofEntrance(entrance)).thenReturn(listOf(firms))
        val certificate = entry("2026-06-01")
        whenever(entries.latest(entrance, firms.id)).thenReturn(certificate)
        val today = read()
        assertThat(today.on).isEqualTo(day("2026-06-01"))                                    // the legal date in Sofia, not the UTC one
        assertThat(today.pmRegistration).isEqualTo(PmRegistrationStatus.VALID)
        assertThat(today.mandateId).isEqualTo(firms.id)
        assertThat(today.entry).isEqualTo(certificate)
    }

    @Test
    fun `PM-PMC-001 a company profile is EXPIRED from the day after valid-until — the blocking banner's signal`() {
        whenever(mandates.ofEntrance(entrance)).thenReturn(listOf(firms))
        whenever(entries.latest(entrance, firms.id)).thenReturn(entry("2026-05-31"))
        // 31 May in UTC, already 1 June in Sofia: the day after the last valid day
        assertThat(read().pmRegistration).isEqualTo(PmRegistrationStatus.EXPIRED)
        assertThat(read(day("2026-05-31")).pmRegistration).isEqualTo(PmRegistrationStatus.VALID)
        assertThat(read(day("2026-06-02")).pmRegistration).isEqualTo(PmRegistrationStatus.EXPIRED)
    }

    @Test
    fun `PM-PMC-001 a firm's mandate with no register entry is MISSING — the blocking banner's signal`() {
        whenever(mandates.ofEntrance(entrance)).thenReturn(listOf(firms))
        val none = read()
        assertThat(none.pmRegistration).isEqualTo(PmRegistrationStatus.MISSING)
        assertThat(none.mandateId).isEqualTo(firms.id)
        assertThat(none.entry).isNull()
    }

    @Test
    fun `PM-PMC-001 a self-managed entrance, no firm's mandate in force, shows no registration status`() {
        whenever(mandates.ofEntrance(entrance)).thenReturn(listOf(managers))
        assertThat(read()).isEqualTo(PmRegistrationStanding(day("2026-06-01")))
        // nor does a firm's mandate on a day outside its dates
        whenever(mandates.ofEntrance(entrance)).thenReturn(listOf(firms))
        assertThat(read(day("2027-01-01")).pmRegistration).isNull()
        verify(entries, never()).latest(any(), any())
    }

    @Test
    fun `PM-PMC-001 the registration is recorded on the firm's own mandate by the administrator, every field required, and a later entry is what is read`() {
        whenever(mandates.ofEntrance(entrance)).thenReturn(listOf(firms, managers))
        val done = (service.record(operator, entrance, firms.id, RecordPmRegistration(" 131234567 ", " ПУ-0042 ", day("2031-01-04"))) as MandateAnswer.Done).value
        assertThat(done.traderEik).isEqualTo("131234567")
        assertThat(done.registerNo).isEqualTo("ПУ-0042")
        verify(entries).add(eq(entrance), argThat { entryId == done.entryId && mandateId == firms.id && validUntil == day("2031-01-04") }, eq(operator.login))

        assertThatThrownBy { service.record(operator, entrance, managers.id, RecordPmRegistration("131234567", "ПУ-0042", day("2031-01-04"))) }
            .isInstanceOf(NotTheFirmsMandate::class.java).hasMessageContaining("PM-PMC-001")
        assertThatThrownBy { service.record(operator, entrance, UUID.randomUUID(), RecordPmRegistration("131234567", "ПУ-0042", day("2031-01-04"))) }
            .isInstanceOf(NoSuchElementException::class.java)
        for (bad in listOf(RecordPmRegistration(null, "ПУ-1", day("2031-01-04")), RecordPmRegistration("12345", "ПУ-1", day("2031-01-04")),
            RecordPmRegistration("131234567", " ", day("2031-01-04")), RecordPmRegistration("131234567", "ПУ-1", null))) {
            assertThatThrownBy { service.record(operator, entrance, firms.id, bad) }.describedAs("$bad").isInstanceOf(IllegalArgumentException::class.java)
        }
        verify(entries, org.mockito.kotlin.times(1)).add(any(), any(), anyOrNull())

        // a manager or an owner is refused, and the signed-in attempt is entered; nothing is stored
        for (who in listOf(manager, owner)) assertThat(service.record(who, entrance, firms.id, RecordPmRegistration("131234567", "ПУ-1", day("2031-01-04")))).isInstanceOf(MandateAnswer.Refused::class.java)
        verify(acts, org.mockito.kotlin.times(2)).record(argThat { act == "RECORD_REFUSED" && mandateId == firms.id && body == "PMC" })
        verify(entries, org.mockito.kotlin.times(1)).add(any(), any(), anyOrNull())
        // the manager reads; the owner does not
        assertThat(service.read(manager, entrance, null)).isInstanceOf(MandateAnswer.Done::class.java)
        assertThat(service.read(owner, entrance, null)).isInstanceOf(MandateAnswer.Refused::class.java)
    }
}
