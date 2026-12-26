package zues.app.assembly

import zues.kernel.addCalendarDays
import zues.kernel.toSofiaDate
import zues.law.numberOn
import zues.law.statutoryHolidaysOn
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Whether a notice posted at [postedAt] is in time for a meeting at [scheduledAt], under the law in force
 * on the day of posting. Ordinarily the meeting's Sofia day is no earlier than the law's numbered day after the day of
 * posting (PM-SYS-004) — the eighth: seven whole days between the two; for an urgent assembly it is elapsed hours between
 * the two instants. Both numbers are `law`'s. The minimum is not rolled off a weekend or holiday (PM-SYS-005): rolling the
 * last day to post forward would shorten the notice.
 */
// Rule: PM-GA-004
// Rule: PM-GA-005
fun noticeInTime(postedAt: Instant, scheduledAt: Instant, urgent: Boolean): Boolean {
    val on = toSofiaDate(postedAt)
    if (urgent) {
        // TODO(legal): PM-GA-005 — the shortened period is unconfirmed
        return !scheduledAt.isBefore(postedAt.plus(numberOn("GA_URGENT_NOTICE_HOURS", on).toLong(), ChronoUnit.HOURS))
    }
    return toSofiaDate(scheduledAt) >= earliestDay(on)
}

// TODO(legal): PM-GA-004 — posting day + 8 is the recommended answer of 2026-12-24, not confirmed by counsel
private fun earliestDay(postedOn: String) = addCalendarDays(postedOn, numberOn("GA_NOTICE_EARLIEST_DAY", postedOn).toInt())

/**
 * The last Sofia day on which a notice may be posted for an ordinary meeting at [scheduledAt] — the inverse of
 * [earliestDay]: the latest day whose earliest meeting day, under the law in force on that day, is not after the meeting's
 * Sofia day. Counted back through the kernel day utility and never rolled off a weekend or holiday (PM-SYS-005): rolling
 * it would shorten the notice. Posting on it is in time by [noticeInTime]; posting the day after is not.
 */
// Rule: PM-GA-004
// Rule: PM-SYS-005
fun latestNoticeDay(scheduledAt: Instant): String {
    val meetingDay = toSofiaDate(scheduledAt)
    var day = meetingDay
    // The period is read on each candidate day, so a change of the law between posting and meeting is honoured.
    while (earliestDay(day) > meetingDay) day = addCalendarDays(day, -1)
    return day
}

/**
 * The last instant at which a notice may be posted for an urgent meeting at [scheduledAt]: the law's hours before it,
 * read on the Sofia day of that instant — the day [noticeInTime] reads them on.
 */
// Rule: PM-GA-005
fun latestNoticeAt(scheduledAt: Instant): Instant {
    // TODO(legal): PM-GA-005 — the shortened period is unconfirmed
    fun before(on: String) = scheduledAt.minus(numberOn("GA_URGENT_NOTICE_HOURS", on).toLong(), ChronoUnit.HOURS)
    var at = before(toSofiaDate(scheduledAt))
    // Read again on the posting instant's own day; a law change across those hours settles within a step or two.
    repeat(3) { at = before(toSofiaDate(at)) }
    while (!noticeInTime(at, scheduledAt, urgent = true)) at = at.minus(1, ChronoUnit.HOURS)
    return at
}

/** Why a meeting is too soon after [postedAt], stating the period the law has in force that day. */
fun tooSoon(postedAt: Instant, urgent: Boolean): String {
    val on = toSofiaDate(postedAt)
    return if (urgent) {
        "an urgent assembly meets at least ${numberOn("GA_URGENT_NOTICE_HOURS", on).toInt()} hours after its notice is posted (PM-GA-005)"
    } else {
        "an assembly meets at least ${numberOn("GA_NOTICE_DAYS", on).toInt()} days after its notice is posted — " +
            "not before ${earliestDay(on)} (PM-GA-004)"
    }
}

/**
 * Why an ordinary assembly may not meet at [scheduledAt], or null when it may: never on a statutory holiday of the day's
 * law (чл. 13 ал. 8, the recommended answer of 2026-12-24). An ordinary weekend is not named, so it is allowed; an urgent
 * assembly is not barred.
 */
// Rule: PM-GA-004
// Rule: PM-SYS-005
fun holidayBar(scheduledAt: Instant, urgent: Boolean): String? {
    if (urgent) return null
    val day = toSofiaDate(scheduledAt)
    // TODO(legal): PM-GA-004 — the holiday bar is a recommended answer, not confirmed by counsel; days declared rest days by
    // the government are not in the law's calendar yet (PM-SYS-005)
    val holiday = statutoryHolidaysOn(day)[day.substring(5)] ?: return null
    return "an ordinary assembly is not held on an official holiday — $day is $holiday (PM-GA-004)"
}
