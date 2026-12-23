package zues.app.maintenance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import zues.app.money.BudgetLine
import zues.app.money.projectAdequacy
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

class RepairPlanTest {

    private val entrance = UUID.randomUUID()

    private fun version(n: Int, adoptedOn: LocalDate, vararg items: RepairPlanItem) =
        RepairPlan(UUID.randomUUID(), n, "GA-$n", adoptedOn, 2027, 2029, Instant.parse("2026-12-01T10:00:00Z"), "h", "v1.3", "e", items.toList())

    @Test
    fun `PM-MNT-015 the plan in force on the legal date is the latest version the GA adopted by then`() {
        val plan = version(1, LocalDate.of(2026, 3, 1))
        val amendment = version(2, LocalDate.of(2027, 4, 1))
        assertThat(planInForce(emptyList(), LocalDate.of(2027, 1, 1))).isNull()
        assertThat(planInForce(listOf(plan, amendment), LocalDate.of(2026, 2, 28))).isNull()
        assertThat(planInForce(listOf(plan, amendment), LocalDate.of(2027, 3, 31))).isEqualTo(plan)
        assertThat(planInForce(listOf(plan, amendment), LocalDate.of(2027, 4, 1))).isEqualTo(amendment)
    }

    @Test
    fun `PM-MNT-015 each year of the plan stands beside the adopted budget and the fund's projected contributions`() {
        val plan = version(
            1, LocalDate.of(2026, 3, 1),
            RepairPlanItem(1, "покрив", PlanWorks.REPAIR, WorkClass.NECESSARY, 2027, 2_000_000),
            RepairPlanItem(2, "фасада", PlanWorks.REPAIR, WorkClass.USEFUL, 2027, 500_000),
            RepairPlanItem(3, "асансьор", PlanWorks.CONVERSION, WorkClass.NECESSARY, 2029, 3_000_000),
        )
        val lines = listOf(BudgetLine("REPAIR_FUND", 1_200_000, 2_500_000))
        val years = planYears(plan, { y -> if (y == 2027) "GA-budget" to lines else null }, mapOf(2027 to 1_200_000L, 2028 to 1_200_000L))
        assertThat(years.map { it.year }).containsExactly(2027, 2028, 2029)
        assertThat(years.map { it.planMinor }).containsExactly(2_500_000L, 0L, 3_000_000L)
        assertThat(years[0].budgetDecisionId).isEqualTo("GA-budget")
        assertThat(years[0].budgetLines).isEqualTo(lines)
        assertThat(years[1].budgetLines).isNull()                           // no budget adopted for the year: none, not zero
        assertThat(years.map { it.fundContributionsMinor }).containsExactly(1_200_000L, 1_200_000L, null)
        // money's projection reaches as far as the plan asks, so the plan's later years read their contributions
        val projected = projectAdequacy(0, YearMonth.of(2027, 1), { 100 }, emptyList(), through = 2029)
        assertThat(projected.map { it.year to it.inflowMinor }).containsExactly(2027 to 1_200L, 2028 to 1_200L, 2029 to 1_200L)
    }

    @Test
    fun `PM-MNT-015 a plan version's basis is canonical, so its hash reproduces`() {
        val items = listOf(RepairPlanItem(1, "покрив", PlanWorks.REPAIR, WorkClass.NECESSARY, 2027, 2_000_000))
        val a = PlanBasis.of(entrance, 1, "GA-1", LocalDate.of(2026, 3, 1), 2027, 2029, items)
        assertThat(a).isEqualTo(PlanBasis.of(entrance, 1, "GA-1", LocalDate.of(2026, 3, 1), 2027, 2029, items))
        assertThat(a).contains("\"works\":\"REPAIR\"", "\"worksClass\":\"NECESSARY\"", "\"currency\":\"EUR\"", "\"decisionId\":\"GA-1\"")
        assertThat(PlanBasis.hash(a)).hasSize(64).isNotEqualTo(PlanBasis.hash(PlanBasis.of(entrance, 2, "GA-1", LocalDate.of(2026, 3, 1), 2027, 2029, items)))
    }
}
