package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import zues.app.registry.Holding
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

    /** The book the [casts] come from: each party one title in their unit, for what they cast. */
    private fun bookOf(casts: List<Cast>, unitParts: Map<UUID, BigDecimal>) =
        casts.map { Holding(it.partyId, it.unitId, "OWN", "-", unitParts.getValue(it.unitId).toPlainString(), it.weight.toPlainString(), "DECLARED") }

    /** A tally whose represented share is [total], none of it the cast units' own: no unit of theirs is represented whole. */
    private fun tally(casts: List<Cast>, unitParts: Map<UUID, BigDecimal>, total: BigDecimal, rule: MajorityRule) = tally(casts, bookOf(casts, unitParts), Represented(mapOf(UUID.randomUUID() to total)), rule)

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
    fun `PM-VOTE-008 a vote rejecting a NECESSARY work order is flagged unlawful and blocked from becoming a decision`() {
        val repair = majorityRuleOn("MAJOR_REPAIR", "2026-12-07")
        fun item(reason: String?) = AgendaItem(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 1, "Ремонт на покрива", "MAJOR_REPAIR", repair.id, necessaryReason = reason)
        val necessary = item("покривът тече в два апартамента")
        // 40 FOR, 30 AGAINST, all represented: short of the works majority — the same tally as any other item's, NOT PASSED
        val short = tally(listOf(cast(0, VoteChoice.FOR), cast(1, VoteChoice.AGAINST)), parts, BigDecimal(100), repair)
        assertThat(short.passed).isFalse()
        assertThat(short.line).endsWith("NOT PASSED")
        org.assertj.core.api.Assertions.assertThatThrownBy { notRefusingNecessary(necessary, short.passed) }
            .isInstanceOf(NecessaryNotRefusable::class.java).isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("a necessary and urgent expense cannot be refused (PM-VOTE-008)").hasMessageContaining(necessary.id.toString())
        // the majority is not changed: 40 + 30 + 20 FOR passes it, and the necessary item closes as any other
        val enough = tally(listOf(cast(0, VoteChoice.FOR), cast(1, VoteChoice.FOR), cast(2, VoteChoice.FOR)), parts, BigDecimal(100), repair)
        assertThat(enough.passed).isTrue()
        notRefusingNecessary(necessary, enough.passed)
        // Rule: PM-SEC-010 — a stored item holds its reason sealed alone, and is refused the same
        val stored = necessary.copy(necessaryReason = null, necessaryReasonSealed = ByteArray(40))
        org.assertj.core.api.Assertions.assertThatThrownBy { notRefusingNecessary(stored, short.passed) }.hasMessageContaining("PM-VOTE-008")
        // an item not marked necessary may be refused
        notRefusingNecessary(item(null), short.passed)
    }

    @Test
    fun `PM-VOTE-006 the respondent's ideal parts are removed from both numerator and denominator`() {
        val law = majorityRuleOn("EXPULSION", "2026-12-06")
        val owners = List(4) { UUID.randomUUID() }                       // owner i holds unit i whole: 40, 30, 20, 10
        val book = owners.indices.map { Holding(owners[it], units[it], "OWN", "1", parts.getValue(units[it]).toPlainString(), parts.getValue(units[it]).toPlainString(), "DECLARED") }
        val respondent = setOf(owners[3])
        fun vote(vararg forUnits: Int) = forUnits.map { Cast(UUID.randomUUID(), owners[it], units[it], parts.getValue(units[it]), VoteChoice.FOR) }
        val all = Represented(mapOf(UUID.randomUUID() to BigDecimal(100)))
        // 70 FOR of the 90 left: 77.78% — passes; counted against all 100 it would be 70%, and fail
        val out = tally(vote(0, 1), book, all, law, respondent)
        assertThat(out.passed).isTrue()
        assertThat(out.line).isEqualTo(
            "FOR 77.78% of total (70.00% of total, 100.00% represented), the respondent's 10.00% excluded from both sides (PM-VOTE-006); " +
                "threshold at least 75% of total (EXPULSION@2026-09-03) — PASSED",
        )
        assertThat(tally(vote(0, 1), book, all, law).passed).isFalse()   // the same votes, nobody excluded
        // the respondent's own FOR counts for nothing: 60 of 90 is 66.67%, not the 70 of 90 it would be with theirs
        val theirs = tally(vote(0, 2, 3), book, all, law, respondent)
        assertThat(theirs.forParts).isEqualByComparingTo("60")
        assertThat(theirs.passed).isFalse()
        // a co-owner's half leaves with them; the other half still decides: unit 0 halved, 20 + 30 + 20 FOR of 80 = 87.5%
        val halves = listOf(owners[0], UUID.randomUUID()).map { Holding(it, units[0], "OWN", "0.5", "40", "20", "DECLARED") }
        val coOwned = halves + book.drop(1)
        val coOwnerFor = listOf(Cast(UUID.randomUUID(), halves[1].partyId, units[0], BigDecimal(20), VoteChoice.FOR)) + vote(1, 2)
        val half = tally(coOwnerFor, coOwned, all, law, setOf(owners[0]))
        assertThat(half.forParts).isEqualByComparingTo("70")
        assertThat(half.line).startsWith("FOR 87.50% of total").contains("the respondent's 20.00% excluded")
        // an exclusion against the represented subset is refused: no rule asks for one
        assertThat(runCatching { tally(vote(0), book, all, general, respondent) }.exceptionOrNull()).isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("an exclusion is counted against all the ideal parts")
    }

    @Test
    fun `PM-VOTE-007 an item typed MAJOR_REPAIR, MAJOR_RENEWAL or ENERGY_EFFICIENCY fails at 50_9 percent of all ideal parts and passes at 51`() {
        listOf("MAJOR_REPAIR", "MAJOR_RENEWAL", "ENERGY_EFFICIENCY").forEach { assertAtLeastOfTotal(it, "PM-VOTE-007", short = "50.9", at = "51") }
    }

    @Test
    fun `PM-VOTE-004 an item typed COMMON_PART_USE_RIGHT fails at 99_99 percent of all ideal parts and passes at 100`() {
        assertAtLeastOfTotal("COMMON_PART_USE_RIGHT", "PM-VOTE-004", short = "99.99", at = "100")   // TODO(legal): PM-VOTE-004
    }

    @Test
    fun `PM-VOTE-010 debt relief needs at least 75 percent of all ideal parts and the split of running costs at least 51`() {
        assertAtLeastOfTotal("DEBT_RELIEF", "PM-VOTE-010", short = "74.99", at = "75")                // TODO(legal): PM-VOTE-010
        assertAtLeastOfTotal("RUNNING_COST_SPLIT", "PM-VOTE-010", short = "50.99", at = "51")
    }

    @Test
    fun `PM-VOTE-010 BOARD_ELECTION and every type of art 17 para 2 point 6 or 7 fails at 50 percent of all ideal parts and passes above it`() {
        for (type in listOf("BOARD_ELECTION", "MAINTENANCE_OUTSOURCING", "ADVERTISING", "DISTRICT_HEATING_OR_GAS", "UTILITY_OR_EV_CHARGING")) {
            val law = majorityRuleOn(type, "2026-11-28")
            assertThat(law.denominator).describedAs(type).isEqualTo(Denominator.TOTAL)
            val (one, other) = List(2) { UUID.randomUUID() }
            fun tallied(forParts: String, represented: String) = BigDecimal(represented).minus(BigDecimal(forParts)).let { against ->
                val casts = listOf(Cast(UUID.randomUUID(), UUID.randomUUID(), one, BigDecimal(forParts), VoteChoice.FOR)) +
                    listOfNotNull(Cast(UUID.randomUUID(), UUID.randomUUID(), other, against, VoteChoice.AGAINST).takeIf { against.signum() > 0 })
                tally(casts, mapOf(one to BigDecimal(forParts), other to against), BigDecimal(represented), law)
            }
            assertThat(tallied("50", "100").passed).describedAs("$type at 50%").isFalse()
            assertThat(tallied("50.01", "100").passed).describedAs("$type at 50.01%").isTrue()
            assertThat(tallied("50", "50").passed).describedAs("$type: all of 50% represented").isFalse()   // PM-VOTE-012
        }
    }

    @Test
    fun `PM-VOTE-010 letting common parts is counted on the represented parts - more than half of 60 percent represented passes`() {
        val law = majorityRuleOn("COMMON_PART_LETTING", "2026-11-28")
        assertThat(law.denominator).isEqualTo(Denominator.REPRESENTED)
        val casts = listOf(cast(1, VoteChoice.FOR), cast(2, VoteChoice.AGAINST), cast(3, VoteChoice.AGAINST))   // 30 for, 30 against of 60
        assertThat(tally(casts, parts, BigDecimal("60"), law).passed).isFalse()
        val more = listOf(cast(1, VoteChoice.FOR), cast(3, VoteChoice.FOR), cast(2, VoteChoice.AGAINST))        // 40 of 60: 40% of all
        assertThat(tally(more, parts, BigDecimal("60"), law).passed).isTrue()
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

    private val half = "50"
    private val shared = UUID.randomUUID()
    private val single = UUID.randomUUID()
    private val holder = UUID.randomUUID()

    /**
     * A 50% unit held in [shares], the co-owners at [absent] not present, against a 50% unit in one hand: what is
     * represented, and the tally of the shared unit's votes ([choices], in order; null votes not) against the other's [ofSingle].
     */
    private fun halves(shares: List<String>, choices: List<VoteChoice?>, ofSingle: VoteChoice?, absent: Set<Int> = emptySet()): Pair<Represented, Tally> {
        val book = shares.map { Holding(UUID.randomUUID(), shared, "OWN", it, half, (BigDecimal(half) * BigDecimal(it)).toPlainString(), "DECLARED") } +
            Holding(holder, single, "OWN", "1", half, half, "DECLARED")
        val present = book.filterIndexed { n, _ -> n !in absent }
        val of = represented(present.map { Part(it.partyId, it.unitId, BigDecimal(it.idealParts), BigDecimal(it.unitIdealParts)) }, book)
        val casts = book.zip(choices + ofSingle).mapNotNull { (it, choice) -> choice?.let { c -> Cast(UUID.randomUUID(), it.partyId, it.unitId, BigDecimal(it.idealParts), c) } }
        return of to tally(casts, book, of, general)
    }
    private val thirds = List(3) { "0.333333" }

    /**
     * A 50% unit whose titles are [titles], owner to share, voted FOR by [voters] — one vote each, for all their titles —
     * and a 50% unit in one hand voted [ofSingle]: tallied against [rule], the owners in [present] represented.
     */
    private fun titled(titles: List<Pair<UUID, String>>, voters: Set<UUID>, rule: MajorityRule, ofSingle: VoteChoice = VoteChoice.FOR, present: Set<UUID> = titles.map { it.first }.toSet()): Tally {
        val book = titles.map { (party, share) -> Holding(party, shared, "OWN", share, half, (BigDecimal(half) * BigDecimal(share)).toPlainString(), "DECLARED") } +
            Holding(holder, single, "OWN", "1", half, half, "DECLARED")
        val of = represented(book.filter { it.partyId in present + holder }.map { Part(it.partyId, it.unitId, BigDecimal(it.idealParts), BigDecimal(it.unitIdealParts)) }, book)
        val casts = book.filter { it.partyId in voters + holder }.groupBy { it.partyId to it.unitId }.map { (who, held) ->
            Cast(UUID.randomUUID(), who.first, who.second, held.fold(BigDecimal.ZERO) { sum, it -> sum + BigDecimal(it.idealParts) }, if (who.second == single) ofSingle else VoteChoice.FOR)
        }
        return tally(casts, book, of, rule)
    }
    private val one = UUID.randomUUID()
    private val another = UUID.randomUUID()

    @Test
    fun `PM-VOTE-011 one vote cast for several titles in a unit counts it whole within the rounding of every title`() {
        val inThirds = thirds.map { one to it }                                     // one party, three titles, one vote of 0.999999 of the unit
        val unanimous = titled(inThirds, setOf(one), allOfTotal)
        assertThat(unanimous.forParts).isEqualByComparingTo("100")
        assertThat(unanimous.line).isEqualTo("FOR 100.00% of total (100.00% of total, 100.00% represented); threshold at least 100% of total (TEST_ALL@2026-01-01) — PASSED")
        // two owners' votes for twelve twelfths, 0.999996 of the unit
        assertThat(titled(List(12) { (if (it < 7) one else another) to "0.083333" }, setOf(one, another), allOfTotal).passed).isTrue()
        // against the represented parts the one vote is the half it is represented with: a half against a half never passes
        val tie = titled(inThirds, setOf(one), general, VoteChoice.AGAINST)
        assertThat(listOf(tie.forParts, tie.againstParts)).allSatisfy { assertThat(it).isEqualByComparingTo("50") }
        assertThat(tie.passed).isFalse()
        // at the bound of two titles, and one unit of the last decimal past it
        assertThat(titled(listOf(one to "0.5", one to "0.499999"), setOf(one), allOfTotal).passed).isTrue()
        val past = titled(listOf(one to "0.5", one to "0.499998"), setOf(one), allOfTotal)
        assertThat(past.forParts).isEqualByComparingTo("99.9999")
        assertThat(past.passed).isFalse()
    }

    @Test
    fun `PM-VOTE-011 a co-owner who did not vote is never rounded in, whatever the titles of those who did`() {
        // the least share not voted, within the rounding of three titles and of two: present or absent, it counts as stored
        for (titles in listOf(listOf(one to "0.5", one to "0.499999", another to "0.000001"), listOf(one to "0.999999", another to "0.000001"))) {
            val short = titled(titles, setOf(one), allOfTotal)
            assertThat(short.forParts).isEqualByComparingTo("99.99995")
            assertThat(short.passed).isFalse()
            assertThat(titled(titles, setOf(one), general, VoteChoice.AGAINST).forParts).isEqualByComparingTo("49.99995")
            assertThat(titled(titles, setOf(one), general, VoteChoice.AGAINST, present = setOf(one)).forParts).isEqualByComparingTo("49.99995")
        }
        // nor is one who voted otherwise: a unit split between choices counts each as stored
        val split = listOf(one to "0.5", one to "0.499999", another to "0.000001").map { (party, share) -> Holding(party, shared, "OWN", share, half, (BigDecimal(half) * BigDecimal(share)).toPlainString(), "DECLARED") }
        val casts = listOf(one to "49.99995", another to "0.00005").map { (party, weight) -> Cast(UUID.randomUUID(), party, shared, BigDecimal(weight), if (party == one) VoteChoice.FOR else VoteChoice.AGAINST) }
        val tallied = tally(casts, split, Represented(mapOf(shared to BigDecimal(half))), allOfTotal)
        assertThat(listOf(tallied.forParts, tallied.againstParts).map { it.stripTrailingZeros().toPlainString() }).containsExactly("49.99995", "0.00005")
        // though every owner the book has voted one way: the votes are not all one choice
        assertThat(tally(casts, split.take(2), Represented(mapOf(shared to BigDecimal(half))), allOfTotal).forParts).isEqualByComparingTo("49.99995")
        // both voting, it is whole
        assertThat(titled(listOf(one to "0.999998", another to "0.000001"), setOf(one, another), allOfTotal).passed).isTrue()
    }

    @Test
    fun `PM-ORG-005 one vote for six titles rounded up counts no more than the unit's ideal parts`() {
        val sixths = titled(List(6) { one to "0.166667" }, setOf(one), allOfTotal)  // × 6 = 1.000002 of the unit
        assertThat(sixths.forParts).isEqualByComparingTo("100")
    }

    @Test
    fun `PM-VOTE-002 a half against a half never passes, whichever half is held in thirds`() {
        for ((ofThirds, ofSingle) in listOf(VoteChoice.FOR to VoteChoice.AGAINST, VoteChoice.AGAINST to VoteChoice.FOR)) {
            val (of, tie) = halves(thirds, List(3) { ofThirds }, ofSingle)
            assertThat(of.total).isEqualByComparingTo("100")
            assertThat(of.rounded).containsExactly(shared)
            assertThat(listOf(tie.forParts, tie.againstParts)).allSatisfy { assertThat(it).isEqualByComparingTo("50") }
            assertThat(tie.passed).isFalse()
            assertThat(tie.line).isEqualTo("FOR 50.00% of represented (50.00% of total, 100.00% represented); threshold more than 50% of represented (GENERAL@2009-01-01) — NOT PASSED")
        }
        // present, not voting: the half in one hand is still no more than half of what is represented
        assertThat(halves(thirds, List(3) { null }, VoteChoice.FOR).second.passed).isFalse()
        // both halves FOR are all that is represented, and no more
        val (of, unanimous) = halves(thirds, List(3) { VoteChoice.FOR }, VoteChoice.FOR)
        assertThat(unanimous.forParts).isEqualByComparingTo(of.total)
        assertThat(unanimous.line).startsWith("FOR 100.00% of represented")
    }

    @Test
    fun `PM-VOTE-011 against the represented parts a unit voted one way counts whole only where it is represented whole`() {
        // a co-owner of the least share absent: the two present vote the unit as stored, for all that is represented of it
        val (of, tallied) = halves(listOf("0.5", "0.499999", "0.000001"), listOf(VoteChoice.FOR, VoteChoice.FOR, null), VoteChoice.AGAINST, absent = setOf(2))
        assertThat(of.total).isEqualByComparingTo("99.99995")
        assertThat(of.rounded).isEmpty()
        assertThat(tallied.forParts).isEqualByComparingTo("49.99995")
        assertThat(tallied.passed).isFalse()
        // a co-owner's third that did not vote, and one that voted otherwise, count as stored though the unit is represented whole
        assertThat(halves(thirds, listOf(VoteChoice.FOR, VoteChoice.FOR, null), VoteChoice.AGAINST).second.forParts).isEqualByComparingTo("33.3333")
        assertThat(halves(thirds, listOf(VoteChoice.FOR, VoteChoice.FOR, VoteChoice.ABSTAIN), VoteChoice.AGAINST).second.forParts).isEqualByComparingTo("33.3333")
        // a unit not represented at all is not counted whole
        val none = tally(thirds.map { Cast(UUID.randomUUID(), UUID.randomUUID(), shared, BigDecimal(half) * BigDecimal(it), VoteChoice.FOR) }, mapOf(shared to BigDecimal(half)), BigDecimal(half), general)
        assertThat(none.forParts).isEqualByComparingTo("49.99995")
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
