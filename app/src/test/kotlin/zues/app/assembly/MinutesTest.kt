package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import zues.law.constantOn
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** The day the minutes are due by, and whether they are overdue: pure, and as read over the sittings and the posting. */
class MinutesTest {

    private val assemblyId: UUID = UUID.randomUUID()
    private var weighed = emptyList<Sitting>()
    private var posting: ProtocolPosting? = null
    private val sittings: SittingRepository = mock {
        on { findByAssemblyIdOrderBySessionNo(any()) } doAnswer { weighed.filter { s -> s.assemblyId == it.arguments[0] } }
        on { findByEntranceIdAndQuorumMetTrue(any()) } doAnswer { weighed.filter { s -> s.quorumMet } }
    }
    private val postings: ProtocolPostingRepository = mock { on { findByAssemblyId(any()) } doAnswer { posting?.takeIf { p -> p.assemblyId == it.arguments[0] } } }

    private fun readAt(now: String) = MinutesReading(sittings, postings, Clock.fixed(Instant.parse(now), ZoneOffset.UTC)).of(assemblyId)

    private fun sitting(on: String, n: Int, met: Boolean) = Sitting(
        UUID.randomUUID(), UUID.randomUUID(), assemblyId, n, Instant.parse("${on}T16:00:00Z").takeIf { met }, BigDecimal("60"), met,
        Instant.parse("${on}T16:00:00Z"), LocalDate.parse(on), BigDecimal("51"), "GA_QUORUM_PCT", true, "basis", "hash", "1.3", "0.7.0",
        UUID.randomUUID(), "issuer", "subject",
    )

    private fun posted(on: String) = ProtocolPosting(
        UUID.randomUUID(), UUID.randomUUID(), assemblyId, LocalDate.parse(on), UUID.randomUUID(), "issuer", "subject", Instant.parse("${on}T09:00:00Z"),
    )

    @Test
    fun `PM-GA-019 the minutes are due on day 7 after the meeting and, not posted, are overdue on day 8`() {
        assertThat(minutes("2026-11-02", null, "2026-11-02")).isEqualTo(Minutes("2026-11-09", overdue = false, late = false))
        assertThat(minutes("2026-11-02", null, "2026-11-09")!!.overdue).isFalse()          // day 7, a Monday: the last day
        assertThat(minutes("2026-11-02", null, "2026-11-10")!!.overdue).isTrue()           // day 8
        assertThat(minutes("2026-11-02", null, "2027-11-02")!!.overdue).isTrue()           // and for as long as they are not posted
    }

    @Test
    fun `PM-GA-019 a last day on a weekend or a holiday rolls to the next working day, as the one deadline utility has it`() {
        assertThat(minutes("2026-11-14", null, "2026-11-23")).isEqualTo(Minutes("2026-11-23", overdue = false, late = false))   // day 7 a Saturday → Monday
        assertThat(minutes("2026-11-14", null, "2026-11-24")!!.overdue).isTrue()
        assertThat(minutes("2026-12-17", null, "2026-12-29")!!.dueOn).isEqualTo("2026-12-29")                                   // day 7 Christmas Eve; the 28th stands in for Saturday 26th
    }

    @Test
    fun `PM-GA-019 posted by the last day they are neither overdue nor late - posted after it, late and no longer overdue`() {
        for (on in listOf("2026-11-02", "2026-11-09")) {
            assertThat(minutes("2026-11-02", on, "2026-12-01")).isEqualTo(Minutes("2026-11-09", overdue = false, late = false))
        }
        assertThat(minutes("2026-11-02", "2026-11-10", "2026-12-01")).isEqualTo(Minutes("2026-11-09", overdue = false, late = true))
    }

    @Test
    fun `PM-GA-019 a sitting before the catalogue's baseline has no due day, never an invented one`() {
        assertThat(minutes("2026-09-02", null, "2026-12-01")).isNull()
        assertThat(minutes("2026-09-02", "2026-11-30", "2026-12-01")).isNull()
        assertThat(minutes("2026-09-03", null, "2026-09-03")).isNotNull()
        assertThat(constantOn("GA_MINUTES_DAYS", "2026-09-03").rule).isEqualTo("PM-GA-019")
    }

    @Test
    fun `PM-GA-019 the meeting is the sitting that opened - one weighed short of quorum starts nothing`() {
        assertThat(readAt("2026-12-01T09:00:00Z")).isNull()                                // no sitting at all
        weighed = listOf(sitting("2026-11-02", 1, met = false))
        assertThat(readAt("2026-12-01T09:00:00Z")).isNull()
        weighed += sitting("2026-11-03", 2, met = true)
        assertThat(readAt("2026-11-10T09:00:00Z")).isEqualTo(Minutes("2026-11-10", overdue = false, late = false))   // day 7 from the second
        assertThat(readAt("2026-11-11T09:00:00Z")!!.overdue).isTrue()
        posting = posted("2026-11-11")
        assertThat(readAt("2026-11-12T09:00:00Z")).isEqualTo(Minutes("2026-11-10", overdue = false, late = true))
    }

    @Test
    fun `PM-SYS-004 the last day ends at midnight in Sofia, not in UTC`() {
        weighed = listOf(sitting("2026-11-02", 1, met = true))
        assertThat(readAt("2026-11-09T21:59:59Z")!!.overdue).isFalse()                     // 23:59:59 on day 7 in Sofia
        assertThat(readAt("2026-11-09T22:00:00Z")!!.overdue).isTrue()                      // midnight: day 8 in Sofia, still day 7 in UTC
    }

    @Test
    fun `PM-GA-019 the minutes owed are published to compliance with their last day and the period it was counted under`() {
        assertThat(MinutesDue(sittings, postings).of(UUID.randomUUID())).isEmpty()          // never met: nothing owed
        weighed = listOf(sitting("2026-11-02", 1, met = false), sitting("2026-11-03", 2, met = true))
        val owed = MinutesDue(sittings, postings).of(UUID.randomUUID()).single()
        assertThat(owed.assemblyId).isEqualTo(assemblyId)
        assertThat(owed.metOn).isEqualTo(LocalDate.parse("2026-11-03"))
        assertThat(owed.dueOn).isEqualTo(LocalDate.parse("2026-11-10"))                    // the same day the read gives
        assertThat(owed.postedOn).isNull()
        assertThat(owed.termCode to owed.termDays).isEqualTo("GA_MINUTES_DAYS" to constantOn("GA_MINUTES_DAYS", "2026-11-03").value.toInt())
        posting = posted("2026-11-11")
        assertThat(MinutesDue(sittings, postings).of(UUID.randomUUID()).single().postedOn).isEqualTo(LocalDate.parse("2026-11-11"))
        weighed = listOf(sitting("2026-09-02", 1, met = true))                              // before the baseline: no day invented
        assertThat(MinutesDue(sittings, postings).of(UUID.randomUUID())).isEmpty()
    }
}
