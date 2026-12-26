package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import zues.kernel.addCalendarDays
import zues.law.constantOn
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

private val SOFIA = ZoneId.of("Europe/Sofia")

/** The last day or instant to post a notice is the inverse of [noticeInTime], under the law in force on the day of posting. */
class LatestNoticeTest {

    private fun sofia(day: String, time: String) = LocalDate.parse(day).atTime(LocalTime.parse(time)).atZone(SOFIA).toInstant()

    @Test
    fun `PM-GA-004 posting on the latest notice day is in time and the day after is not, for meetings across a year`() {
        assertThat(constantOn("GA_NOTICE_EARLIEST_DAY", "2026-12-26").verified).isFalse()    // TODO(legal): PM-GA-004
        var meetingDay = "2026-01-01"
        repeat(400) {
            for (time in listOf("00:00", "09:30", "23:59")) {
                val meeting = sofia(meetingDay, time)
                val latest = latestNoticeDay(meeting)
                assertThat(noticeInTime(sofia(latest, "23:59"), meeting, urgent = false)).`as`("$meetingDay $time").isTrue()
                assertThat(noticeInTime(sofia(addCalendarDays(latest, 1), "00:00"), meeting, urgent = false)).`as`("$meetingDay $time").isFalse()
            }
            meetingDay = addCalendarDays(meetingDay, 1)
        }
    }

    @Test
    fun `PM-GA-004 the latest notice day is counted in Sofia days and not rolled off a weekend`() {
        // Friday 2026-11-20, 19:00 Sofia: the eighth day after Thursday the 12th.
        assertThat(latestNoticeDay(Instant.parse("2026-11-20T17:00:00Z"))).isEqualTo("2026-11-12")
        // 23:30 UTC on the 19th is already the 20th in Sofia.
        assertThat(latestNoticeDay(Instant.parse("2026-11-19T23:30:00Z"))).isEqualTo("2026-11-12")
        // Monday 2026-11-23: the latest day is Sunday the 15th, a weekend day, kept as it is.
        assertThat(latestNoticeDay(sofia("2026-11-23", "18:00"))).isEqualTo("2026-11-15")
    }

    @Test
    fun `PM-GA-005 an urgent notice is in time at the latest notice instant and not a minute after`() {
        assertThat(constantOn("GA_URGENT_NOTICE_HOURS", "2026-12-26").verified).isFalse()    // TODO(legal): PM-GA-005
        var meeting = Instant.parse("2026-03-27T10:15:00Z")                                    // across the spring change
        repeat(200) {
            val latest = latestNoticeAt(meeting)
            assertThat(noticeInTime(latest, meeting, urgent = true)).`as`("$meeting").isTrue()
            assertThat(noticeInTime(latest.plus(1, ChronoUnit.MINUTES), meeting, urgent = true)).`as`("$meeting").isFalse()
            meeting = meeting.plus(7, ChronoUnit.HOURS)
        }
        assertThat(latestNoticeAt(Instant.parse("2026-11-20T17:00:00Z"))).isEqualTo(Instant.parse("2026-11-19T17:00:00Z"))
    }
}
