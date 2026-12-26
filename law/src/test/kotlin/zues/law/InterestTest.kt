package zues.law

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class InterestTest {

    // Test figures, never the law's, for the walker's mechanics (a table without a margin row reads the annual rate row).
    private fun rate(pct: String, from: LegalDate) = Constant(DEFAULT_INTEREST_RATE_ANNUAL_PCT, pct, from, "a test figure", false, rule = "PM-DEBT-006")
    private fun basis(days: String, from: LegalDate) = Constant(DEFAULT_INTEREST_DAY_BASIS, days, from, "a test figure", false, rule = "PM-DEBT-006")

    @Test
    fun `PM-DEBT-006 before 2026 no rate is held, so no day of 2025 bears interest`() {
        assertNull(constantInForce(DEFAULT_INTEREST_RATE_ANNUAL_PCT, "2025-12-31"))        // named: a none, never a throw
        assertNull(constantInForce(DEFAULT_INTEREST_DAY_BASIS, "2025-12-31"))
        assertNull(defaultInterestRateOn("2025-12-31"))
        assertNull(defaultInterestOn(100_000, "2025-12-31", "2025-12-31"))
        assertNull(defaultInterestOn(100_000, "2025-12-31", "2026-01-01"))                 // a run reaching into 2025 has none
    }

    @Test
    fun `PM-DEBT-006 from 2026-01-01 the rate is the ECB main refinancing rate on 1 January plus 8 points, 1 in 360 a day`() {
        val h1 = defaultInterestRateOn("2026-01-01")!!
        assertEquals(BigDecimal("10.15"), h1.annualPct)                                    // 2.15 + 8
        assertEquals(h1.annualPct, defaultInterestRateOn("2026-06-30")!!.annualPct)        // the whole half-year
        assertEquals(listOf(ECB_MRO_REFERENCE_RATE_PCT, DEFAULT_INTEREST_MARGIN_PCT), h1.rows.map { it.code })
        assertEquals("360", constantInForce(DEFAULT_INTEREST_DAY_BASIS, "2026-01-01")!!.value)
        // 1000.00 × 10.15% / 360 = 0.2819… a day → 28 cents; the 181 days of the half-year 5103.19… → 5103
        assertEquals(28L, defaultInterestOn(100_000, "2026-01-01", "2026-01-01"))
        assertEquals(5_103L, defaultInterestOn(100_000, "2026-01-01", "2026-06-30"))
    }

    @Test
    fun `PM-DEBT-006 from 2026-07-01 the half-year's own reference applies, and a half-year with none held bears no interest`() {
        assertEquals(BigDecimal("10.40"), defaultInterestRateOn("2026-07-01")!!.annualPct)   // 2.40 + 8
        assertEquals(BigDecimal("10.40"), defaultInterestRateOn("2026-12-31")!!.annualPct)
        // 30.06 at 10.15% (28.194…) and 01.07 at 10.40% (28.888…): 57.08… → 57, split at the half-year's first day
        assertEquals(57L, defaultInterestOn(100_000, "2026-06-30", "2026-07-01"))
        assertNull(defaultInterestRateOn("2027-07-01"))                                    // never 2027's first half carried on
        assertNull(defaultInterestOn(100_000, "2027-06-30", "2027-07-01"))
    }

    @Test
    fun `PM-DEBT-006 for 2027-H1 the reference is 2_90, so the rate is 10_90`() {
        assertEquals(BigDecimal("10.90"), defaultInterestRateOn("2027-01-01")!!.annualPct)   // 2.90 + 8
        assertEquals(BigDecimal("10.90"), defaultInterestRateOn("2027-06-30")!!.annualPct)
    }

    @Test
    fun `PM-DEBT-006 every figure of the formula is unverified, with its TODO, and the reference names the ECB page`() {
        val rows = listOf("2026-01-01", "2026-07-01", "2027-01-01").flatMap { defaultInterestRateOn(it)!!.rows } +
            constantInForce(DEFAULT_INTEREST_DAY_BASIS, "2026-01-01")!!
        rows.forEach {
            assertEquals(false, it.verified, it.code)
            assertEquals("PM-DEBT-006", it.rule, it.code)
            assertTrue(!it.todoLegal.isNullOrBlank(), it.code)
        }
        assertTrue(rows.filter { it.code == ECB_MRO_REFERENCE_RATE_PCT }.all { it.source == "ECB key interest rates page" })
    }

    @Test
    fun `PM-DEBT-006 interest is the rate in force on each day, split where a new row comes into force`() {
        val table = listOf(rate("10", "2026-01-01"), rate("20", "2026-01-11"), basis("100", "2026-01-01"))
        // 1000.00 at 10% / 100 a day = 1.00 a day for 10 days, then 2.00 a day for 5 days
        assertEquals(10 * 100L + 5 * 200L, defaultInterestOn(100_000, "2026-01-01", "2026-01-15", table))
        assertEquals(1_000L, defaultInterestOn(100_000, "2026-01-01", "2026-01-10", table))   // before the change: the old rate only
        assertEquals(100L, defaultInterestOn(100_000, "2026-01-05", "2026-01-05", table))     // both ends counted
        assertEquals(0L, defaultInterestOn(100_000, "2026-01-05", "2026-01-04", table))       // an empty run
    }

    @Test
    fun `PM-DEBT-006 a day with no rate or no basis in force answers none, never a guess`() {
        val table = listOf(rate("10", "2026-01-11"), basis("100", "2026-01-01"))
        assertNull(defaultInterestOn(100_000, "2026-01-10", "2026-01-12", table))            // 2026-01-10 has no rate
        assertNull(defaultInterestOn(100_000, "2026-01-11", "2026-01-12", listOf(rate("10", "2026-01-11"), basis("100", "2026-01-12"))))   // no basis on 2026-01-11
        assertEquals(200L, defaultInterestOn(100_000, "2026-01-11", "2026-01-12", table))
    }

    @Test
    fun `PM-DEBT-006 the sum is rounded once to the minor unit, half-up`() {
        val table = listOf(rate("1", "2026-01-01"), basis("1000", "2026-01-01"))
        // 50 minor at 1% / 1000 a day is 0.0005 a day: rounded each day it would be 0; summed over 1000 days it is 0.5 → 1
        assertEquals(1L, defaultInterestOn(50, "2026-01-01", addDays("2026-01-01", 999), table))
        assertEquals(0L, defaultInterestOn(50, "2026-01-01", addDays("2026-01-01", 998), table))   // 0.4995 → 0
    }

    @Test
    fun `PM-DEBT-006 interest recalculates on partial payments`() {
        val table = listOf(rate("10", "2026-01-01"), basis("100", "2026-01-01"))
        // 1000.00 unpaid from 2026-01-01; 400.00 paid on 2026-01-06: 600.00 bears interest from that day
        val before = defaultInterestOn(100_000, "2026-01-01", "2026-01-05", table)!!
        val after = defaultInterestOn(60_000, "2026-01-06", "2026-01-10", table)!!
        assertEquals(500L + 300L, before + after)
        assertTrue(before + after < defaultInterestOn(100_000, "2026-01-01", "2026-01-10", table)!!)
    }

    @Test
    fun `PM-LAW-003 a scheduled change is a new dated row that closes the previous one, and no historical figure moves`() {
        val old = listOf(rate("10", "2026-01-01"), basis("100", "2026-01-01"))
        val updated = appendDated(old, rate("20", "2026-07-01"))
        assertEquals("10", constantInForce(DEFAULT_INTEREST_RATE_ANNUAL_PCT, "2026-06-30", updated)!!.value)   // the old row closes the day before
        assertEquals("20", constantInForce(DEFAULT_INTEREST_RATE_ANNUAL_PCT, "2026-07-01", updated)!!.value)   // in force from the official day
        assertEquals(
            defaultInterestOn(100_000, "2026-01-01", "2026-06-30", old),
            defaultInterestOn(100_000, "2026-01-01", "2026-06-30", updated),                                      // history unmoved
        )
        // an edit of an existing row, or a row dated into the past, is refused
        assertThrows(IllegalArgumentException::class.java) { appendDated(updated, rate("15", "2026-07-01")) }
        assertThrows(IllegalArgumentException::class.java) { appendDated(updated, rate("15", "2026-03-01")) }
        // the order is per code: a basis row after the latest basis row is new, though the rate changed later
        val rebased = appendDated(updated, basis("200", "2026-03-01"))
        assertEquals("200", constantInForce(DEFAULT_INTEREST_DAY_BASIS, "2026-03-01", rebased)!!.value)
        assertEquals("100", constantInForce(DEFAULT_INTEREST_DAY_BASIS, "2026-02-28", rebased)!!.value)
    }

    private fun addDays(d: LegalDate, n: Int): LegalDate = zues.kernel.addCalendarDays(d, n)
}
