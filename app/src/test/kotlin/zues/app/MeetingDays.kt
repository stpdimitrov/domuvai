package zues.app

import zues.kernel.addCalendarDays
import zues.kernel.toSofiaDate
import zues.law.statutoryHolidaysOn
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * A meeting instant [daysAhead] days from now, moved on a day at a time until it and the eight Sofia days after it hold no
 * statutory holiday: an ordinary assembly is never scheduled on one (PM-GA-004), so a test that schedules on the real clock
 * would otherwise fail on the days of the year whose date lands on one — a moved or later meeting in the test too.
 */
fun ordinaryMeetingAt(daysAhead: Long = 30): Instant {
    var at = Instant.now().plus(daysAhead, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS)
    fun clear(day: String) = (0..8).none { addCalendarDays(day, it).let { d -> statutoryHolidaysOn(d).containsKey(d.substring(5)) } }
    while (!clear(toSofiaDate(at))) at = at.plus(1, ChronoUnit.DAYS)
    return at
}
