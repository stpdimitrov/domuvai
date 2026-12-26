package zues.law

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** Rule: PM-LAW-002 — the reader keeps each row it hands out; a replaying one answers from the frozen rows alone. */
class LawReadsTest {

    private val table = listOf(
        Constant("X_DAYS", "30", "2009-01-01", "test", false),
        Constant("X_DAYS", "45", "2024-01-01", "test", true),
        Constant("Y_PERSONS", "2", "2009-01-01", "test", true),
    )

    @Test
    fun `PM-LAW-002 a reader keeps every dated row it returned, once, and nothing it did not read`() {
        val law = LawReads.live(table)
        assertEquals(30, law.intOn("X_DAYS", "2020-05-01"))
        assertEquals(30, law.intOn("X_DAYS", "2020-06-01"))
        assertEquals(listOf(table[0]), law.rows)
        assertEquals(45, law.intOn("X_DAYS", "2024-05-01"))
        assertEquals(listOf(table[0], table[1]), law.rows)
    }

    @Test
    fun `PM-LAW-002 a replaying reader answers from the frozen rows, never from a row added after them`() {
        val frozen = listOf(table[0])
        val later = appendDated(frozen, Constant("X_DAYS", "60", "2015-01-01", "a later row", true))
        assertEquals(60, LawReads.live(later).intOn("X_DAYS", "2020-05-01"))
        val replay = LawReads.replaying(frozen)
        assertEquals(30, replay.intOn("X_DAYS", "2020-05-01"))
        assertNull(replay.inForce("Y_PERSONS", "2020-05-01"))                           // never read by the run: none
        assertThrows(NoSuchElementException::class.java) { replay.on("Y_PERSONS", "2020-05-01") }
    }

    @Test
    fun `a whole-number constant is read exactly, never through a float`() {
        assertThrows(ArithmeticException::class.java) {
            LawReads.live(listOf(Constant("Z", "2.5", "2009-01-01", "test", true))).intOn("Z", "2020-01-01")
        }
    }
}
