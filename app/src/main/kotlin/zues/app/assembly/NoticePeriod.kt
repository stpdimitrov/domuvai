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
