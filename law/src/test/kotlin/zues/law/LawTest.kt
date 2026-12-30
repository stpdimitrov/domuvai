package zues.law

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate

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
    fun `PM-DOC-003 with no board the protocol is signed by the manager and two owners or users, a confirmed figure of чл 57`() {
        val c = constantOn(CONSTATIVE_PROTOCOL_OWNER_SIGNATORIES, "2026-12-25")
        assertEquals("2" to "PM-DOC-003", c.value to c.rule)
        assertEquals("чл. 57 ЗУЕС", c.source)
        assertTrue(c.verified)
        assertTrue(runCatching { constantOn(CONSTATIVE_PROTOCOL_OWNER_SIGNATORIES, "2009-04-30") }.isFailure)
    }

    @Test
    fun `PM-GOV-007 the cashbox is audited at least once a year, a confirmed figure of чл 24`() {
        val c = constantOn(CASHBOX_AUDITS_PER_YEAR, "2026-12-31")
        assertEquals("1" to "PM-GOV-007", c.value to c.rule)
        assertEquals("чл. 24 ЗУЕС", c.source)
        assertTrue(c.verified)
        assertTrue(runCatching { constantOn(CASHBOX_AUDITS_PER_YEAR, "2009-04-30") }.isFailure)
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
    fun `PM-VOTE-007 major repair, major renewal and energy efficiency need at least 51 percent of all ideal parts, from the catalogue's baseline`() {
        listOf("MAJOR_REPAIR", "MAJOR_RENEWAL", "ENERGY_EFFICIENCY").forEach { assertFixedMajority(it, "51", "PM-VOTE-007") }
    }

    /** A recommended-answer majority (2026-12-24): its number, base and day, unverified with its TODO(legal), refused the day before. */
    private fun assertRecommended(itemType: String, pct: String, comparison: Comparison, denominator: Denominator, from: LegalDate, point: String, rule: String) {
        val m = majorityRuleOn(itemType, from)
        assertEquals(listOf(pct, comparison, denominator, rule, "$itemType@$from"), listOf(m.thresholdPct, m.comparison, m.denominator, m.rule, m.id), itemType)
        assertTrue(m.source.startsWith("чл. 17 $point ЗУЕС; recommended answer 2026-12-24"), m.source)
        assertFalse(m.verified, itemType)                                                     // not confirmed by counsel
        assertTrue(m.todoLegal!!.startsWith("Recommended answer, not confirmed by counsel"), itemType)
        val refused = assertThrows(MajorityNotInForce::class.java) { majorityRuleOn(itemType, LocalDate.parse(from).minusDays(1).toString()) }
        assertTrue(refused.known, itemType)
        assertNull(refused.pending, itemType)
    }

    @Test
    fun `PM-VOTE-004 a right of use over common parts or a change of their purpose needs all of the ideal parts`() {
        assertRecommended("COMMON_PART_USE_RIGHT", "100", Comparison.AT_LEAST, Denominator.TOTAL, "2026-09-03", "ал. 2 т. 1", "PM-VOTE-004")
    }

    @Test
    fun `PM-VOTE-010 each decision art 17 gives its own majority is its own item type, with its own number, base and day`() {
        val more = Comparison.MORE_THAN
        assertRecommended("DEBT_RELIEF", "75", Comparison.AT_LEAST, Denominator.TOTAL, "2026-09-03", "ал. 2 т. 4", "PM-VOTE-010")
        for (type in listOf("ADVERTISING", "DISTRICT_HEATING_OR_GAS", "UTILITY_OR_EV_CHARGING"))
            assertRecommended(type, "50", more, Denominator.TOTAL, "2023-09-29", "ал. 2 т. 6", "PM-VOTE-010")
        for (type in listOf("BOARD_ELECTION", "MAINTENANCE_OUTSOURCING"))
            assertRecommended(type, "50", more, Denominator.TOTAL, "2023-09-29", "ал. 2 т. 7", "PM-VOTE-010")
        assertRecommended("RUNNING_COST_SPLIT", "51", Comparison.AT_LEAST, Denominator.TOTAL, "2023-09-29", "ал. 2 т. 8", "PM-VOTE-010")
        assertRecommended("COMMON_PART_LETTING", "50", more, Denominator.REPRESENTED, "2009-05-01", "ал. 3", "PM-VOTE-010")
    }

    @Test
    fun `PM-GA-017 absent owners vote in writing on the types under points 4 and 6 from 31 December 2023, never on letting or an election`() {
        assertEquals("т. 4", absenteeVotingOn("DEBT_RELIEF", "2023-12-31")?.point)
        for (type in listOf("ADVERTISING", "DISTRICT_HEATING_OR_GAS", "UTILITY_OR_EV_CHARGING")) {
            assertEquals("т. 6", absenteeVotingOn(type, "2023-12-31")?.point, type)
            assertFalse(absenteeVotingOn(type, "2023-12-31")!!.verified, type)                   // TODO(legal): PM-GA-017
            assertNull(absenteeVotingOn(type, "2023-12-30"), type)
        }
        for (type in listOf("COMMON_PART_LETTING", "COMMON_PART_USE_RIGHT", "BOARD_ELECTION", "MAINTENANCE_OUTSOURCING", "RUNNING_COST_SPLIT"))
            assertNull(absenteeVotingOn(type, "2026-11-20"), type)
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
    // Test figures for the minimum wage, never the law's (TODO(legal): PM-FUND-002).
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
    fun `PM-FUND-002 the floor is 660 cents from 2027-01-01 and 621 on 2026-12-31`() {
        assertEquals(621L, fundFloorOn("2026-12-31")!!.floorMinor)
        val floor = fundFloorOn("2027-01-01")!!
        assertEquals("66000", floor.minimumWage.value)
        assertEquals(false, floor.minimumWage.verified)
        assertEquals(660L, floor.floorMinor)
    }

    @Test
    fun `PM-FUND-002 the law's minimum wage of EUR 620,20 is in force from 2026-01-01, so the floor is 621 cents then and none on 2025-12-31`() {
        val wage = constantInForce(MINIMUM_WAGE_MINOR, "2026-01-01")!!
        assertEquals("62020", wage.value)                                        // EUR 620.20 in minor units, never a float
        assertEquals("2026-01-01", wage.inForceFrom)
        assertTrue(wage.source.startsWith("ПМС № 243 от 13.11.2025"))
        assertFalse(wage.verified)                                               // the ДВ issue is still to be read
        assertNotNull(wage.todoLegal)
        val floor = fundFloorOn("2026-01-01")!!
        assertEquals(621L, floor.floorMinor)                                     // 1% of 620.20 is 6.202: up to the cent, never down
        assertEquals(wage, floor.minimumWage)
        assertEquals(floor.floorMinor, fundFloorOn("2026-12-05")!!.floorMinor)  // the same row all year
        assertNull(constantInForce(MINIMUM_WAGE_MINOR, "2025-12-31"))            // named: a none, never a throw
        assertNull(fundFloorOn("2025-12-31"))                                    // no figure before 2026 is held: no floor
    }

    /** Whether a FOR share, in percent of the rule's base, meets the rule — read off its comparison, as the tally does. */
    private fun meets(rule: MajorityRule, forPct: String): Boolean {
        val c = java.math.BigDecimal(forPct).compareTo(java.math.BigDecimal(rule.thresholdPct))
        return if (rule.comparison == Comparison.MORE_THAN) c > 0 else c >= 0
    }

    @Test
    fun `PM-GOV-010 delegation to a professional manager needs more than 50 percent of all the ideal parts`() {
        val m = majorityRuleOn("PM_DELEGATION", "2026-09-03")
        assertEquals("50", m.thresholdPct)
        assertEquals(Comparison.MORE_THAN, m.comparison)
        assertEquals(Denominator.TOTAL, m.denominator)              // "of ideal parts", not "represented" (PM-VOTE-002)
        assertEquals("PM-GOV-010", m.rule)
        assertEquals("чл. 19 ЗУЕС", m.source)
        assertEquals("PM_DELEGATION@2026-09-03", m.id)
        assertTrue(m.verified)
        assertTrue(m.todoLegal!!.contains("#765"))                  // counsel confirms the base
        assertFalse(meets(m, "50"))                                 // exactly half is not more than half
        assertTrue(meets(m, "50.0001"))
        val refused = assertThrows(MajorityNotInForce::class.java) { majorityRuleOn("PM_DELEGATION", "2026-09-02") }
        assertTrue(refused.known)
        assertNull(refused.pending)
    }

    @Test
    fun `PM-PMC-004 the delegation decision is a dated majority of all the ideal parts that an item can store`() {
        val m = majorityRuleOn("PM_DELEGATION", "2026-12-10")         // in force on any day from the baseline
        assertEquals("PM_DELEGATION@2026-09-03", m.id)              // what the agenda item, and so the protocol, pins
        assertEquals(Denominator.TOTAL, m.denominator)
        assertFalse(meets(m, "50"))
        assertTrue(meets(m, "50.01"))
    }

    @Test
    fun `PM-GOV-011 an association is founded by owners holding at least 67 percent of all ideal parts, held from the catalogue's baseline`() {
        val c = constantOn(ASSOCIATION_FOUNDING_PARTS_PCT, "2026-09-03")
        assertEquals("67", c.value)
        assertEquals("PM-GOV-011", c.rule)
        assertEquals("чл. 25 ЗУЕС", c.source)
        assertTrue(c.verified)
        assertNotNull(c.todoLegal)        // the number is confirmed, the day it came into force is not
        assertFalse(associationFoundingReached(BigDecimal("66.9999"), on))
        assertTrue(associationFoundingReached(BigDecimal("67"), on))
        assertTrue(associationFoundingReached(BigDecimal("67.0000"), on))
        assertTrue(associationFoundingReached(BigDecimal("100"), on))
        assertNull(constantInForce(ASSOCIATION_FOUNDING_PARTS_PCT, "2026-09-02"))
        assertThrows(NoSuchElementException::class.java) { associationFoundingReached(BigDecimal("100"), "2026-09-02") }
    }

    @Test
    fun `PM-REG-001 the municipal filing term is one month after the election, unconfirmed`() {
        val c = constantOn(MUNICIPAL_FILING_TERM_MONTHS, on)
        assertEquals("1", c.value)
        assertEquals("PM-REG-001", c.rule)
        assertFalse(c.verified)
        assertNotNull(c.todoLegal)
    }

    @Test
    fun `PM-REG-002 a change of the filed data is notified within 14 days, unconfirmed`() {
        val c = constantOn(MUNICIPAL_CHANGE_TERM_DAYS, on)
        assertEquals("14", c.value)
        assertEquals("PM-REG-002", c.rule)
        assertFalse(c.verified)
        assertNotNull(c.todoLegal)
    }

    @Test
    fun `PM-REG-001 the ordinance's one month after an election waits for the day ЕИСЕС starts, and the old row stays in force`() {
        val w = awaitingStart(MUNICIPAL_FILING_TERM_MONTHS)!!
        assertEquals("1", w.value)
        assertEquals("PM-REG-001", w.rule)
        assertTrue(w.source.contains("чл. 21 ал. 1"))
        assertTrue(w.startsWhen.contains("open"))
        assertTrue(w.todoLegal.contains("not confirmed by counsel"))
        assertEquals("чл. 46б ЗУЕС", constantOn(MUNICIPAL_FILING_TERM_MONTHS, "2099-12-31").source)   // no day resolves the waiting row
        assertTrue(CONSTANTS.none { it.code == MUNICIPAL_FILING_TERM_MONTHS && it.source.contains("Наредба") })
    }

    @Test
    fun `PM-REG-002 the ordinance's 14 days after a change wait for the day ЕИСЕС starts, and the old row stays in force`() {
        val w = awaitingStart(MUNICIPAL_CHANGE_TERM_DAYS)!!
        assertEquals("14", w.value)
        assertEquals("PM-REG-002", w.rule)
        assertTrue(w.source.contains("чл. 21 ал. 2 и 3"))
        assertEquals("чл. 46б ЗУЕС", constantOn(MUNICIPAL_CHANGE_TERM_DAYS, "2099-12-31").source)
    }

    @Test
    fun `PM-PMC-002 the renewal is applied for up to one month before expiry under the ordinance, its start open, so no day resolves it`() {
        val w = awaitingStart(REGISTRATION_RENEWAL_APPLY_BEFORE_MONTHS)!!
        assertEquals("1", w.value)
        assertEquals("PM-PMC-002", w.rule)
        assertTrue(w.source.contains("чл. 15 ал. 6"))
        assertNull(constantInForce(REGISTRATION_RENEWAL_APPLY_BEFORE_MONTHS, "2099-12-31"))   // a waiting code answers none, never an error
        assertThrows(NoSuchElementException::class.java) { constantOn(REGISTRATION_RENEWAL_APPLY_BEFORE_MONTHS, on) }
    }

    @Test
    fun `PM-ORG-010 the joint meeting decides by two thirds of the representatives present, read from an unverified dated row`() {
        val m = jointMeetingMajorityOn("2026-12-24")!!
        assertFalse(m.row.verified)
        assertEquals("PM-ORG-010", m.row.rule)
        assertTrue(m.reachedBy(2, 3))      // exactly two thirds passes
        assertFalse(m.reachedBy(3, 5))     // 60% does not
        assertTrue(m.reachedBy(4, 6))
        assertFalse(m.reachedBy(0, 0))     // nobody present decides nothing
        assertNull(jointMeetingMajorityOn("2026-12-23"))   // not before the row is in force
    }

    @Test
    fun `PM-DOC-005 a document kind's retention period is read on the legal date, and none is held yet`() {
        // no period is sourced for any kind: every kind answers none, so nothing is deleted
        DOCUMENT_RETENTION_KINDS.forEach { assertNull(documentRetentionOn(it, on)) }
        // a dated row is read on the legal date, never before it is in force
        val row = Constant(documentRetentionCode("PROTOCOL"), "120", "2027-01-01", "a test's source", false, rule = "PM-DOC-005")
        assertNull(documentRetentionOn("PROTOCOL", "2026-12-31", listOf(row)))
        assertEquals(row, documentRetentionOn("PROTOCOL", "2027-01-01", listOf(row)))
        // a kind the law does not name is an error, never a none
        assertThrows(IllegalArgumentException::class.java) { documentRetentionOn("OTHER", on) }
    }
}
