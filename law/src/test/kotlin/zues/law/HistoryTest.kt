package zues.law

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.security.MessageDigest
import java.time.LocalDate

/**
 * Rule: PM-LAW-007 — publishing a new catalogue version never alters a historical computation: every lookup resolves
 * the row in force on the legal date, so a later-dated row changes nothing a past date resolved, nor the basis hash a
 * past period stored. Every figure here is a test figure in a test-local table, never the law's.
 */
class HistoryTest {

    private fun row(code: String, value: String, from: LegalDate) = Constant(code, value, from, "a test figure", false)

    /**
     * The law's part of a stored basis, built as a charge run builds it (code → the value in force on the legal date)
     * and hashed as the stored `basis_hash` is: canonical, keys sorted, SHA-256.
     */
    private fun basisHash(codes: List<String>, on: LegalDate, table: List<Constant>): String {
        val canonical = codes.sorted().joinToString(",", "{", "}") { "\"$it\":\"${constantInForce(it, on, table)?.value}\"" }
        return MessageDigest.getInstance("SHA-256").digest("$on|$canonical".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    @Test
    fun `PM-LAW-007 a later-dated row leaves a past period's values and basis hash byte-identical`() {
        val codes = listOf("TEST_MULTIPLIER", "TEST_DAYS")
        val before = listOf(row("TEST_MULTIPLIER", "3", "2020-01-01"), row("TEST_DAYS", "30", "2020-01-01"))
        val past: LegalDate = "2026-03-31"
        val valuesThen = codes.map { constantInForce(it, past, before) }
        val hashThen = basisHash(codes, past, before)

        // the catalogue upgrade: new figures, in force only from a later day
        val after = appendDated(appendDated(before, row("TEST_MULTIPLIER", "5", "2026-04-01")), row("TEST_DAYS", "45", "2027-01-01"))

        assertEquals(valuesThen, codes.map { constantInForce(it, past, after) })
        assertEquals(hashThen, basisHash(codes, past, after))
        // and the new row does take effect from its own day: the hash is not blind to the table
        assertEquals("5", constantInForce("TEST_MULTIPLIER", "2026-04-01", after)?.value)
        assertNotEquals(hashThen, basisHash(codes, "2026-04-01", after))
    }

    @Test
    fun `PM-LAW-007 a later-dated majority leaves the majority a past decision was counted against unchanged`() {
        fun rule(pct: String, from: LegalDate) =
            MajorityRule("TEST_ITEM", pct, Comparison.AT_LEAST, Denominator.TOTAL, from, "a test figure", false, "PM-LAW-007")
        val before = listOf(rule("60", "2020-01-01"))
        val after = before + rule("80", "2026-04-01")
        assertEquals(majorityRuleOn("TEST_ITEM", "2026-03-31", before), majorityRuleOn("TEST_ITEM", "2026-03-31", after))
        assertEquals("TEST_ITEM@2020-01-01", majorityRuleOn("TEST_ITEM", "2026-03-31", after).id)
        assertEquals("80", majorityRuleOn("TEST_ITEM", "2026-04-01", after).thresholdPct)
    }

    @Test
    fun `PM-LAW-007 a later-dated rate leaves a past period's interest and floor unchanged`() {
        val before = listOf(
            row(DEFAULT_INTEREST_RATE_ANNUAL_PCT, "10", "2020-01-01"), row(DEFAULT_INTEREST_DAY_BASIS, "100", "2020-01-01"),
            row(MINIMUM_WAGE_MINOR, "100000", "2020-01-01"), row(FUND_FLOOR_SHARE_PCT, "1", "2020-01-01"),
        )
        val after = appendDated(appendDated(before, row(DEFAULT_INTEREST_RATE_ANNUAL_PCT, "20", "2026-04-01")), row(MINIMUM_WAGE_MINOR, "200000", "2026-04-01"))
        assertEquals(defaultInterestOn(100_000, "2026-03-01", "2026-03-31", before), defaultInterestOn(100_000, "2026-03-01", "2026-03-31", after))
        assertEquals(fundFloorOn("2026-03-31", before), fundFloorOn("2026-03-31", after))
        assertEquals(2_000L, fundFloorOn("2026-04-01", after)?.floorMinor)   // the later row is live from its own day
    }

    /**
     * The shape that makes "in force on the date" well defined: every in-force day a real ISO date (the lookups compare
     * them as text), each key's rows in strictly ascending order — a second row on a day is an edit of history, and
     * which of the two a lookup returns would be an accident of order. Each fault, named; none means the shape holds.
     */
    private fun shapeFaults(table: String, keyed: List<Pair<String, LegalDate>>): List<String> =
        keyed.filter { (_, from) -> runCatching { LocalDate.parse(from).toString() == from }.getOrDefault(false).not() }
            .map { (key, from) -> "$table $key: $from is not a YYYY-MM-DD day" } +
            keyed.groupBy({ it.first }, { it.second })
                .filter { (_, days) -> !days.zipWithNext().all { (a, b) -> a < b } }
                .map { (key, days) -> "$table $key: rows not strictly ascending by day: $days" }

    @Test
    fun `PM-LAW-007 every dated table in the law is append-only in shape`() {
        assertTrue(CONSTANTS.isNotEmpty() && MAJORITY_RULES.isNotEmpty())
        assertEquals(emptyList<String>(), shapeFaults("constants", CONSTANTS.map { it.code to it.inForceFrom }))
        assertEquals(emptyList<String>(), shapeFaults("majorities", MAJORITY_RULES.map { it.itemType to it.inForceFrom }))
    }

    @Test
    fun `PM-LAW-007 the shape guard fires on a second row on one day, on rows out of order and on a malformed day`() {
        assertEquals(1, shapeFaults("t", listOf("X" to "2026-01-01", "X" to "2026-01-01")).size)
        assertEquals(1, shapeFaults("t", listOf("X" to "2026-02-01", "X" to "2026-01-01")).size)
        assertEquals(1, shapeFaults("t", listOf("X" to "2026-1-01")).size)
        assertEquals(emptyList<String>(), shapeFaults("t", listOf("X" to "2026-01-01", "Y" to "2026-01-01", "X" to "2026-02-01")))
        // and the one way to add a row refuses both a second row on a day and an earlier one
        val first = row("TEST_X", "1", "2026-02-01")
        assertTrue(runCatching { appendDated(listOf(first), row("TEST_X", "2", "2026-02-01")) }.isFailure)
        assertTrue(runCatching { appendDated(listOf(first), row("TEST_X", "2", "2026-01-01")) }.isFailure)
    }
}
