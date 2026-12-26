package zues.app.maintenance

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.app.policy.Role
import zues.app.policy.RoleSource
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** The narrow view of the plan in force and the open works (MNT-OWNREAD, #1156): what it holds, and who reads it. */
class PlanSummaryTest {

    private val entrance = UUID.randomUUID()
    private val day = LocalDate.of(2027, 5, 10)
    private val at = Instant.parse("2027-05-01T10:00:00Z")

    private fun version(n: Int, adoptedOn: LocalDate, vararg items: RepairPlanItem) =
        RepairPlan(UUID.randomUUID(), n, "GA-$n", adoptedOn, 2027, 2029, at, "hash", "v1.9", "e1", items.toList())

    private fun order(description: String, workClass: WorkClass, status: WorkStatus, raised: LocalDate) = WorkOrder(
        UUID.randomUUID(), description, workClass, raised, status, routeOf(workClass, raised),
        listOf(WorkOrderEntry(1, status, "GA-9", "PM-MNT-001", at, actedBy = UUID.randomUUID())),
        completion = if (status == WorkStatus.COMPLETED) Completion("ЕТ Покриви", raised, 60, null, null) else null,
    )

    private val roof = RepairPlanItem(1, "Покрив", PlanWorks.REPAIR, WorkClass.NECESSARY, 2027, 2_000_000)
    private val versions = listOf(version(1, LocalDate.of(2026, 3, 1), roof), version(2, LocalDate.of(2027, 6, 1)))
    private val orders = listOf(
        order("Течове в покрива", WorkClass.URGENT, WorkStatus.TAKEN, LocalDate.of(2027, 4, 2)),
        order("Боядисване на стълбището", WorkClass.USEFUL, WorkStatus.COMPLETED, LocalDate.of(2027, 1, 5)),
        order("Нов асансьор", WorkClass.NECESSARY, WorkStatus.RAISED, LocalDate.of(2027, 5, 9)),
    )

    @Test
    fun `PM-ORG-012 an owner's view holds the plan in force and the open works, and no field outside them`() {
        val summary = planSummary(entrance, day, versions, orders)
        assertThat(summary).isEqualTo(
            PlanSummary(
                entrance, day,
                SummaryPlan(1, "GA-1", LocalDate.of(2026, 3, 1), 2027, 2029, listOf(SummaryPlanItem("Покрив", PlanWorks.REPAIR, WorkClass.NECESSARY, 2027, 2_000_000))),
                listOf(
                    OpenWork("Течове в покрива", WorkClass.URGENT, WorkStatus.TAKEN, LocalDate.of(2027, 4, 2)),
                    OpenWork("Нов асансьор", WorkClass.NECESSARY, WorkStatus.RAISED, LocalDate.of(2027, 5, 9)),
                ),
            ),
        )
        val json = ObjectMapper().registerKotlinModule().registerModule(JavaTimeModule()).valueToTree<com.fasterxml.jackson.databind.JsonNode>(summary)
        assertThat(json.fieldNames().asSequence().toList()).containsExactlyInAnyOrder("entranceId", "on", "plan", "openWorks")
        assertThat(json["plan"].fieldNames().asSequence().toList()).containsExactlyInAnyOrder("version", "decisionId", "adoptedOn", "fromYear", "toYear", "items")
        assertThat(json["openWorks"][0].fieldNames().asSequence().toList()).containsExactlyInAnyOrder("description", "workClass", "status", "raisedOn")
        assertThat(json.toString()).doesNotContain("ЕТ Покриви", "actedBy", "history", "basisHash", "contractor", "versions")
        assertThat(planSummary(entrance, LocalDate.of(2026, 2, 1), versions, emptyList()).plan).isNull()   // none before the first is adopted
    }

    @Test
    fun `PM-MNT-001 each open work carries its class`() {
        assertThat(planSummary(entrance, day, versions, orders).openWorks.map { it.workClass }).containsExactly(WorkClass.URGENT, WorkClass.NECESSARY)
    }

    @Test
    fun `PM-SEC-001 the narrow read is the entrance's owners' and users' — not another entrance's, and the work orders stay theirs only`() {
        val another = UUID.randomUUID()
        val held = mutableMapOf<UUID, Held>()
        val policy = Policy(listOf(RoleSource { who, e, _ -> setOfNotNull(held[who.party]?.takeIf { it.entranceId == e }) }))
        fun holder(role: Role, at: UUID = entrance) = Asking(Login("https://id.example.test/realms/t", UUID.randomUUID().toString()), UUID.randomUUID()).also { held[it.party!!] = Held(role, at) }
        val here = Resource.OfEntrance(entrance)
        for (role in listOf(Role.OWN, Role.USR)) {
            val who = holder(role)
            assertThat(policy.decide(who, Action.READ_PLAN_SUMMARY, here, day).allowed).describedAs("$role").isTrue()
            assertThat(policy.decide(who, Action.READ_PLAN_SUMMARY, here, day).ruleId).isEqualTo("PM-ORG-012")
            assertThat(policy.decide(who, Action.READ_WORK_ORDERS, here, day).allowed).describedAs("$role work orders").isFalse()
            assertThat(policy.decide(holder(role, another), Action.READ_PLAN_SUMMARY, here, day).allowed).describedAs("$role of another entrance").isFalse()
        }
        for (role in Role.entries - setOf(Role.OWN, Role.USR)) assertThat(policy.decide(holder(role), Action.READ_PLAN_SUMMARY, here, day).allowed).describedAs("$role").isFalse()
    }
}
