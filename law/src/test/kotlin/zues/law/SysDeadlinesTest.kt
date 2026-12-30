package zues.law

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import zues.kernel.deadline
import zues.kernel.isWeekend

class SysDeadlinesTest {

    private val on: LegalDate = "2026-09-13"

    @Test
    fun `PM-SYS-005 a statutory holiday on a weekday is still a non-working day`() {
        // 1 Jan 2026 is a Thursday — a working weekday, but Нова година.
        assertFalse(isWeekend("2026-01-01"))
        assertTrue(isStatutoryNonWorkingDay("2026-01-01", on))
        assertEquals("Нова година", statutoryHolidaysOn(on)["01-01"])
    }

    @Test
    fun `PM-SYS-005 the statutory deadline rolls off a holiday to the next working day`() {
        // 31 Dec 2025 (Wed) + 1 = 1 Jan 2026 (Thu, Нова година) → 2 Jan 2026 (Fri).
        assertEquals("2026-01-02", statutoryDeadline("2025-12-31", 1, on))
    }

    @Test
    fun `PM-SYS-005 a term in months ends on the same day of the month, the month's last where shorter, rolled off a non-working day`() {
        assertEquals("2026-04-15", statutoryMonthDeadline("2026-03-15", 1, on))      // Wed
        assertEquals("2026-03-02", statutoryMonthDeadline("2026-01-31", 1, on))      // 28 Feb 2026, a Saturday → Monday
        assertEquals("2026-03-04", statutoryMonthDeadline("2026-02-03", 1, on))      // 3 March, a holiday → Wednesday
    }

    @Test
    fun `PM-SYS-005 statutoryDeadline is the kernel deadline wired with the statutory calendar`() {
        val from = "2026-01-01" // Нова година, a Thursday
        assertEquals(
            deadline(from, 0) { d -> isStatutoryNonWorkingDay(d, on) },
            statutoryDeadline(from, 0, on),
        )
        // differs from a weekend-only reading, because 1 Jan is a holiday but not a weekend.
        assertNotEquals(deadline(from, 0, ::isWeekend), statutoryDeadline(from, 0, on))
    }

    @Test
    fun `PM-SYS-005 the non-working-day set is unconfirmed and carries its legal TODO`() {
        val meta = nonWorkingDaysMeta()
        assertFalse(meta.verified)
        assertTrue(meta.todoLegal!!.contains("PM-SYS-005"))
        assertTrue(meta.source.contains("чл. 154"))
    }

    @Test
    fun `PM-SYS-005 Orthodox Easter is computed by the Julian computus in the Gregorian calendar`() {
        assertEquals(java.time.LocalDate.parse("2024-05-05"), orthodoxEaster(2024))
        assertEquals(java.time.LocalDate.parse("2025-04-20"), orthodoxEaster(2025))
        assertEquals(java.time.LocalDate.parse("2026-04-12"), orthodoxEaster(2026))
        assertEquals(java.time.LocalDate.parse("2027-05-02"), orthodoxEaster(2027))
    }

    @Test
    fun `PM-SYS-005 Orthodox Easter Monday 2027-05-03 is a non-working day`() {
        assertTrue(isStatutoryNonWorkingDay("2027-05-03", "2027-05-03"))
        assertEquals("Велики понеделник", statutoryHolidaysOn("2027-05-03")["05-03"])
        assertEquals("Разпети петък", statutoryHolidaysOn("2027-04-30")["04-30"])
        assertFalse(isStatutoryNonWorkingDay("2026-05-04", "2026-05-04")) // a Monday that is no holiday
    }

    @Test
    fun `PM-SYS-005 a deadline that ends on Good Friday moves to the following Tuesday`() {
        // 2026-04-10 is Разпети петък; Saturday to Easter Monday follow, so the term ends on Tuesday 14 April.
        assertEquals("2026-04-14", statutoryDeadline("2026-04-03", 7, "2026-04-03"))
    }

    @Test
    fun `PM-SYS-005 a holiday on a Saturday makes the next Monday non-working from 2017`() {
        // 25 Dec 2027 is a Saturday and 26 Dec a Sunday: Monday 27 and Tuesday 28 stand in for them.
        assertTrue(isStatutoryNonWorkingDay("2027-12-27", "2027-12-27"))
        assertTrue(isStatutoryNonWorkingDay("2027-12-28", "2027-12-28"))
        assertFalse(isStatutoryNonWorkingDay("2027-12-29", "2027-12-29"))
        // 1 May 2027 is a Saturday; Monday is Easter Monday already, so Tuesday 4 May stands in.
        assertTrue(isStatutoryNonWorkingDay("2027-05-04", "2027-05-04"))
        // before 2017 there is no substitution: 1 Jan 2011 was a Saturday, Monday 3 Jan was a working day.
        assertFalse(isStatutoryNonWorkingDay("2011-01-03", "2011-01-03"))
        // the substitute day dates the rule, not the caller's legal date: a 2027 substitute holds under any law date,
        // and 24 Dec 2016 (a Saturday) gives no substitute, as Tuesday 27 Dec 2016 falls before 2017-01-01.
        assertTrue(isStatutoryNonWorkingDay("2027-12-27", "2016-12-31"))
        assertFalse(isStatutoryNonWorkingDay("2016-12-27", "2027-01-01"))
        // 1 Jan 2017 is a Sunday: Monday 2 Jan 2017, the first day of the rule, stands in for it.
        assertTrue(isStatutoryNonWorkingDay("2017-01-02", "2017-01-02"))
    }

    @Test
    fun `PM-GA-014 the sitting the day after a Holy Saturday sitting is held on the Tuesday after Easter Monday`() {
        // 2026-04-11 is Велика събота: the next day is Easter Sunday, then Easter Monday, so the sitting is on 14 April.
        assertEquals("2026-04-14", statutoryDeadline("2026-04-11", 1, "2026-04-11"))
    }
}
