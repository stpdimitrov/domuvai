package zues.app.maintenance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import zues.law.Denominator
import zues.law.majorityRuleOn
import java.time.LocalDate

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
        // ratified at the next assembly; urgent works cannot be refused, so a vote against escalates, never closes
        assertThat(next(urgent, WorkStatus.TAKEN, AssemblyAnswer(true, "GENERAL"))).isEqualTo(WorkStatus.APPROVED to "PM-MNT-003")
        assertThat(next(urgent, WorkStatus.TAKEN, AssemblyAnswer(false, null))).isEqualTo(WorkStatus.ESCALATED to "PM-VOTE-008")
    }
}
