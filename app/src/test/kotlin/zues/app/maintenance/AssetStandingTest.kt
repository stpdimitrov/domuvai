package zues.app.maintenance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import zues.app.compliance.CheckState
import zues.app.compliance.ScheduledTasks
import zues.app.compliance.StatutoryTask
import zues.app.compliance.TaskState
import zues.app.compliance.overdueFilings
import zues.app.compliance.stateOn
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import zues.law.FIRE_EXTINGUISHER_CHECK_MAX_DAYS
import zues.law.FIRE_SAFETY_SERVICE_INTERVAL_MONTHS
import zues.law.LIFT_FIRST_INSPECTION_MONTHS
import zues.law.LIFT_FUNCTION_CHECK_DEFAULT_DAYS
import zues.law.LIFT_INSPECTION_INTERVAL_MONTHS
import zues.law.constantInForce
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class AssetStandingTest {

    private val at = Instant.parse("2026-03-02T10:00:00Z")
    private val inspected = LocalDate.of(2026, 3, 1)

    private fun inspection(on: LocalDate, due: LocalDate, outcome: InspectionOutcome = InspectionOutcome.PASSED, kind: InspectionKind = InspectionKind.PERIODIC) =
        Inspection(UUID.randomUUID(), on, "Агенция за технически надзор", UUID.randomUUID(), outcome, due, UUID.randomUUID(), at, kind = kind)

    private fun check(on: LocalDate, due: LocalDate = on.plusDays(30)) = inspection(on, due, kind = InspectionKind.CHECK)

    private fun asset(type: AssetType, inspections: List<Inspection> = emptyList(), contracts: List<ServiceContract> = emptyList()) =
        Asset(UUID.randomUUID(), type, "описание", at, contracts, inspections)

    private fun contract(licence: String?, until: LocalDate? = null) = ServiceContract(UUID.randomUUID(), "Асансьор Сервиз ООД", licence, inspected, until, at)

    @Test
    fun `PM-MNT-007 lift asset carries next-inspection date and a lapse blocks compliant status`() {
        val due = LocalDate.of(2027, 3, 1)
        val lift = asset(AssetType.LIFT, listOf(inspection(inspected, due), check(due.minusDays(10))), listOf(contract("ДАМТН-123")))
        assertThat(assetStanding(lift, due).let { it.compliant to it.nextDueOn }).isEqualTo(true to due)
        assertThat(assetStanding(lift, due.plusDays(1)).lapses).containsExactly(AssetLapse.INSPECTION_LAPSED)
        // its function checks are judged apart: none by then, or past due, is a lapse of its own
        assertThat(assetStanding(lift, inspected).lapses).containsExactly(AssetLapse.NEVER_CHECKED)
        assertThat(assetStanding(lift, due.plusDays(21)).lapses).containsExactly(AssetLapse.INSPECTION_LAPSED, AssetLapse.CHECK_LAPSED)
        // no service contract with a licensed body in force: not compliant, whatever the inspection says
        val checked = due.minusDays(10)
        assertThat(assetStanding(lift.copy(contracts = emptyList()), checked).lapses).containsExactly(AssetLapse.NO_SERVICE_CONTRACT)
        assertThat(assetStanding(lift.copy(contracts = listOf(contract(null))), checked).compliant).isFalse()
        assertThat(assetStanding(lift.copy(contracts = listOf(contract("ДАМТН-123", checked.minusDays(1)))), checked).lapses).containsExactly(AssetLapse.NO_SERVICE_CONTRACT)
        assertThat(assetStanding(asset(AssetType.LIFT, contracts = listOf(contract("ДАМТН-123"))), inspected).lapses).containsExactly(AssetLapse.NEVER_INSPECTED, AssetLapse.NEVER_CHECKED)
        assertThat(assetStanding(lift.copy(inspections = listOf(inspection(inspected, due, InspectionOutcome.FAILED), check(checked))), checked).lapses).containsExactly(AssetLapse.INSPECTION_FAILED)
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
        // the servicing is the maker's: no statutory interval, never a typed "annual" — the certificate's day, or none
        assertThat(constantInForce(FIRE_SAFETY_SERVICE_INTERVAL_MONTHS, "2026-12-24")).isNull()
        assertThat(nextDue(AssetType.FIRE_SAFETY, inspected, null)).isNull()
        assertThat(assetStanding(fire, inspected).lapses).containsExactly(AssetLapse.NEVER_CHECKED)
        val checkedFire = fire.copy(inspections = fire.inspections + check(due.minusDays(5)))
        assertThat(assetStanding(checkedFire, due).compliant).isTrue()
        assertThat(assetStanding(checkedFire, due.plusDays(1)).lapses).containsExactly(AssetLapse.INSPECTION_LAPSED)
    }

    @Test
    fun `PM-MNT-007 a lift is first inspected 24 months after entering service, then every 12 months, the certificate's day prevailing`() {
        val entered = LocalDate.of(2026, 1, 15)
        val lift = asset(AssetType.LIFT, contracts = listOf(contract("ДАМТН-123"))).copy(enteredServiceOn = entered)
        assertThat(constantInForce(LIFT_FIRST_INSPECTION_MONTHS, "2026-12-24")!!.let { it.value to it.verified }).isEqualTo("24" to false)
        val first = LocalDate.of(2028, 1, 17)   // 24 months end on Saturday the 15th: the Monday after
        assertThat(firstInspectionDue(AssetType.LIFT, entered)).isEqualTo(first)
        assertThat(firstInspectionTask(lift, inspected).dueOn).isEqualTo(first)
        // within its first 24 months a lift never inspected is not lapsed for it; the day after, it is
        val withCheck = lift.copy(inspections = listOf(check(LocalDate.of(2028, 1, 1))))
        assertThat(assetStanding(withCheck, first).compliant).isTrue()
        assertThat(assetStanding(withCheck, first.plusDays(1)).lapses).containsExactly(AssetLapse.NEVER_INSPECTED)
        // no day of entering service stated, or a type with no first-inspection term: owed from registration
        assertThat(firstInspectionTask(lift.copy(enteredServiceOn = null), inspected).dueOn).isEqualTo(inspected)
        assertThat(firstInspectionDue(AssetType.GAS, entered)).isNull()
        assertThat(nextDue(AssetType.LIFT, inspected, null)).isEqualTo(LocalDate.of(2027, 3, 1))
        assertThat(nextDue(AssetType.LIFT, inspected, LocalDate.of(2027, 2, 1))).isEqualTo(LocalDate.of(2027, 2, 1))
        // before the row is in force no interval is read: the certificate's day, or none
        assertThat(nextDue(AssetType.LIFT, LocalDate.of(2019, 2, 27), null)).isNull()
        assertThat(constantInForce(LIFT_INSPECTION_INTERVAL_MONTHS, "2026-12-24")!!.todoLegal).contains("not confirmed by counsel")
    }

    @Test
    fun `PM-MNT-007 a lift's function checks are at its maker's interval, else every 30 days`() {
        assertThat(nextDue(AssetType.LIFT, inspected, null, InspectionKind.CHECK)).isEqualTo(inspected.plusDays(30))
        assertThat(nextDue(AssetType.LIFT, inspected, inspected.plusDays(45), InspectionKind.CHECK)).isEqualTo(inspected.plusDays(45))
        assertThat(constantInForce(LIFT_FUNCTION_CHECK_DEFAULT_DAYS, "2026-12-24")!!.verified).isFalse()
        val lift = asset(AssetType.LIFT)
        val c = check(inspected)
        assertThat(inspectionTask(lift, c).basis).contains("next routine check")
        assertThatThrownBy { nextDue(AssetType.GAS, inspected, null, InspectionKind.CHECK) }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `PM-MNT-008 fire extinguishers are checked at most every 30 days, and no annual interval is read`() {
        val on = LocalDate.of(2026, 12, 24)
        val most = LocalDate.of(2027, 1, 25)   // the 30th day is Saturday 23 January: the Monday after
        assertThat(nextDue(AssetType.FIRE_SAFETY, on, null, InspectionKind.CHECK)).isEqualTo(most)
        assertThat(nextDue(AssetType.FIRE_SAFETY, on, on.plusDays(20), InspectionKind.CHECK)).isEqualTo(on.plusDays(20))
        assertThatThrownBy { nextDue(AssetType.FIRE_SAFETY, on, most.plusDays(1), InspectionKind.CHECK) }.hasMessageContaining("at most on $most")
        // the row is held from the day its copy was read: before it no most is read, so the stated day is required
        assertThat(nextDue(AssetType.FIRE_SAFETY, on.minusDays(1), null, InspectionKind.CHECK)).isNull()
        assertThat(constantInForce(FIRE_EXTINGUISHER_CHECK_MAX_DAYS, "2026-12-24")!!.todoLegal).contains("not confirmed by counsel")
        // no evacuation plan is required of a residential building of class Ф1.3 or Ф1.4: no lapse is ever raised for one
        assertThat(AssetLapse.entries.map { it.name }).noneMatch { it.contains("EVACUATION") || it.contains("PLAN") }
    }

    @Test
    fun `PM-MNT-009 a heating appliance is its own type, checked on its certificate's day before each heating season`() {
        assertThat(AssetType.HEATING_APPLIANCE.ruleId).isEqualTo(ScheduledTasks.MNT_INSTALLATION_INSPECTION)
        assertThat(AssetType.HEATING_APPLIANCE.checked).isFalse()
        // no season's start is sourced: the next check is the day the certificate states, or none
        assertThat(nextDue(AssetType.HEATING_APPLIANCE, inspected, null)).isNull()
        assertThat(nextDue(AssetType.HEATING_APPLIANCE, inspected, LocalDate.of(2026, 10, 1))).isEqualTo(LocalDate.of(2026, 10, 1))
        assertThat(assetStanding(asset(AssetType.HEATING_APPLIANCE), inspected).lapses).containsExactly(AssetLapse.NEVER_INSPECTED)
    }

    @Test
    fun `PM-MNT-009 asset register with inspection cadence per asset type`() {
        for (type in listOf(AssetType.BOILER, AssetType.HEATING_APPLIANCE, AssetType.GAS, AssetType.ELECTRICAL, AssetType.WATER, AssetType.OTHER)) {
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
    fun `PM-SYS-005 an inspection due on a weekend or holiday is due the next working day, and is not overdue before it`() {
        // twelve months from 2025-12-25 is a holiday, then another, then a weekend
        val on = LocalDate.of(2025, 12, 25)
        val due = LocalDate.of(2026, 12, 28)
        assertThat(nextDue(AssetType.LIFT, on, null)).isEqualTo(due)
        val lift = asset(AssetType.LIFT, listOf(inspection(on, due), check(due.minusDays(5))), listOf(contract("ДАМТН-123").copy(validFrom = on)))
        assertThat(assetStanding(lift, due).compliant).isTrue()
        assertThat(assetStanding(lift, due.plusDays(1)).lapses).containsExactly(AssetLapse.INSPECTION_LAPSED)
        // a day the certificate states is its own, never moved
        assertThat(nextDue(AssetType.LIFT, on, LocalDate.of(2026, 12, 26))).isEqualTo(LocalDate.of(2026, 12, 26))
    }

    @Test
    fun `PM-SYS-004 a check's days are civil days across the clock change, then rolled off the weekend`() {
        // thirty days from 1 October cross the end of summer time and end on Saturday 31 October
        assertThat(nextDue(AssetType.LIFT, LocalDate.of(2026, 10, 1), null, InspectionKind.CHECK)).isEqualTo(LocalDate.of(2026, 11, 2))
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
