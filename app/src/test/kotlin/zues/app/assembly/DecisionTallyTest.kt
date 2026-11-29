package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import zues.law.Comparison
import zues.law.Denominator
import zues.law.MajorityRule
import zues.law.majorityRuleOn
import java.math.BigDecimal
import java.util.UUID

/** The tally, pure: ideal parts against the majority's own denominator, exactly, reported to 2 decimals. */
class DecisionTallyTest {

    private val units = List(4) { UUID.randomUUID() }
    private val parts = units.zip(listOf("40", "30", "20", "10")).associate { (u, p) -> u to BigDecimal(p) }
    private val general = majorityRuleOn("GENERAL", "2026-10-24")

    private fun cast(unit: Int, choice: VoteChoice, weight: String = parts.getValue(units[unit]).toPlainString()) =
        Cast(UUID.randomUUID(), UUID.randomUUID(), units[unit], BigDecimal(weight), choice)

    /** A rule of the law's shape with another denominator and a number of the test's own. */
    private fun ofTotal(threshold: String) = MajorityRule("TEST_TOTAL", threshold, Comparison.MORE_THAN, Denominator.TOTAL, "2026-01-01", "test", true, "PM-VOTE-012")

    @Test
    fun `PM-VOTE-002 an item with no explicit threshold resolves to more than 50 percent of the represented ideal parts and states the denominator`() {
        assertThat(general.denominator).isEqualTo(Denominator.REPRESENTED)
        // 80% represented: 40 for, 40 against — exactly half of represented is not more than half
        val even = tally(listOf(cast(0, VoteChoice.FOR), cast(1, VoteChoice.AGAINST), cast(3, VoteChoice.AGAINST)), parts, BigDecimal("80"), general)
        assertThat(even.passed).isFalse()
        assertThat(even.line).contains("50.00% of represented").contains("more than 50% of represented").endsWith("NOT PASSED")
        // 40 + 10 for of 80 represented: 62.5% of represented, though only 50% of all — passes on its denominator
        val more = tally(listOf(cast(0, VoteChoice.FOR), cast(3, VoteChoice.FOR), cast(1, VoteChoice.AGAINST)), parts, BigDecimal("80"), general)
        assertThat(more.passed).isTrue()
        assertThat(more.line).startsWith("FOR 62.50% of represented (50.00% of total, 80.00% represented)").endsWith("— PASSED")
    }

    @Test
    fun `PM-VOTE-012 a threshold against all ideal parts is never satisfied from the represented subset`() {
        // 60% represented, 45 for: three quarters of represented, but 45% of all — not more than half of total
        val casts = listOf(cast(0, VoteChoice.FOR), cast(2, VoteChoice.AGAINST, "15"), cast(3, VoteChoice.FOR, "5"))
        val total = tally(casts, parts, BigDecimal("60"), ofTotal("50"))
        assertThat(total.forParts).isEqualByComparingTo("45")
        assertThat(total.passed).isFalse()
        assertThat(total.line).contains("45.00% of total").contains("more than 50% of total").endsWith("NOT PASSED")
        assertThat(tally(casts, parts, BigDecimal("60"), general).passed).isTrue()                        // the same votes against represented
        assertThat(tally(casts, parts, BigDecimal("60"), ofTotal("44")).passed).isTrue()
    }

    /**
     * [itemType] against the law's own majority, all the ideal parts represented: FOR at [at] percent passes, FOR at
     * [short] does not — nor when [short] is all that is represented and every vote of it is FOR.
     */
    private fun assertAtLeastOfTotal(itemType: String, rule: String, short: String, at: String) {
        val law = majorityRuleOn(itemType, "2026-11-28")
        assertThat(law.rule).isEqualTo(rule)
        fun tallied(forParts: String, represented: String): Tally {
            val against = BigDecimal(represented) - BigDecimal(forParts)
            val (one, other) = List(2) { UUID.randomUUID() }
            val casts = listOf(
                Cast(UUID.randomUUID(), UUID.randomUUID(), one, BigDecimal(forParts), VoteChoice.FOR),
                Cast(UUID.randomUUID(), UUID.randomUUID(), other, against, VoteChoice.AGAINST),
            ).filter { it.weight.signum() > 0 }      // nobody against when FOR is all that is represented
            return tally(casts, mapOf(one to BigDecimal(forParts), other to against), BigDecimal(represented), law)
        }
        assertThat(tallied(short, "100").passed).describedAs("$itemType at $short%").isFalse()
        val passed = tallied(at, "100")
        assertThat(passed.passed).describedAs("$itemType at $at%").isTrue()
        assertThat(passed.line).contains("at least $at% of total").endsWith("— PASSED")
        assertThat(tallied(short, short).passed).describedAs("$itemType: all of $short% represented").isFalse()   // PM-VOTE-012
    }

    @Test
    fun `PM-VOTE-003 an item typed EXTENSION cannot pass at 99_9 percent of all ideal parts and passes at 100, a unit in thirds among them`() {
        assertAtLeastOfTotal("EXTENSION", "PM-VOTE-003", short = "99.9", at = "100")
        val law = majorityRuleOn("EXTENSION", "2026-11-28")
        val third = "0.333333" to VoteChoice.FOR                                    // × 3 = 0.999999 of the unit
        val unanimous = withUnitHeldIn(third, third, third, rule = law)
        assertThat(unanimous.passed).isTrue()
        assertThat(unanimous.line).isEqualTo("FOR 100.00% of total (100.00% of total, 100.00% represented); threshold at least 100% of total (EXTENSION@2026-09-03) — PASSED")
        assertThat(withUnitHeldIn(third, third, rule = law).passed).isFalse()       // a co-owner's third missing
        // one co-owner of the least share against: 99.99997% of all ideal parts are FOR
        assertThat(withUnitHeldIn("0.5" to VoteChoice.FOR, "0.499999" to VoteChoice.FOR, "0.000001" to VoteChoice.AGAINST, rule = law).passed).isFalse()
    }

    @Test
    fun `PM-VOTE-005 an item typed USEFUL_EXPENSE or CREDIT fails at 74_9 percent of all ideal parts and passes at 75`() {
        listOf("USEFUL_EXPENSE", "CREDIT").forEach { assertAtLeastOfTotal(it, "PM-VOTE-005", short = "74.9", at = "75") }
    }

    @Test
    fun `PM-VOTE-007 an item typed MAJOR_REPAIR, MAJOR_RENEWAL or ENERGY_EFFICIENCY fails at 50_9 percent of all ideal parts and passes at 51`() {
        listOf("MAJOR_REPAIR", "MAJOR_RENEWAL", "ENERGY_EFFICIENCY").forEach { assertAtLeastOfTotal(it, "PM-VOTE-007", short = "50.9", at = "51") }
    }

    @Test
    fun `PM-VOTE-011 the tally is on ideal parts, reported to 2 decimals, a unit capped at its own parts, and decided on the exact numbers`() {
        // three co-owners of the 30% unit at a third each: 10.0001 × 3 rounds to a hair over the unit — it counts 30
        val thirds = List(3) { cast(1, VoteChoice.FOR, "10.0001") }
        val result = tally(thirds + cast(2, VoteChoice.AGAINST) + cast(3, VoteChoice.ABSTAIN), parts, BigDecimal("60"), general)
        assertThat(listOf(result.forParts, result.againstParts, result.abstainParts).map { it.stripTrailingZeros().toPlainString() }).containsExactly("30", "20", "10")
        assertThat(result.passed).isFalse()                                                             // 30 of 60: half, not more
        assertThat(result.line).startsWith("FOR 50.00% of represented (30.00% of total, 60.00% represented)")
        // 30.0001 of 60 reports as 50.00% yet is more than half: the decision is the exact one
        val hair = tally(listOf(cast(1, VoteChoice.FOR, "20"), cast(2, VoteChoice.FOR, "10.0001")), parts, BigDecimal("60"), general)
        assertThat(hair.passed).isTrue()
        assertThat(hair.line).contains("50.00% of represented")
        // a share of a third of a unit is kept exactly in the sum, past four decimals
        assertThat(tally(listOf(cast(3, VoteChoice.FOR, "3.333333")), parts, BigDecimal("60"), general).forParts).isEqualByComparingTo("3.333333")
    }

    /** All the ideal parts, no rounding to hide behind: a rule of the test's own at the whole of TOTAL. */
    private val allOfTotal = MajorityRule("TEST_ALL", "100", Comparison.AT_LEAST, Denominator.TOTAL, "2026-01-01", "test", true, "PM-VOTE-011")

    /** The [share]s of the unit of 30 parts cast [choice], as the book weighs them, with every other unit FOR whole. */
    private fun withUnitHeldIn(vararg shares: Pair<String, VoteChoice>, rule: MajorityRule = allOfTotal) = tally(
        listOf(cast(0, VoteChoice.FOR), cast(2, VoteChoice.FOR), cast(3, VoteChoice.FOR)) +
            shares.map { (share, choice) -> cast(1, choice, (BigDecimal("30") * BigDecimal(share)).toPlainString()) },
        parts, BigDecimal("100"), rule,
    )

    @Test
    fun `PM-VOTE-011 a unit in thirds voted whole counts its whole ideal parts against all of them`() {
        val third = "0.333333" to VoteChoice.FOR                                    // × 3 = 0.999999 of the unit
        val unanimous = withUnitHeldIn(third, third, third)
        assertThat(unanimous.forParts).isEqualByComparingTo("100")
        assertThat(unanimous.passed).isTrue()
        assertThat(unanimous.line).isEqualTo("FOR 100.00% of total (100.00% of total, 100.00% represented); threshold at least 100% of total (TEST_ALL@2026-01-01) — PASSED")
        // AGAINST and ABSTAIN count a unit voted whole the same way
        for (choice in listOf(VoteChoice.AGAINST, VoteChoice.ABSTAIN)) {
            val tallied = withUnitHeldIn("0.333333" to choice, "0.333333" to choice, "0.333333" to choice)
            assertThat(if (choice == VoteChoice.AGAINST) tallied.againstParts else tallied.abstainParts).isEqualByComparingTo("30")
            assertThat(tallied.passed).isFalse()
        }
    }

    @Test
    fun `PM-VOTE-011 a shortfall beyond the rounding of the stored shares counts as it is`() {
        val third = "0.333333" to VoteChoice.FOR
        assertThat(withUnitHeldIn(third, third).forParts).isEqualByComparingTo("89.99998")                                   // a co-owner's third missing
        assertThat(withUnitHeldIn(third, third).passed).isFalse()
        assertThat(withUnitHeldIn(third, third).line).isEqualTo("FOR 90.00% of total (90.00% of total, 100.00% represented); threshold at least 100% of total (TEST_ALL@2026-01-01) — NOT PASSED")
        // at the bound and one unit of the last decimal past it: two votes are off by 0.000001 of the unit at most
        assertThat(withUnitHeldIn("0.5" to VoteChoice.FOR, "0.499999" to VoteChoice.FOR).passed).isTrue()
        val past = withUnitHeldIn("0.5" to VoteChoice.FOR, "0.499998" to VoteChoice.FOR)
        assertThat(past.forParts).isEqualByComparingTo("99.99994")
        assertThat(past.passed).isFalse()
        // three votes are off by 0.0000015 of the unit at most, and the bound is exact: 0.0000010001 is past two votes'
        assertThat(withUnitHeldIn(third, third, "0.333332" to VoteChoice.FOR).passed).isFalse()
        assertThat(withUnitHeldIn("0.5" to VoteChoice.FOR, "0.4999989999" to VoteChoice.FOR).passed).isFalse()
        // a co-owner of the least share against: the unit was not voted whole
        val dissent = withUnitHeldIn("0.5" to VoteChoice.FOR, "0.499999" to VoteChoice.FOR, "0.000001" to VoteChoice.AGAINST)
        assertThat(dissent.forParts).isEqualByComparingTo("99.99997")
        assertThat(dissent.passed).isFalse()
    }

    @Test
    fun `PM-VOTE-011 a unit in sixths is still capped at its own ideal parts`() {
        val sixths = withUnitHeldIn(*Array(6) { "0.166667" to VoteChoice.FOR })     // × 6 = 1.000002 of the unit
        assertThat(sixths.forParts).isEqualByComparingTo("100")
        assertThat(sixths.passed).isTrue()
    }

    @Test
    fun `PM-VOTE-011 against the represented parts a unit in thirds counts as stored, so a half against a half does not pass`() {
        val (inThirds, whole) = List(2) { UUID.randomUUID() }
        val half = BigDecimal("50")
        val thirds = List(3) { Cast(UUID.randomUUID(), UUID.randomUUID(), inThirds, half * BigDecimal("0.333333"), VoteChoice.FOR) }
        val represented = half + thirds.fold(BigDecimal.ZERO) { sum, it -> sum + it.weight }      // weighed from the same shares
        val tie = tally(thirds + Cast(UUID.randomUUID(), UUID.randomUUID(), whole, half, VoteChoice.AGAINST), mapOf(inThirds to half, whole to half), represented, general)
        assertThat(tie.forParts).isEqualByComparingTo("49.99995")
        assertThat(tie.passed).isFalse()
    }

    @Test
    fun `PM-VOTE-011 the rounding tolerated is that of the share's column`() {
        val migrations = checkNotNull(javaClass.getResource("/db/migration")) { "the migrations are on the classpath" }
        val columns = java.io.File(migrations.toURI()).listFiles().orEmpty().flatMap { f ->
            Regex("""(?m)^\s*share\s+numeric\((\d+),(\d+)\)""").findAll(f.readText()).map { it.groupValues[2].toInt() } +
                Regex("""(?i)ALTER COLUMN share TYPE""").findAll(f.readText()).map { -1 }
        }
        assertThat(columns).containsOnly(6)
    }
}
