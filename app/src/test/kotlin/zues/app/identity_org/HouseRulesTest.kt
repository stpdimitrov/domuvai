package zues.app.identity_org

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.springframework.dao.DuplicateKeyException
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

private const val RULES_ISSUER = "https://id.example.test/realms/domuvai"

/** Versions of the internal rules with the real policy and administrators, the tables mocked — no Spring, no database (PM-GOV-017, PM-SEC-001, PM-SEC-004). */
class HouseRulesTest {

    private val store: HouseRulesStore = mock()
    private val acts: HouseRulesActLog = mock()
    private val entrance = UUID.randomUUID()
    private val holders = listOf(Role.OWN, Role.USR, Role.BM, Role.MB, Role.CTL, Role.CSH).associateWith { Asking(Login(RULES_ISSUER, it.name), UUID.randomUUID()) }
    private val policy = Policy(listOf(RoleSource { who, at, _ -> holders.filterValues { it == who }.keys.map { Held(it, at, setOf(UUID.randomUUID())) }.filter { it.entranceId == entrance }.toSet() }, Administrators(RULES_ISSUER, "operator")))
    // 00:30 on 1 June in Sofia; still 31 May in UTC
    private val clock = Clock.fixed(Instant.parse("2026-05-31T21:30:00Z"), ZoneOffset.UTC)
    private val administration = HouseRulesAdministration(store, policy, acts, clock)
    private val reading = HouseRulesReading(store, policy, clock)
    private val operator = Asking(Login(RULES_ISSUER, "operator"), null)
    private val strangers = listOf(Asking(Login(RULES_ISSUER, "stranger"), UUID.randomUUID()), Asking(Login("$RULES_ISSUER-other", "operator"), null), Asking(null, UUID.randomUUID()), Asking(null, null))

    private fun day(iso: String) = LocalDate.parse(iso)
    private fun asked(from: String = "2026-06-10") = RecordHouseRules("Чл. 1. Тишина.\n", "  Протокол № 7 ", day("2026-06-01"), day(from))
    private fun version(number: Int, from: String) = HouseRulesVersion(UUID.randomUUID(), number, "текст $number", "ab".repeat(32), "Протокол № $number", day(from), day(from), Instant.EPOCH)
    private fun <T> MandateAnswer<T>.done() = (this as MandateAnswer.Done).value

    @Test
    fun `PM-GOV-017 a version is kept with its protocol, its day, the hash of its text as sent and the next number, and the act is on the record`() {
        val first = administration.record(operator, entrance, asked()).done()
        assertThat(first.copy(versionId = entrance)).isEqualTo(
            HouseRulesVersion(entrance, 1, "Чл. 1. Тишина.\n", "4605fce44c02012d53b003bc4bdb01fbf7d45ec0c58eb022e1a5f2b16363304f", "Протокол № 7", day("2026-06-01"), day("2026-06-10"), clock.instant()),
        )
        verify(store).add(entrance, first)
        verify(acts).record("RECORDED", entrance, operator.login, "PM-SEC-001", first)
        whenever(store.ofEntrance(entrance)).thenReturn(listOf(first))
        assertThat(administration.record(operator, entrance, asked("2026-06-11")).done().number).isEqualTo(2)
    }

    @Test
    fun `PM-GOV-017 a version in force from no later a day than the last one's is refused, and so is the second of two recorded at one moment`() {
        whenever(store.ofEntrance(entrance)).thenReturn(listOf(version(1, "2026-01-01"), version(2, "2026-06-10")))
        for (from in listOf("2025-12-31", "2026-01-01", "2026-03-01", "2026-06-10"))
            assertThatThrownBy { administration.record(operator, entrance, asked(from).copy(adoptedOn = day("2025-12-01"))) }.describedAs(from).isInstanceOf(HouseRulesOutOfOrder::class.java)
        verify(store, never()).add(any(), any())
        whenever(store.add(any(), any())).doThrow(DuplicateKeyException("house_rules_version_entrance_id_number_key"))
        assertThatThrownBy { administration.record(operator, entrance, asked("2026-06-11")) }.isInstanceOf(HouseRulesOutOfOrder::class.java)
        verifyNoInteractions(acts)
    }

    @Test
    fun `PM-GOV-017 a version in force before the protocol adopted it is refused with nothing stored — from the adoption day or a later one it is kept`() {
        for (from in listOf("2026-05-31", "2020-01-01"))
            assertThatThrownBy { administration.record(operator, entrance, asked(from)) }.describedAs(from).isInstanceOf(HouseRulesBeforeAdoption::class.java).hasMessageContaining("2026-06-01")
        verify(store, never()).add(any(), any())
        verifyNoInteractions(acts)

        val sameDay = administration.record(operator, entrance, asked("2026-06-01")).done()
        assertThat(sameDay.inForceFrom).isEqualTo(sameDay.adoptedOn)
        whenever(store.ofEntrance(entrance)).thenReturn(listOf(sameDay))
        assertThat(administration.record(operator, entrance, asked("2026-06-02")).done().number).isEqualTo(2)
        assertThat(reading.standing(operator, entrance, day("2026-05-31")).done().missing).describedAs("the day before the adoption").isTrue()
    }

    @Test
    fun `PM-GOV-017 the version in force on any past date is the latest begun by then — none before the first`() {
        whenever(store.ofEntrance(entrance)).thenReturn(listOf(version(1, "2024-03-01"), version(2, "2025-07-01"), version(3, "2026-09-01")))
        val expected = mapOf("2024-02-29" to null, "2024-03-01" to 1, "2025-06-30" to 1, "2025-07-01" to 2, "2026-05-31" to 2, "2026-08-31" to 2, "2026-09-01" to 3, "2030-01-01" to 3)
        for ((on, number) in expected) {
            assertThat(reading.inForceOn(entrance, day(on))?.number).describedAs(on).isEqualTo(number)
            if (number == null) assertThatThrownBy { reading.read(operator, entrance, day(on)) }.isInstanceOf(NoSuchElementException::class.java)
            else assertThat(reading.read(operator, entrance, day(on)).done().map { it.number }).describedAs(on).containsExactly(number)
        }
        assertThat(reading.read(operator, entrance, null).done().map { it.number }).containsExactly(1, 2, 3)
        assertThat(reading.inForceOn(UUID.randomUUID(), day("2026-01-01"))).isNull()
    }

    @Test
    fun `PM-GOV-016 an entrance's internal rules are missing on every day no version is in force, until the first one's first day`() {
        fun standing(on: String) = reading.standing(operator, entrance, day(on)).done()
        for (on in listOf("2024-03-01", "2030-01-01")) assertThat(standing(on)).describedAs("nothing recorded, $on").isEqualTo(HouseRulesStanding(day(on), true, "PM-GOV-016"))

        whenever(store.ofEntrance(entrance)).thenReturn(listOf(version(1, "2024-03-01"), version(2, "2026-09-01")))
        assertThat(standing("2024-02-29")).describedAs("recorded, not yet in force").isEqualTo(HouseRulesStanding(day("2024-02-29"), true, "PM-GOV-016"))
        for ((on, number, from) in listOf(Triple("2024-03-01", 1, "2024-03-01"), Triple("2026-08-31", 1, "2024-03-01"), Triple("2026-09-01", 2, "2026-09-01")))
            assertThat(standing(on)).describedAs(on).isEqualTo(HouseRulesStanding(day(on), false, "PM-GOV-016", InForceVersion(number, day(from))))
    }

    @Test
    fun `PM-GOV-016 asked of no day, the standing is that of the day it is in Sofia`() {
        whenever(store.ofEntrance(entrance)).thenReturn(listOf(version(1, "2026-06-01")))
        assertThat(reading.standing(operator, entrance, null).done()).isEqualTo(HouseRulesStanding(day("2026-06-01"), false, "PM-GOV-016", InForceVersion(1, day("2026-06-01"))))
    }

    @Test
    fun `PM-SEC-001 whether the rules are missing is told to their readers and nobody else, decided as at today and before anything is looked at`() {
        for (who in strangers + holders.getValue(Role.CSH))
            assertThat(reading.standing(who, entrance, null)).describedAs("$who").isEqualTo(MandateAnswer.Refused("PM-SEC-001"))
        for ((role, who) in holders) assertThat(reading.standing(who, UUID.randomUUID(), null)).describedAs("$role elsewhere").isEqualTo(MandateAnswer.Refused("PM-SEC-001"))
        verifyNoInteractions(store)
        for (who in holders.filterKeys { it != Role.CSH }.values + operator) assertThat(reading.standing(who, entrance, null).done().missing).describedAs("$who").isTrue()

        val owner = holders.getValue(Role.OWN)
        val heldToday = RoleSource { who, at, asAt -> if (who == owner && asAt == day("2026-06-01")) setOf(Held(Role.OWN, at, setOf(UUID.randomUUID()))) else emptySet() }
        val ofToday = HouseRulesReading(store, Policy(listOf(heldToday)), clock)
        for (on in listOf(null, day("2024-03-15"), day("2030-01-01"))) assertThat(ofToday.standing(owner, entrance, on)).describedAs("$on").isInstanceOf(MandateAnswer.Done::class.java)
    }

    @Test
    fun `PM-GOV-017 what a version lacks is refused with nothing stored — its adoption is not in the future, by the Sofia day`() {
        val lacking = listOf(
            RecordHouseRules(), asked().copy(text = null), asked().copy(text = " \n"), asked().copy(text = "а".repeat(HOUSE_RULES_TEXT_MAX + 1)), asked().copy(text = "а\u0000б"), asked().copy(text = "а\ud800"),
            asked().copy(protocolRef = null), asked().copy(protocolRef = " \u0007 "), asked().copy(protocolRef = "п".repeat(PROTOCOL_REF_MAX + 1)), asked().copy(protocolRef = "\udc00"),
            asked().copy(adoptedOn = null), asked().copy(adoptedOn = day("2026-06-02")), asked().copy(adoptedOn = day("1899-12-31")), asked().copy(inForceFrom = null), asked().copy(inForceFrom = day("3000-01-01")),
        )
        for (one in lacking) assertThatThrownBy { administration.record(operator, entrance, one) }.describedAs("${one.copy(text = one.text?.take(20))}").isInstanceOf(IllegalArgumentException::class.java)
        verify(store, never()).add(any(), any())
        verifyNoInteractions(acts)
        administration.record(operator, entrance, asked().copy(text = "а".repeat(HOUSE_RULES_TEXT_MAX), protocolRef = "п".repeat(PROTOCOL_REF_MAX))).done()   // the most of each is kept
    }

    @Test
    fun `PM-SEC-001 nobody but the administrator records a version — refused before anything is looked at, a signed-in attempt entered`() {
        val others = holders.values + strangers
        for (who in others) for (request in listOf(asked(), RecordHouseRules()))
            assertThat(administration.record(who, entrance, request)).describedAs("$who").isEqualTo(MandateAnswer.Refused("PM-SEC-001"))
        verifyNoInteractions(store)
        for (login in others.mapNotNull { it.login }) verify(acts, org.mockito.kotlin.times(2)).record("RECORD_REFUSED", entrance, login, "PM-SEC-001", null)
        verifyNoMoreInteractions(acts)
    }

    @Test
    fun `PM-SEC-001 the versions are read by the entrance's owners, users, manager, board and controller and the administrator — nobody else, and nothing is looked at first`() {
        for (who in strangers + holders.getValue(Role.CSH))
            assertThat(reading.read(who, entrance, null)).describedAs("$who").isEqualTo(MandateAnswer.Refused("PM-SEC-001"))
        for ((role, who) in holders) assertThat(reading.read(who, UUID.randomUUID(), null)).describedAs("$role elsewhere").isEqualTo(MandateAnswer.Refused("PM-SEC-001"))
        verifyNoInteractions(store)
        whenever(store.ofEntrance(entrance)).thenReturn(listOf(version(1, "2024-03-01")))
        for (who in holders.filterKeys { it != Role.CSH }.values + operator) assertThat(reading.read(who, entrance, null).done()).describedAs("$who").hasSize(1)
    }

    @Test
    fun `PM-SEC-001 who reads is decided on the day it is in Sofia, never as at the day asked about`() {
        val owner = holders.getValue(Role.OWN)
        val heldToday = RoleSource { who, at, asAt -> if (who == owner && asAt == day("2026-06-01")) setOf(Held(Role.OWN, at, setOf(UUID.randomUUID()))) else emptySet() }
        val ofToday = HouseRulesReading(store, Policy(listOf(heldToday)), clock)
        whenever(store.ofEntrance(entrance)).thenReturn(listOf(version(1, "2024-03-01")))
        for (on in listOf(null, day("2024-03-15"), day("2030-01-01"))) assertThat(ofToday.read(owner, entrance, on).done()).describedAs("$on").hasSize(1)
    }

    @Test
    fun `PM-SEC-004 with sign-in switched off a version is recorded naming nobody, and somebody signed in is asked about as ever`() {
        val off = HouseRulesAdministration(store, policy, acts, clock, "off")
        val made = off.record(Asking(null, null), entrance, asked()).done()
        verify(acts).record("RECORDED", entrance, null, "PM-SEC-001", made)
        assertThat(off.record(strangers.first(), entrance, asked())).isEqualTo(MandateAnswer.Refused("PM-SEC-001"))
        assertThat(off.record(Asking(Login(RULES_ISSUER, "untied"), null), entrance, asked())).isEqualTo(MandateAnswer.Refused("PM-SEC-001"))
        assertThat(off.record(Asking(null, UUID.randomUUID()), entrance, asked())).isEqualTo(MandateAnswer.Refused("PM-SEC-001"))
        assertThat(reading.read(Asking(null, null), entrance, null)).isEqualTo(MandateAnswer.Refused("PM-SEC-001"))
        verify(store).add(any(), any())
    }
}
