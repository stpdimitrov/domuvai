package zues.kernel

import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate

class SysTimeTest {

    // ---------------------------------------------------------------- PM-SYS-003
    @Test
    fun `PM-SYS-003 statutory documents are produced in Bulgarian, English optional`() {
        assertEquals(Language.BG, STATUTORY_LANGUAGE)
        assertEquals(Language.BG, DEFAULT_UI_LANGUAGE)
        assertDoesNotThrow { assertStatutoryLanguage(Language.BG) }
        val ex = assertThrows(IllegalArgumentException::class.java) { assertStatutoryLanguage(Language.EN) }
        assertTrue(ex.message!!.contains("must be produced in BG"))
    }

    // ---------------------------------------------------------------- PM-SYS-004
    @Test
    fun `PM-SYS-004 seven calendar days across the DST change is still seven days`() {
        // Europe/Sofia springs forward on 2026-03-29; the civil span must not slip.
        assertEquals("2026-04-01", addCalendarDays("2026-03-25", 7))
        assertEquals("2026-03-01", addCalendarDays("2026-02-28", 1)) // 2026 is not a leap year
    }

    @Test
    fun `PM-SYS-004 an instant stored in UTC resolves to its Europe Sofia civil day`() {
        // 22:30Z on New Year's Eve is already 00:30 on 1 Jan in Sofia (UTC+2 in winter).
        assertEquals("2026-01-02", toSofiaDate(Instant.parse("2026-01-01T22:30:00Z")))
        // 21:30Z at midsummer is 00:30 next day in Sofia (UTC+3 in summer).
        assertEquals("2026-07-01", toSofiaDate(Instant.parse("2026-06-30T21:30:00Z")))
    }

    @Test
    fun `PM-SYS-004 a malformed or impossible date is rejected`() {
        assertThrows(IllegalArgumentException::class.java) { addCalendarDays("2026-02-30", 1) }
        assertThrows(IllegalArgumentException::class.java) { addCalendarDays("01-01-2026", 1) }
    }

    @Test
    fun `PM-SYS-004 a day count across both Sofia DST switch nights never slips by one`() {
        // Europe/Sofia springs forward 2026-03-29 (a 23-hour day) and falls back 2026-10-25 (a 25-hour day).
        // A count of 24-hour spans would read 6 and 7; the civil count reads 7 either way.
        assertEquals(7L, calendarDaysBetween("2026-03-25", "2026-04-01"))
        assertEquals(7L, calendarDaysBetween("2026-10-21", "2026-10-28"))
        assertEquals(1L, calendarDaysBetween("2026-03-28", "2026-03-29"))
        assertEquals(1L, calendarDaysBetween("2026-10-25", "2026-10-26"))
        // A whole summer: 2026-03-28 → 2026-10-31 is 217 civil days, across both switches.
        assertEquals(217L, calendarDaysBetween("2026-03-28", "2026-10-31"))
    }

    @Test
    fun `PM-SYS-005 the day count is the inverse of addCalendarDays, zero on the day, negative when earlier`() {
        for (n in listOf(-400, -7, -1, 0, 1, 7, 30, 366)) {
            assertEquals(n.toLong(), calendarDaysBetween("2026-03-25", addCalendarDays("2026-03-25", n)))
        }
        assertEquals(0L, calendarDaysBetween("2026-12-07", "2026-12-07"))
        assertEquals(-7L, calendarDaysBetween("2026-04-01", "2026-03-25"))
        assertEquals(1L, calendarDaysBetween("2028-02-28", "2028-02-29"))   // a leap day is a day
        assertEquals(7L, calendarDaysBetween(LocalDate.parse("2026-10-21"), LocalDate.parse("2026-10-28")))
        assertThrows(IllegalArgumentException::class.java) { calendarDaysBetween("2026-02-30", "2026-03-01") }
    }

    // ---------------------------------------------------------------- PM-SYS-005
    @Test
    fun `PM-SYS-005 a deadline landing on a weekend rolls to the next working day`() {
        assertEquals(DayOfWeek.SATURDAY, weekday("2026-01-03"))
        assertTrue(isWeekend("2026-01-03"))
        assertFalse(isWeekend("2026-01-05")) // Monday
        // 2 Jan (Fri) + 1 day = 3 Jan (Sat) → rolls to 5 Jan (Mon).
        assertEquals("2026-01-05", deadline("2026-01-02", 1, ::isWeekend))
        // a working-day deadline is untouched.
        assertEquals("2026-01-06", deadline("2026-01-05", 1, ::isWeekend))
    }

    @Test
    fun `PM-SYS-005 a predicate that never yields a working day cannot loop forever`() {
        // A fractional number of days is a compile error — days is an Int.
        assertThrows(IllegalStateException::class.java) { rollToWorkingDay("2026-01-01") { true } }
    }
}
