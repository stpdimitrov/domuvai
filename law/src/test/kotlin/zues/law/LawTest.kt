package zues.law

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LawTest {

    private val on: LegalDate = "2026-09-13"

    @Test
    fun `PM-SYS-002 a constant resolves at the legal date, not today`() {
        assertEquals(1.95583, numberOn("EUR_BGN_RATE", "2026-06-01"), 1e-9)
        // the euro rate is not in force before adoption on 2026-01-01
        assertThrows(NoSuchElementException::class.java) { numberOn("EUR_BGN_RATE", "2025-12-31") }
    }

    @Test
    fun `PM-SYS-001 an unknown constant stops rather than guessing`() {
        val ex = assertThrows(NoSuchElementException::class.java) { numberOn("NOT_A_REAL_CONSTANT", on) }
        assertTrue(ex.message!!.contains("stop and ask"))
    }

    @Test
    fun `PM-FEE-006 the absence number is unconfirmed and comes from configuration`() {
        val c = constantOn("ABSENCE_EXEMPTION_DAYS", on)
        assertFalse(c.verified)
        assertNotNull(c.todoLegal)
        assertTrue(unverified().map { it.code }.contains("ABSENCE_EXEMPTION_DAYS"))
    }

    @Test
    fun `PM-FEE-007 the absence-declaration grace window is unconfirmed and comes from configuration`() {
        val c = constantOn("ABSENCE_DECLARATION_GRACE_DAYS", on)
        assertFalse(c.verified)
        assertNotNull(c.todoLegal)
        assertTrue(unverified().map { it.code }.contains("ABSENCE_DECLARATION_GRACE_DAYS"))
    }

    @Test
    fun `PM-DEBT-002 the default payment term is fourteen days and confirmed`() {
        val c = constantOn("PAYMENT_TERM_DAYS", on)
        assertTrue(c.verified)
        assertEquals(14.0, numberOn("PAYMENT_TERM_DAYS", on))
    }

    @Test
    fun `PM-FEE-004 the repair fund is fixed to ideal parts and management defaults per person`() {
        assertEquals(AllocationKey.BY_IDEAL_PARTS, defaultKey(CostStream.REPAIR_FUND))
        assertEquals(AllocationKey.PER_PERSON, defaultKey(CostStream.MANAGEMENT))
        assertFalse(keyIsChangeableByAssembly(CostStream.REPAIR_FUND))
        assertTrue(keyIsChangeableByAssembly(CostStream.MANAGEMENT))
    }

    @Test
    fun `PM-GOV-004 the board's and the manager's mandate is at most 2 years, a confirmed figure, in force since the statute`() {
        assertEquals("2", constantOn("MANDATE_TERM_YEARS", "2009-01-01").value)
        assertEquals("2", constantOn("MANDATE_TERM_YEARS", "2026-10-11").value)
        assertEquals("PM-GOV-004", constantOn("MANDATE_TERM_YEARS", "2026-10-11").rule)
        assertTrue(constantOn("MANDATE_TERM_YEARS", "2026-10-11").verified)
        assertTrue(runCatching { constantOn("MANDATE_TERM_YEARS", "2008-12-31") }.isFailure)   // no term before the statute: stop and ask
    }

    @Test
    fun `PM-GOV-003 a management board has at least 3 members, a confirmed figure, in force since the statute`() {
        assertEquals("3", constantOn("BOARD_MIN_MEMBERS", "2009-01-01").value)
        assertEquals("3", constantOn("BOARD_MIN_MEMBERS", "2026-12-03").value)
        assertEquals("PM-GOV-003", constantOn("BOARD_MIN_MEMBERS", "2026-12-03").rule)
        assertTrue(constantOn("BOARD_MIN_MEMBERS", "2026-12-03").verified)
        assertTrue(runCatching { constantOn("BOARD_MIN_MEMBERS", "2008-12-31") }.isFailure)   // no minimum before the statute: stop and ask
    }

    @Test
    fun `PM-GOV-007 the controller's term is 2 years, a confirmed figure — and the cashier's is not confirmed`() {
        assertEquals("2", constantOn("CONTROL_TERM_YEARS", "2026-10-11").value)
        assertEquals("PM-GOV-007", constantOn("CONTROL_TERM_YEARS", "2026-10-11").rule)
        assertTrue(constantOn("CONTROL_TERM_YEARS", "2026-10-11").verified)
        assertTrue(unverified().map { it.code }.contains("CASHIER_TERM_YEARS"))
        assertTrue(constantOn("CASHIER_TERM_YEARS", "2026-10-11").rule == null)
    }

    @Test
    fun `PM-GOV-004 the election reminder is 60 days before a term ends — the catalogue's own figure, not the statute's, and not confirmed`() {
        val c = constantOn("MANDATE_ELECTION_REMINDER_DAYS", "2026-10-11")
        assertEquals("60", c.value)
        assertEquals("PM-GOV-004", c.rule)
        assertFalse(c.verified)
        assertNotNull(c.todoLegal)
        assertTrue(unverified().map { it.code }.contains("MANDATE_ELECTION_REMINDER_DAYS"))
    }

    /** The law's fixed majorities of all the ideal parts, from the catalogue's baseline and no earlier (PM-SYS-002). */
    private fun assertFixedMajority(itemType: String, pct: String, rule: String) {
        val m = majorityRuleOn(itemType, "2026-09-03")
        assertEquals(pct, m.thresholdPct, itemType)
        assertEquals(Comparison.AT_LEAST, m.comparison, itemType)
        assertEquals(Denominator.TOTAL, m.denominator, itemType)
        assertEquals(rule, m.rule, itemType)
        assertEquals("чл. 17 ЗУЕС", m.source, itemType)
        assertEquals("$itemType@2026-09-03", m.id)
        assertTrue(m.verified, itemType)
        assertNotNull(m.todoLegal, itemType)        // the number is confirmed, the day it came into force is not
        val refused = assertThrows(MajorityNotInForce::class.java) { majorityRuleOn(itemType, "2026-09-02") }
        assertTrue(refused.known, itemType)
        assertNull(refused.pending, itemType)
    }

    @Test
    fun `PM-VOTE-003 an extension of the building needs all of the ideal parts, from the catalogue's baseline`() {
        assertFixedMajority("EXTENSION", "100", "PM-VOTE-003")
    }

    @Test
    fun `PM-VOTE-005 useful expenses and credit need at least 75 percent of all ideal parts, from the catalogue's baseline`() {
        listOf("USEFUL_EXPENSE", "CREDIT").forEach { assertFixedMajority(it, "75", "PM-VOTE-005") }
    }

    @Test
    fun `PM-VOTE-006 an expulsion needs at least 75 percent of all ideal parts, the respondent's excluded, from the catalogue's baseline`() {
        val m = majorityRuleOn("EXPULSION", "2026-09-03")
        assertEquals(listOf("75", "PM-VOTE-006", "чл. 17 ЗУЕС, ЗС чл. 45"), listOf(m.thresholdPct, m.rule, m.source))
        assertEquals(Comparison.AT_LEAST, m.comparison)
        assertEquals(Denominator.TOTAL, m.denominator)      // ADR-008: the exclusion is a property of the rule, never a third denominator
        assertTrue(m.excludesRespondent)
        assertNotNull(m.todoLegal)                          // the number is confirmed, the day it came into force is not
        assertTrue(assertThrows(MajorityNotInForce::class.java) { majorityRuleOn("EXPULSION", "2026-09-02") }.known)
        // no other majority takes anyone's parts out
        listOf("GENERAL", "EXTENSION", "USEFUL_EXPENSE", "CREDIT", "MAJOR_REPAIR").forEach { assertFalse(majorityRuleOn(it, "2026-09-03").excludesRespondent, it) }
    }

    @Test
    fun `PM-VOTE-010 advertising, district heating or gas, and letting common parts are three distinct item types, each waiting on its own majority`() {
        val types = listOf("ADVERTISING", "DISTRICT_HEATING_OR_GAS", "COMMON_PART_LETTING")
        types.forEach { type ->
            val refused = assertThrows(MajorityNotInForce::class.java) { majorityRuleOn(type, "2030-01-01") }
            assertEquals(type, refused.pending?.itemType)
            assertEquals("PM-VOTE-010", refused.pending?.rule, type)
            assertEquals("чл. 11 ал. 1 т. 10 ЗУЕС", refused.pending?.source, type)
            assertTrue(refused.message!!.contains("TODO(legal): PM-VOTE-010"), type)
        }
        // each is its own type: a number confirmed for one never binds another
        val advertising = MajorityRule("ADVERTISING", "60", Comparison.AT_LEAST, Denominator.TOTAL, "2027-01-01", "чл. 11 ал. 1 т. 10 ЗУЕС", true, "PM-VOTE-010")
        assertEquals("60", majorityRuleOn("ADVERTISING", "2027-01-01", listOf(advertising)).thresholdPct)
        (types - "ADVERTISING").forEach { assertThrows(MajorityNotInForce::class.java) { majorityRuleOn(it, "2027-01-01", listOf(advertising)) } }
    }

    @Test
    fun `PM-VOTE-007 major repair, major renewal and energy efficiency need at least 51 percent of all ideal parts, from the catalogue's baseline`() {
        listOf("MAJOR_REPAIR", "MAJOR_RENEWAL", "ENERGY_EFFICIENCY").forEach { assertFixedMajority(it, "51", "PM-VOTE-007") }
    }

    @Test
    fun `PM-GA-019 the minutes are due within 7 days, held from the catalogue's baseline and for no earlier day`() {
        val c = constantInForce("GA_MINUTES_DAYS", "2026-09-03")!!
        assertEquals("7", c.value)
        assertEquals("PM-GA-019", c.rule)
        assertTrue(c.verified)
        assertNotNull(c.todoLegal)        // the number is confirmed, the day it came into force is not
        assertNull(constantInForce("GA_MINUTES_DAYS", "2026-09-02"))
        assertThrows(NoSuchElementException::class.java) { constantOn("GA_MINUTES_DAYS", "2026-09-02") }
        assertThrows(NoSuchElementException::class.java) { constantInForce("GA_MINUTE_DAYS", "2026-09-03") }   // a code the law does not have is never a none
    }

    @Test
    fun `PM-GA-025 a decision is executed within 14 days of its announcement, held from the catalogue's baseline and for no earlier day`() {
        val c = constantInForce("GA_EXECUTION_DAYS", "2026-09-03")!!
        assertEquals("14", c.value)
        assertEquals("PM-GA-025", c.rule)
        assertEquals("чл. 38 ал. 1 ЗУЕС", c.source)
        assertTrue(c.verified)
        assertNotNull(c.todoLegal)        // the number is confirmed, the day it came into force is not
        assertNull(constantInForce("GA_EXECUTION_DAYS", "2026-09-02"))
    }
    // Test figures for the minimum wage, never the law's: none is sourced (TODO(legal): PM-FUND-002).
    private fun wage(minor: String, from: LegalDate) = Constant(MINIMUM_WAGE_MINOR, minor, from, "a test figure", false, rule = "PM-FUND-002")
    private fun withShare(vararg wages: Constant) = wages.toList() + constantOn(FUND_FLOOR_SHARE_PCT, "2026-12-05")

    @Test
    fun `PM-FUND-002 the floor is 1 percent of the minimum wage in force on the legal date, rounded up to the cent`() {
        val table = withShare(wage("62000", "2025-01-01"), wage("62001", "2026-01-01"))
        val share = constantOn(FUND_FLOOR_SHARE_PCT, "2026-12-05")
        assertEquals("1", share.value)
        assertFalse(share.verified)
        assertNotNull(share.todoLegal)                                           // the share's base is open with counsel
        assertEquals(620L, fundFloorOn("2025-12-31", table)!!.floorMinor)        // 1% of 620.00 is exactly 6.20
        val floor = fundFloorOn("2026-01-01", table)!!                           // the figure in force that day, not today's
        assertEquals(621L, floor.floorMinor)                                     // 1% of 620.01 is 6.2001: up, never down
        assertEquals("2026-01-01", floor.minimumWage.inForceFrom)
        assertNull(fundFloorOn("2024-12-31", table))                             // no wage in force yet: no floor
    }

    @Test
    fun `PM-FUND-002 the minimum wage is a dated value the law names, and none is held until one is sourced`() {
        assertNull(constantInForce(MINIMUM_WAGE_MINOR, "2026-12-05"))            // named: a none, never a throw
        assertNull(fundFloorOn("2026-12-05"))                                    // so no floor is in force on any day
    }
}
