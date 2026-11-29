package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import zues.app.registry.Holding
import zues.law.majorityRuleOn
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Where a decision stands, pure: PROVISIONAL until the absentee window and the time to seek annulment have closed. */
class DecisionStandingTest {

    @Test
    fun `PM-VOTE-013 a decision is PROVISIONAL until day 7 after its sitting closes - rolled off a weekend`() {
        val monday = standing("2026-11-02", null, "2026-11-09")
        assertThat(monday.absenteeCloses).isEqualTo("2026-11-09")                         // day 7 is a Monday
        assertThat(monday.status).isEqualTo("PROVISIONAL")
        assertThat(standing("2026-11-14", null, "2026-11-22").absenteeCloses).isEqualTo("2026-11-23")   // day 7 a Saturday → Monday
        // day 7 long closed, but the protocol not posted: no countdown starts, and nothing becomes final
        val unposted = standing("2026-11-02", null, "2027-11-02")
        assertThat(unposted.status).isEqualTo("PROVISIONAL")
        assertThat(unposted.annulmentCloses).isNull()
        assertThat(unposted.finalOn).isNull()
    }

    @Test
    fun `PM-GA-023 a decision shows its countdown from the protocol's posting and is FINAL the day after the 30 days`() {
        val posted = standing("2026-11-02", "2026-11-03", "2026-12-03")
        assertThat(posted.annulmentCloses).isEqualTo("2026-12-03")                        // 30 days after the posting, a Thursday
        assertThat(posted.finalOn).isEqualTo("2026-12-04")
        assertThat(posted.status).isEqualTo("PROVISIONAL")                                // the last day to seek annulment
        assertThat(standing("2026-11-02", "2026-11-03", "2026-12-04").status).isEqualTo("FINAL")
        // posted on 2026-11-24: day 30 is Christmas Eve, a holiday → rolled past Christmas to the next working day
        val christmas = standing("2026-11-23", "2026-11-24", "2026-12-28")
        assertThat(christmas.annulmentCloses).isEqualTo("2026-12-28")
        assertThat(christmas.status).isEqualTo("PROVISIONAL")
        assertThat(standing("2026-11-23", "2026-11-24", "2026-12-29").status).isEqualTo("FINAL")
        // a posting before the sitting would end the 30 days inside the absentee window: not a posting
        assertThatThrownBy { standing("2026-11-02", "2026-10-01", "2026-12-04") }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `PM-VOTE-013 an item tagged for absentee ballots stays PROVISIONAL until they are merged, after day 7 - then FINAL on the later of the two days`() {
        val unmerged = standing("2026-11-02", "2026-11-03", "2027-11-02", eligible = true)
        assertThat(unmerged.status).isEqualTo("PROVISIONAL")
        assertThat(unmerged.finalOn).isNull()
        assertThat(standing("2026-11-02", "2026-11-03", "2026-12-04", eligible = true, mergedOn = "2026-11-10").status).isEqualTo("FINAL")
        val late = standing("2026-11-02", "2026-11-03", "2026-12-04", eligible = true, mergedOn = "2026-12-10")
        assertThat(late.finalOn).isEqualTo("2026-12-10")
        assertThat(late.status).isEqualTo("PROVISIONAL")
        // a merge on day 7 itself, or on an item not tagged, is not a merge
        assertThatThrownBy { standing("2026-11-02", null, "2026-11-09", eligible = true, mergedOn = "2026-11-09") }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { standing("2026-11-02", null, "2026-11-10", eligible = false, mergedOn = "2026-11-10") }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `PM-GA-023 an eligible item merged before the 30 days close is FINAL the day after them, not before`() {
        val merged = standing("2026-11-02", "2026-11-03", "2026-12-03", eligible = true, mergedOn = "2026-11-10")
        assertThat(merged.finalOn).isEqualTo("2026-12-04")
        assertThat(merged.status).isEqualTo("PROVISIONAL")
    }

    private val unit = UUID.randomUUID()
    private val other = UUID.randomUUID()
    private val owners = List(3) { UUID.randomUUID() }
    private val half = "50"
    private val third = "0.333333"
    private val weight = (BigDecimal(half) * BigDecimal(third)).toPlainString()             // 16.66665, × 3 = 49.99995
    private fun held(party: UUID, unit: UUID, share: String) = Holding(party, unit, "OWN", share, half, (BigDecimal(half) * BigDecimal(share)).toPlainString(), "DECLARED")
    private val whole = UUID.randomUUID()
    private val book = owners.map { held(it, unit, third) } + held(whole, other, "1")
    private fun line(party: UUID, unit: UUID, parts: String) = "$party $unit $parts of $half by ${UUID.randomUUID()} IN_PERSON -"
    private fun ballot(party: UUID, unit: UUID, weight: String) = AbsenteeBallot(
        UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), party, unit, BigDecimal(weight),
        "FOR", "HANDWRITTEN", "d", "ab".repeat(32), LocalDate.parse("2026-11-03"), UUID.randomUUID(), "i", "s", Instant.EPOCH,
    )

    @Test
    fun `PM-GA-017 an absent owner's ballot adds their parts to the represented share`() {
        val present = listOf(line(owners[0], unit, weight))
        val merged = representedWithBallots(present, listOf(ballot(whole, other, half), ballot(owners[1], unit, weight)), book)
        assertThat(merged.byUnit.getValue(unit)).isEqualByComparingTo("33.3333")
        assertThat(merged.total).isEqualByComparingTo("83.3333")
        assertThat(merged.rounded).isEmpty()                                                 // the third co-owner is missing
        assertThat(representedWithBallots(present, emptyList(), book).total).isEqualByComparingTo("16.66665")
    }

    @Test
    fun `PM-VOTE-013 the merge rounds its represented share and its votes alike - a unit whole between those present and the ballots, capped at its parts`() {
        val present = listOf(line(owners[0], unit, weight), line(whole, other, half))
        val absent = listOf(ballot(owners[1], unit, weight), ballot(owners[2], unit, weight))
        val merged = representedWithBallots(present, absent, book)
        assertThat(merged.total).isEqualByComparingTo("100")
        assertThat(merged.rounded).containsExactly(unit)
        val parts = book.associate { it.unitId to BigDecimal(it.unitIdealParts) }
        fun cast(party: UUID, unit: UUID, weight: String, choice: VoteChoice) = Cast(UUID.randomUUID(), party, unit, BigDecimal(weight), choice)
        for ((ofThirds, ofWhole) in listOf(VoteChoice.FOR to VoteChoice.AGAINST, VoteChoice.AGAINST to VoteChoice.FOR)) {
            val tie = tally(owners.map { cast(it, unit, weight, ofThirds) } + cast(whole, other, half, ofWhole), parts, merged, majorityRuleOn("GENERAL", "2026-11-02"))
            assertThat(tie.forParts).isEqualByComparingTo("50")
            assertThat(tie.passed).isFalse()
        }
        // sixths, rounded up: 50.0001 if simply added
        val six = List(6) { UUID.randomUUID() }
        val sixths = six.map { held(it, unit, "0.166667") }
        assertThat(representedWithBallots(emptyList(), six.map { ballot(it, unit, "8.33335") }, sixths).total).isEqualByComparingTo("50")
        // a unit the book no longer has that day keeps the parts it was weighed with, as stored; its own line's parts cap it
        assertThat(representedWithBallots(listOf(line(owners[0], unit, weight)), emptyList(), emptyList()).total).isEqualByComparingTo("16.66665")
        assertThat(representedWithBallots(listOf(line(whole, unit, "50.00001")), emptyList(), emptyList()).total).isEqualByComparingTo("50")
        // and a present unit the book has now counts no more than the parts the votes are capped at
        assertThat(representedWithBallots(listOf(line(whole, unit, half)), emptyList(), listOf(Holding(whole, unit, "OWN", "1", "40", "40", "DECLARED"))).total).isEqualByComparingTo("40")
        assertThatThrownBy { representedWithBallots(emptyList(), listOf(ballot(whole, UUID.randomUUID(), half)), book) }.isInstanceOf(IllegalStateException::class.java)
    }

    @Test
    fun `PM-VOTE-013 the merge reads those present off the decision's basis, or off its sitting's when the decision was stored before it named them`() {
        val held = line(owners[0], unit, weight)
        val late = line(owners[1], unit, weight) + " whole"
        val sitting = "sitting 1 on 2026-11-02 against a threshold: 16.66665\n$held"
        val vote = "${owners[0]} $unit 16.66665 FOR by ${UUID.randomUUID()}"
        assertThat(presentAtTheClose("item X: PASSED\n$vote\npresent $held\npresent $late", sitting)).containsExactly(held, late)
        assertThat(presentAtTheClose("item X: PASSED\n$vote", sitting)).containsExactly(held)
        assertThat(representedWithBallots(listOf(held, late), emptyList(), book).total).isEqualByComparingTo("33.3333")
    }
}
