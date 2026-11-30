package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import zues.app.registry.HeldOn
import zues.app.registry.Holding
import zues.app.registry.TitleRole
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/** What the minutes must record and what of it is missing: pure. */
class MinutesContentTest {

    private val entranceId = UUID.randomUUID()
    private val at = Instant.parse("2026-11-20T22:30:00Z")                                          // 00:30 on 21 November in Sofia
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
}
