package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Decision
import zues.app.registry.HeldOn
import zues.app.registry.Holding
import zues.app.registry.Holdings
import zues.app.registry.TitleRole
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import java.math.BigDecimal
import java.time.Clock
import java.time.ZoneOffset
import java.time.Instant
import java.time.LocalDate
import java.util.Optional
import java.util.UUID

/** What the minutes must record and what of it is missing: pure, and as gathered from the stored sitting, register and decisions. */
class MinutesContentTest {

    private val entranceId = UUID.randomUUID()
    private val at = Instant.parse("2026-11-20T22:30:00Z")                                          // 00:30 on 21 November in Sofia
    private val day = LocalDate.parse("2026-11-21")
    private val assembly = Assembly(UUID.randomUUID(), entranceId, UUID.randomUUID(), "BM", at, "фоайето", "HYBRID", "OPEN", false, null)

    private fun held(party: UUID, unit: UUID, parts: String, share: String = "1", role: TitleRole = TitleRole.OWN) =
        Holding(party, unit, role.name, share, parts, (BigDecimal(parts) * BigDecimal(share)).stripTrailingZeros().toPlainString(), "DECLARED")

    private fun book(vararg held: Holding, over: List<UUID> = emptyList()) = HeldOn(held.toList(), over)
    private val none = book()

    private fun line(vararg brings: UUID, channel: String = "IN_PERSON") = Present(
        Attendance(UUID.randomUUID(), entranceId, assembly.id, 1, brings.firstOrNull() ?: UUID.randomUUID(), channel, UUID.randomUUID(), "issuer", "subject", at), null, brings.toSet(),
    )

    private fun item(n: Int, text: String = "точка $n") = AgendaItem(UUID.randomUUID(), entranceId, assembly.id, n, text, "ORDINARY", "ORDINARY@2009-05-01")

    private fun decision(of: AgendaItem) = Decision(
        UUID.randomUUID(), entranceId, assembly.id, of.id, 1, of.majorityRuleId, "REPRESENTED", "MORE_THAN", BigDecimal("50"), BigDecimal("60"), BigDecimal("40"),
        BigDecimal("15"), BigDecimal("5"), "PASSED", "PROVISIONAL", "item x: FOR 66.67%", "hash", "v1.3", "engine", at, UUID.randomUUID(), "issuer", "subject",
    )

    private fun sitting(n: Int, met: Boolean, on: LocalDate = day, represented: String = "60.0000000000") = Sitting(
        UUID.randomUUID(), entranceId, assembly.id, n, at.takeIf { met }, BigDecimal(represented), met, at, on, BigDecimal("51"), "GA_QUORUM_PCT", true, "basis", "hash",
        "v1.3", "engine", UUID.randomUUID(), "issuer", "subject",
    )

    private val one = item(1)
    private val whole = MinutesContent(1, "2026-11-21", "фоайето", BigDecimal("60"), listOf(MinutesAttendance(line(UUID.randomUUID()), BigDecimal("60"))), listOf(MinutesItem(one, decision(one))))

    @Test
    fun `PM-GA-021 the minutes with attendance percentages missing fail validation`() {
        assertThat(whole.complete).isTrue()
        val unweighed = MinutesAttendance(line(UUID.randomUUID()), null)
        for (without in listOf(whole.copy(representedPct = null), whole.copy(attendance = emptyList()), whole.copy(attendance = whole.attendance + unweighed))) {
            assertThat(without.missing).containsExactly(MinutesPart.ATTENDANCE)
            assertThat(without.complete).isFalse()
        }
    }

    @Test
    fun `PM-GA-021 each of the six that is not there is named`() {
        assertThat(whole.missing).isEmpty()
        assertThat(whole.copy(date = "").missing).containsExactly(MinutesPart.DATE)
        assertThat(whole.copy(place = " ").missing).containsExactly(MinutesPart.PLACE)
        assertThat(whole.copy(agenda = emptyList()).missing).containsExactly(MinutesPart.AGENDA, MinutesPart.VOTES, MinutesPart.DECISIONS)
        assertThat(whole.copy(agenda = whole.agenda + item(2, " ").let { MinutesItem(it, decision(it)) }).missing).containsExactly(MinutesPart.AGENDA)
        assertThat(whole.copy(agenda = whole.agenda + MinutesItem(item(2), null)).missing).containsExactly(MinutesPart.VOTES, MinutesPart.DECISIONS)   // one item not closed
    }

    @Test
    fun `PM-GA-021 a line brings the title shares of those it represents, and an owner brought twice counts at the first line`() {
        val (a, b, c) = List(3) { UUID.randomUUID() }
        val (u, v, w) = List(3) { UUID.randomUUID() }
        val owned = book(held(a, u, "30"), held(a, v, "20", "0.25"), held(b, v, "20", "0.75"), held(c, w, "10"))
        val parts = broughtParts(listOf(line(a, c), line(b), line(c)), owned, none).map { it.idealParts!!.stripTrailingZeros().toPlainString() }
        assertThat(parts).containsExactly("45", "15", "0")
        assertThat(broughtParts(listOf(line(a, channel = "VIDEO")), owned, none).single().idealParts).isEqualByComparingTo("0")      // not identified: brings nobody
    }

    @Test
    fun `PM-GA-021 a line is weighed as the quorum is - a unit whole when only its shares' rounding is missing, never over itself`() {
        val (a, b, c, u) = List(4) { UUID.randomUUID() }
        val thirds = book(held(a, u, "30", "0.333333"), held(b, u, "30", "0.333333"), held(c, u, "30", "0.333333"))
        assertThat(broughtParts(listOf(line(a, b, c)), thirds, none).single().idealParts).isEqualByComparingTo("30")
        assertThat(broughtParts(listOf(line(a, b)), thirds, none).single().idealParts).isEqualByComparingTo("19.99998")             // a missing co-owner is never rounded in
    }

    @Test
    fun `PM-GA-021 a line whose parts cannot be weighed has none - a unit over-held, one with a holder of use, an owner the book no longer has`() {
        val (a, b, u, v) = List(4) { UUID.randomUUID() }
        val owned = book(held(a, u, "30"), held(b, v, "20"))
        assertThat(broughtParts(listOf(line(a), line(b)), owned.copy(overHeldUnitIds = listOf(u)), none).map { it.idealParts == null }).containsExactly(true, false)
        assertThat(broughtParts(listOf(line(a), line(b)), owned, book(held(UUID.randomUUID(), v, "20", role = TitleRole.USR))).map { it.idealParts == null }).containsExactly(false, true)
        assertThat(broughtParts(listOf(line(), line(UUID.randomUUID())), owned, none).map { it.idealParts }).containsOnlyNulls()
    }

    private val two = item(2)
    private val closed = decision(one)
    private val owner = UUID.randomUUID()
    private val register = listOf(line(owner))
    private var weighed = listOf(sitting(1, false, represented = "10"), sitting(2, true))
    private val reads: AssemblyReads = mock()
    private val assemblies: AssemblyRepository = mock { on { findById(any<UUID>()) } doAnswer { c -> Optional.ofNullable(assembly.takeIf { it.id == c.arguments[0] }) } }
    private val sittings: SittingRepository = mock { on { findByAssemblyIdOrderBySessionNo(any()) } doAnswer { weighed } }
    private val attendance: AttendanceService = mock { on { register(entranceId, assembly.id, 2) } doReturn register }
    private val agenda: AgendaItemRepository = mock { on { findByAssemblyIdOrderByOrdinal(assembly.id) } doReturn listOf(one, two) }
    private val decisions: DecisionRepository = mock { on { findByAgendaItemId(one.id) } doReturn closed }
    private val holdings: Holdings = mock { on { inForce(any(), any(), any()) } doReturn none }
    private val aggregates: JdbcAggregateTemplate = mock { on { insert(any<MinutesRead>()) } doAnswer { it.arguments[0] as MinutesRead } }
    private val record = MinutesRecord(reads, assemblies, sittings, attendance, agenda, RowsOnAggregates(aggregates), decisions, holdings, mock(), aggregates, Clock.fixed(at, ZoneOffset.UTC))
    private val who = Asking(null, UUID.randomUUID())

    private fun entries() = argumentCaptor<MinutesRead>().also { verify(aggregates, org.mockito.kotlin.atLeast(0)).insert(it.capture()) }.allValues

    @Test
    fun `PM-GA-021 the six are gathered from what is stored - the sitting that opened, its register on its day, each item's decision`() {
        whenever(reads.decided(entranceId, who, Action.READ_VOTES)).thenReturn(Decision(true, "PM-SEC-001", null, 1))
        whenever(holdings.inForce(eq(entranceId), eq(day), eq(TitleRole.OWN))).thenReturn(book(held(owner, UUID.randomUUID(), "59")))
        val content = record.read(who, entranceId, assembly.id)
        assertThat(content.sessionNo).isEqualTo(2)
        assertThat(content.date).isEqualTo("2026-11-21")
        assertThat(content.place).isEqualTo("фоайето")
        assertThat(content.representedPct).isEqualByComparingTo("60")                                // as stored, whatever the lines add up to
        assertThat(content.attendance.single().present).isEqualTo(register.single())
        assertThat(content.attendance.single().idealParts).isEqualByComparingTo("59")
        assertThat(content.agenda).containsExactly(MinutesItem(one, closed), MinutesItem(two, null))
        assertThat(content.missing).containsExactly(MinutesPart.VOTES, MinutesPart.DECISIONS)
        assertThat(entries().map { listOf(it.entranceId, it.assemblyId, it.actor, it.at, it.outcome, it.ruleId) })
            .containsExactly(listOf(entranceId, assembly.id, who.party, at, "SERVED", "PM-SEC-001"))
        whenever(holdings.inForce(eq(entranceId), eq(day), eq(TitleRole.OWN))).thenReturn(none)          // the owner present holds nothing that day
        assertThat(record.read(who, entranceId, assembly.id).missing).contains(MinutesPart.ATTENDANCE)
    }

    @Test
    fun `PM-GA-021 there are no minutes while no sitting opened, nor of another entrance's assembly`() {
        assertThatThrownBy { record.read(who, UUID.randomUUID(), assembly.id) }.isInstanceOf(NoSuchElementException::class.java).hasMessageContaining("in entrance")
        weighed = listOf(sitting(1, false))
        assertThatThrownBy { record.read(who, entranceId, assembly.id) }.isInstanceOf(NoSuchElementException::class.java).hasMessageContaining("no minutes")
        weighed = emptyList()
        assertThatThrownBy { record.read(who, entranceId, assembly.id) }.isInstanceOf(NoSuchElementException::class.java).hasMessageContaining("no minutes")
        assertThat(entries()).isEmpty()                                                              // nothing there, nothing served, nothing entered
    }

    @Test
    fun `PM-SEC-002 who may not read how owners voted reads nothing of the minutes`() {
        whenever(reads.decided(entranceId, who, Action.READ_VOTES)).thenReturn(Decision(false, "PM-SEC-002", null, 1))
        assertThatThrownBy { record.read(who, entranceId, assembly.id) }.isInstanceOf(ActRefused::class.java)
        verifyNoInteractions(assemblies, sittings, attendance, agenda, decisions, holdings)
    }

    @Test
    fun `PM-SEC-004 a refused read of the minutes is entered with its rule, and with sign-in off a read is entered as given to nobody`() {
        whenever(reads.decided(entranceId, who, Action.READ_VOTES)).thenReturn(Decision(false, "PM-SEC-002", null, 1))
        assertThatThrownBy { record.read(who, entranceId, assembly.id) }.isInstanceOf(ActRefused::class.java)
        val nobody = Asking(null, null)                                                              // sign-in switched off: the policy is not asked
        record.read(nobody, entranceId, assembly.id)
        assertThat(entries().map { listOf(it.actor, it.outcome, it.ruleId) }).containsExactly(listOf(who.party, "REFUSED", "PM-SEC-002"), listOf(null, "OPEN", null))
    }
}
