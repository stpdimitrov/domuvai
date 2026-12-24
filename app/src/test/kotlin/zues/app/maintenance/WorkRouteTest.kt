package zues.app.maintenance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import zues.law.Denominator
import zues.law.majorityRuleOn
import zues.kernel.toSofiaDate
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class WorkRouteTest {

    private val day = LocalDate.parse("2026-12-23")

    @Test
    fun `PM-MNT-001 the class decides the route - useful works take the law's majority, luxury waits on counsel`() {
        val useful = routeOf(WorkClass.USEFUL, day)
        val law = majorityRuleOn("USEFUL_EXPENSE", day.toString())
        assertThat(useful.approval).isEqualTo(Approval.ASSEMBLY_MAJORITY)
        assertThat(useful.majority).isEqualTo(ClassMajority("USEFUL_EXPENSE", law.thresholdPct, law.comparison, law.denominator, law.inForceFrom, "PM-VOTE-005"))
        assertThat(useful.majority!!.denominator).isEqualTo(Denominator.TOTAL)
        val luxury = routeOf(WorkClass.LUXURY, day)
        assertThat(luxury.majority).isNull()
        assertThat(luxury.rule).isEqualTo("PM-MNT-001")
        assertThat(luxury.pending).contains("luxury")
        assertThat(routeOf(WorkClass.URGENT, day).approval).isEqualTo(Approval.STANDING_AUTHORISATION)
        assertThat(routeOf(WorkClass.NECESSARY, day).approval).isEqualTo(Approval.ASSEMBLY_CANNOT_REFUSE)
        // every class has a route of its own, and no two classes share one
        assertThat(WorkClass.entries.map { routeOf(it, day).let { r -> r.approval to r.majority?.itemType } }.toSet()).hasSize(WorkClass.entries.size)
    }

    @Test
    fun `PM-MNT-001 a useful order is approved only by a decision taken under its class's majority, a luxury one by none yet`() {
        val useful = routeOf(WorkClass.USEFUL, day)
        assertThat(next(useful, WorkStatus.RAISED, AssemblyAnswer(true, "USEFUL_EXPENSE"))).isEqualTo(WorkStatus.APPROVED to "PM-MNT-001")
        assertThatThrownBy { next(useful, WorkStatus.RAISED, AssemblyAnswer(true, "GENERAL")) }.isInstanceOf(DecisionDoesNotApprove::class.java).hasMessageContaining("USEFUL_EXPENSE")
        assertThatThrownBy { next(useful, WorkStatus.RAISED, AssemblyAnswer(false, null)) }.isInstanceOf(DecisionDoesNotApprove::class.java)
        assertThatThrownBy { next(routeOf(WorkClass.LUXURY, day), WorkStatus.RAISED, AssemblyAnswer(true, "LUXURY_EXPENSE")) }
            .isInstanceOf(DecisionDoesNotApprove::class.java).hasMessageContaining("no majority is confirmed")
        assertThatThrownBy { next(useful, WorkStatus.APPROVED, AssemblyAnswer(true, "USEFUL_EXPENSE")) }.isInstanceOf(DecisionDoesNotApprove::class.java)
    }

    @Test
    fun `PM-MNT-002 a necessary order the assembly votes against is escalated, never closed - and a later passed decision approves it`() {
        val necessary = routeOf(WorkClass.NECESSARY, day)
        assertThat(necessary.refusable).isFalse()
        assertThat(next(necessary, WorkStatus.RAISED, AssemblyAnswer(false, null))).isEqualTo(WorkStatus.ESCALATED to "PM-MNT-002")
        assertThat(next(necessary, WorkStatus.ESCALATED, AssemblyAnswer(false, null))).isEqualTo(WorkStatus.ESCALATED to "PM-MNT-002")
        assertThat(next(necessary, WorkStatus.ESCALATED, AssemblyAnswer(true, "GENERAL"))).isEqualTo(WorkStatus.APPROVED to "PM-MNT-001")
        assertThat(WorkStatus.entries.map { it.name }).doesNotContain("CLOSED", "REFUSED")
    }

    @Test
    fun `PM-VOTE-008 urgent works cannot be refused either - a vote against escalates`() {
        assertThat(next(routeOf(WorkClass.URGENT, day), WorkStatus.RAISED, AssemblyAnswer(false, null))).isEqualTo(WorkStatus.ESCALATED to "PM-VOTE-008")
    }

    @Test
    fun `PM-MNT-003 urgent works are taken only under a standing authorisation in force, funded from the repair fund, and ratified after`() {
        val urgent = routeOf(WorkClass.URGENT, day)
        assertThat(take(urgent, WorkStatus.RAISED, authorised = true)).isEqualTo(WorkStatus.TAKEN to Funding.REPAIR_FUND)
        assertThatThrownBy { take(urgent, WorkStatus.RAISED, authorised = false) }.isInstanceOf(UrgentNotTaken::class.java).hasMessageContaining("PM-MNT-003")
        assertThatThrownBy { take(urgent, WorkStatus.TAKEN, authorised = true) }.isInstanceOf(UrgentNotTaken::class.java)
        for (other in WorkClass.entries - WorkClass.URGENT) {
            assertThatThrownBy { take(routeOf(other, day), WorkStatus.RAISED, authorised = true) }.isInstanceOf(UrgentNotTaken::class.java)
        }
    }

    @Test
    fun `PM-MNT-003 a taken order is approved only by the decision on its own ratification item - a vote against it escalates`() {
        val urgent = routeOf(WorkClass.URGENT, day)
        val item = UUID.randomUUID()
        assertThat(next(urgent, WorkStatus.TAKEN, AssemblyAnswer(true, "GENERAL", item), taken = true, ratificationItem = item)).isEqualTo(WorkStatus.APPROVED to "PM-MNT-003")
        assertThat(next(urgent, WorkStatus.TAKEN, AssemblyAnswer(false, null, item), taken = true, ratificationItem = item)).isEqualTo(WorkStatus.ESCALATED to "PM-VOTE-008")
        // any other passed decision — another item's, a paper one with no item, an id the assembly does not know — decides nothing on it
        for (answer in listOf(AssemblyAnswer(true, "GENERAL", UUID.randomUUID()), AssemblyAnswer(true, "GENERAL", null), AssemblyAnswer(false, null, null))) {
            assertThatThrownBy { next(urgent, WorkStatus.TAKEN, answer, taken = true, ratificationItem = item) }
                .isInstanceOf(DecisionDoesNotApprove::class.java).hasMessageContaining("ratification item")
        }
        // nor before the item is on an agenda
        assertThatThrownBy { next(urgent, WorkStatus.TAKEN, AssemblyAnswer(true, "GENERAL", item), taken = true, ratificationItem = null) }.isInstanceOf(DecisionDoesNotApprove::class.java)
        assertThatThrownBy { next(urgent, WorkStatus.APPROVED, AssemblyAnswer(true, "GENERAL", item), taken = true, ratificationItem = item) }.isInstanceOf(DecisionDoesNotApprove::class.java)
    }

    private val works = Completion("Строител ЕООД", LocalDate.parse("2025-01-31"), 24)

    @Test
    fun `PM-MNT-016 defect within warranty routes to the contractor, not to the fund - outside it, the class's own route`() {
        assertThat(works.warrantyEnds).isEqualTo(LocalDate.parse("2027-01-31"))
        val inside = defectRouteOf(WorkClass.URGENT, LocalDate.parse("2026-06-01"), works)
        assertThat(inside.approval).isEqualTo(Approval.CONTRACTOR_WARRANTY)
        assertThat(inside.contractor).isEqualTo("Строител ЕООД")
        assertThat(inside.warrantyEnds).isEqualTo(works.warrantyEnds)
        assertThat(inside.rule).isEqualTo("PM-MNT-016")
        // nothing is taken from the fund for it, and the assembly decides nothing on it
        assertThatThrownBy { take(inside, WorkStatus.CONTRACTOR_WARRANTY, authorised = true) }.isInstanceOf(UrgentNotTaken::class.java).hasMessageContaining("contractor")
        assertThatThrownBy { take(inside, WorkStatus.RAISED, authorised = true) }.isInstanceOfSatisfying(UrgentNotTaken::class.java) { assertThat(it.ruleId).isEqualTo("PM-MNT-016") }
        assertThatThrownBy { next(inside, WorkStatus.CONTRACTOR_WARRANTY, AssemblyAnswer(true, "GENERAL")) }.isInstanceOf(DecisionDoesNotApprove::class.java).hasMessageContaining("PM-MNT-016")
        val outside = defectRouteOf(WorkClass.URGENT, LocalDate.parse("2027-02-01"), works)
        assertThat(outside).isEqualTo(routeOf(WorkClass.URGENT, LocalDate.parse("2027-02-01")))
        assertThat(take(outside, WorkStatus.RAISED, authorised = true)).isEqualTo(WorkStatus.TAKEN to Funding.REPAIR_FUND)
        // works never completed have no warranty to route by
        assertThat(defectRouteOf(WorkClass.NECESSARY, LocalDate.parse("2026-06-01"), null)).isEqualTo(routeOf(WorkClass.NECESSARY, LocalDate.parse("2026-06-01")))
    }

    @Test
    fun `PM-MNT-016 the warranty runs from the completion day through its last day, as Sofia calendar days`() {
        assertThat(works.covers(LocalDate.parse("2025-01-31"))).isTrue()
        assertThat(works.covers(LocalDate.parse("2027-01-31"))).isTrue()
        assertThat(works.covers(LocalDate.parse("2027-02-01"))).isFalse()
        assertThat(works.covers(LocalDate.parse("2025-01-30"))).isFalse()
        // a month shorter than the completion day's: the last day of that month (2024 is a leap year, 2025 is not)
        assertThat(Completion("x", LocalDate.parse("2024-02-29"), 12).warrantyEnds).isEqualTo(LocalDate.parse("2025-02-28"))
        // the defect's day is the Sofia day it was raised: 22:30 UTC on 31 January 2027 is already 1 February in Sofia
        val raised = LocalDate.parse(toSofiaDate(Instant.parse("2027-01-31T22:30:00Z")))
        assertThat(defectRouteOf(WorkClass.NECESSARY, raised, works).approval).isEqualTo(Approval.ASSEMBLY_CANNOT_REFUSE)
        assertThat(defectRouteOf(WorkClass.NECESSARY, LocalDate.parse(toSofiaDate(Instant.parse("2027-01-31T21:59:00Z"))), works).approval).isEqualTo(Approval.CONTRACTOR_WARRANTY)
        assertThatThrownBy { Completion("x", LocalDate.parse("2025-01-31"), 0) }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `PM-MNT-016 a contract warranty shorter than the law's least for its category, from commissioning, is a warning, never a refusal`() {
        val done = LocalDate.parse("2026-03-10")
        fun minimum(category: WorksCategory, months: Int, commissioned: LocalDate? = done.plusDays(20)) =
            Completion("Строител ЕООД", done, months, category, commissioned).warrantyMinimum!!
        // the law's rows, read on the commissioning day: 5 / 3 / 5 / 8 / 10 years
        assertThat(WorksCategory.entries.map { minimum(it, 1).minimumYears }).containsExactly(5, 3, 5, 8, 10)
        // 5 years of contract from completion end before 5 years from a later commissioning: short, still recorded
        val roof = minimum(WorksCategory.WATERPROOFING_INSULATION, 60)
        assertThat(roof.minimumEnds).isEqualTo(LocalDate.parse("2031-03-30"))
        assertThat(roof.short).isTrue()
        assertThat(minimum(WorksCategory.WATERPROOFING_INSULATION, 61).short).isFalse()
        assertThat(minimum(WorksCategory.WATERPROOFING_INSULATION_AGGRESSIVE, 37).short).isFalse()
        assertThat(minimum(WorksCategory.LOAD_BEARING_NEW, 96).short).isTrue()
        // no commissioning day: from when it runs is open — nothing computed, nothing warned
        val repair = minimum(WorksCategory.CONSTRUCTION_AND_FINISHING, 1, null)
        assertThat(listOf(repair.minimumYears, repair.minimumEnds, repair.short)).containsOnlyNulls()
        assertThat(repair.open).contains("open")
        // no category named: no minimum is read; commissioned before completion is refused
        assertThat(Completion("x", done, 1).warrantyMinimum).isNull()
        assertThatThrownBy { Completion("x", done, 1, WorksCategory.LOAD_BEARING_NEW, done.minusDays(1)) }.isInstanceOf(IllegalArgumentException::class.java)
        // before the ordinance's date the law holds no row: none is invented
        assertThat(Completion("x", LocalDate.parse("2001-01-01"), 1, WorksCategory.LOAD_BEARING_NEW, LocalDate.parse("2001-01-01")).warrantyMinimum!!.short).isNull()
    }
}
