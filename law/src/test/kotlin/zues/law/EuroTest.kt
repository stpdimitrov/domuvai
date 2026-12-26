package zues.law

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class EuroTest {

    @Test
    fun `PM-FEE-016 a lev amount converts at the fixed rate, half up to the cent`() {
        val c = bgnToEur(100_000, "2025-12-31")                       // 1 000.00 лв ÷ 1.95583 = 511.2918… €
        assertEquals(51_129L, c.convertedMinor)
        assertEquals(100_000L, c.originalMinor)
        assertEquals("1.95583", c.rate.value)
        assertEquals("2026-01-01", c.changeover)
        assertEquals(1L, bgnToEur(1, "2020-05-01").convertedMinor)    // 0.511… → 1, never truncated to 0
        assertEquals(1L, bgnToEur(2, "2020-05-01").convertedMinor)    // 1.022… → 1, never rounded up to 2
        assertEquals(2L, bgnToEur(3, "2020-05-01").convertedMinor)    // 1.533… → 2
        assertEquals(10_000_000L, bgnToEur(19_558_300, "2020-05-01").convertedMinor)
        assertEquals(-51_129L, bgnToEur(-100_000, "2025-12-31").convertedMinor)   // a credit converts as its debit
    }

    @Test
    fun `PM-FEE-016 no floats - an amount past a double's precision converts exactly`() {
        // 9 007 199 254 740 995 st ÷ 1.95583 = 4 605 307 851 265 699.99…; a double divides it to …701.
        assertEquals(4_605_307_851_265_700L, bgnToEur(9_007_199_254_740_995, "2025-12-31").convertedMinor)
    }

    @Test
    fun `PM-FEE-016 a lev record dated on or after the changeover is refused`() {
        val ex = assertThrows(BgnAfterChangeover::class.java) { bgnToEur(100, "2026-01-01") }
        assertEquals("2026-01-01", ex.changeover)
        assertThrows(BgnAfterChangeover::class.java) { bgnToEur(100, "2026-03-15") }
    }

    @Test
    fun `PM-FEE-016 the rate is the first dated row, whatever is appended after it`() {
        val later = CONSTANTS + Constant(EUR_BGN_RATE, "2", "2030-01-01", "test", true)
        assertEquals("1.95583", bgnToEur(100, "2025-01-01", later).rate.value)
    }
}
