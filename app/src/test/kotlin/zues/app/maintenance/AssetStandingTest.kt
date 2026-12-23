package zues.app.maintenance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import zues.app.compliance.CheckState
import zues.app.compliance.ScheduledTasks
import zues.app.compliance.StatutoryTask
import zues.app.compliance.TaskState
import zues.app.compliance.overdueFilings
import zues.app.compliance.stateOn
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import zues.law.FIRE_SAFETY_SERVICE_INTERVAL_MONTHS
import zues.law.LIFT_INSPECTION_INTERVAL_MONTHS
import zues.law.constantInForce
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class AssetStandingTest {

    private val at = Instant.parse("2026-03-02T10:00:00Z")
    private val inspected = LocalDate.of(2026, 3, 1)

    private fun inspection(on: LocalDate, due: LocalDate, outcome: InspectionOutcome = InspectionOutcome.PASSED) =
        Inspection(UUID.randomUUID(), on, "Агенция за технически надзор", UUID.randomUUID(), outcome, due, UUID.randomUUID(), at)

    private fun asset(type: AssetType, inspections: List<Inspection> = emptyList(), contracts: List<ServiceContract> = emptyList()) =
        Asset(UUID.randomUUID(), type, "описание", at, contracts, inspections)

    private fun contract(licence: String?, until: LocalDate? = null) = ServiceContract(UUID.randomUUID(), "Асансьор Сервиз ООД", licence, inspected, until, at)

    @Test
    fun `PM-MNT-007 lift asset carries next-inspection date and a lapse blocks compliant status`() {
        val due = LocalDate.of(2027, 3, 1)
        val lift = asset(AssetType.LIFT, listOf(inspection(inspected, due)), listOf(contract("ДАМТН-123")))
        assertThat(assetStanding(lift, due).let { it.compliant to it.nextDueOn }).isEqualTo(true to due)
        assertThat(assetStanding(lift, due.plusDays(1)).lapses).containsExactly(AssetLapse.INSPECTION_LAPSED)
        // no service contract with a licensed body in force: not compliant, whatever the inspection says
        assertThat(assetStanding(lift.copy(contracts = emptyList()), inspected).lapses).containsExactly(AssetLapse.NO_SERVICE_CONTRACT)
        assertThat(assetStanding(lift.copy(contracts = listOf(contract(null))), inspected).compliant).isFalse()
        assertThat(assetStanding(lift.copy(contracts = listOf(contract("ДАМТН-123", inspected))), inspected.plusDays(1)).lapses).containsExactly(AssetLapse.NO_SERVICE_CONTRACT)
        assertThat(assetStanding(asset(AssetType.LIFT, contracts = listOf(contract("ДАМТН-123"))), inspected).lapses).containsExactly(AssetLapse.NEVER_INSPECTED)
        assertThat(assetStanding(lift.copy(inspections = listOf(inspection(inspected, due, InspectionOutcome.FAILED))), inspected).lapses).containsExactly(AssetLapse.INSPECTION_FAILED)
        // no statutory interval is held: the next inspection is the certificate's day, or none
        assertThat(constantInForce(LIFT_INSPECTION_INTERVAL_MONTHS, "2026-12-23")).isNull()
        assertThat(nextDue(AssetType.LIFT, inspected, null)).isNull()
        assertThat(nextDue(AssetType.LIFT, inspected, due)).isEqualTo(due)
        assertThat(inspectionTask(lift, lift.inspections[0]).let { it.ruleId to it.dueOn }).isEqualTo("PM-MNT-007" to due)
    }

    @Test
    fun `PM-MNT-008 fire-safety task with certificate upload`() {
        val due = LocalDate.of(2027, 3, 1)
        val fire = asset(AssetType.FIRE_SAFETY, listOf(inspection(inspected, due)))
        val task = inspectionTask(fire, fire.inspections[0])
        assertThat(task.ruleId).isEqualTo(ScheduledTasks.MNT_FIRE_SAFETY)
        assertThat(task.dueOn).isEqualTo(due)
        assertThat(task.basis).contains("certificate ${fire.inspections[0].documentId}", "owed by the entrance's manager")
        // the cadence is the law's and none is sourced: never a typed "annual"
        assertThat(constantInForce(FIRE_SAFETY_SERVICE_INTERVAL_MONTHS, "2026-12-23")).isNull()
        assertThat(nextDue(AssetType.FIRE_SAFETY, inspected, null)).isNull()
        assertThat(assetStanding(fire, due).compliant).isTrue()
        assertThat(assetStanding(fire, due.plusDays(1)).lapses).containsExactly(AssetLapse.INSPECTION_LAPSED)
    }

    @Test
    fun `PM-MNT-009 asset register with inspection cadence per asset type`() {
        for (type in listOf(AssetType.BOILER, AssetType.GAS, AssetType.ELECTRICAL, AssetType.WATER, AssetType.OTHER)) {
            assertThat(type.ruleId).isEqualTo(ScheduledTasks.MNT_INSTALLATION_INSPECTION)
            assertThat(type.intervalCode).isNull()
            val boiler = asset(type, listOf(inspection(inspected, LocalDate.of(2026, 9, 1)), inspection(LocalDate.of(2026, 9, 1), LocalDate.of(2027, 9, 1))))
            // the cadence per asset is the next-due day each certificate states; the latest inspection decides
            assertThat(assetStanding(boiler, LocalDate.of(2027, 1, 1)).let { it.compliant to it.nextDueOn }).isEqualTo(true to LocalDate.of(2027, 9, 1))
            assertThat(assetStanding(boiler, LocalDate.of(2026, 8, 1)).nextDueOn).isEqualTo(LocalDate.of(2026, 9, 1))
            assertThat(assetStanding(asset(type), inspected).lapses).containsExactly(AssetLapse.NEVER_INSPECTED)
        }
        assertThat(AssetType.LIFT.ruleId).isEqualTo("PM-MNT-007")
        assertThat(AssetType.FIRE_SAFETY.ruleId).isEqualTo("PM-MNT-008")
    }

    @Test
    fun `PM-MNT-009 an asset never inspected owes its first inspection from the day it is registered, overdue the day after`() {
        val gas = asset(AssetType.GAS)
        val task = firstInspectionTask(gas, inspected)
        assertThat(task.ruleId to task.dueOn).isEqualTo(ScheduledTasks.MNT_INSTALLATION_INSPECTION to inspected)
        assertThat(task.subject).isEqualTo("${gas.assetId}/first")
        assertThat(task.basis).contains("first inspection", "owed by the entrance's manager", "no inspection recorded")
        val raised = StatutoryTask(UUID.randomUUID(), UUID.randomUUID(), task.ruleId, task.subject, task.dueOn, task.basis, "hash", CATALOGUE_VERSION, ENGINE_VERSION, at)
        assertThat(overdueFilings(inspected.plusDays(1), listOf(stateOn(raised, null, inspected.plusDays(1)))).state).isEqualTo(CheckState.NOT_MET)
        assertThat(firstInspectionTask(asset(AssetType.LIFT), inspected).ruleId).isEqualTo(ScheduledTasks.MNT_LIFT_INSPECTION)
    }

    @Test
    fun `PM-MNT-006 overdue obligations appear on the portfolio risk board`() {
        val entrance = UUID.randomUUID()
        val task = StatutoryTask(UUID.randomUUID(), entrance, "PM-MNT-007", "lift/1", inspected, "basis", "hash", CATALOGUE_VERSION, ENGINE_VERSION, at)
        val overdue = stateOn(task, null, inspected.plusDays(1))
        assertThat(overdue.state).isEqualTo(TaskState.OVERDUE)
        val health = overdueFilings(inspected, listOf(overdue))
        assertThat(health.state).isEqualTo(CheckState.NOT_MET)
        assertThat(health.reason).contains("PM-MNT-007 със срок $inspected")
        assertThat(overdueFilings(inspected, listOf(stateOn(task, null, inspected))).state).isEqualTo(CheckState.MET)
    }
}
