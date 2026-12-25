package zues.app.maintenance

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.compliance.ScheduleTask
import zues.app.compliance.ScheduledTasks
import zues.app.compliance.TaskState
import zues.app.evidence.Documents
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.app.policy.Role
import zues.app.registry.Units
import zues.kernel.toSofiaDate
import zues.law.FIRE_EXTINGUISHER_CHECK_MAX_DAYS
import zues.law.FIRE_SAFETY_SERVICE_INTERVAL_MONTHS
import zues.law.LIFT_FIRST_INSPECTION_MONTHS
import zues.law.LIFT_FUNCTION_CHECK_DEFAULT_DAYS
import zues.law.LIFT_INSPECTION_INTERVAL_MONTHS
import zues.law.constantInForce
import zues.law.statutoryDeadline
import zues.law.statutoryMonthDeadline
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * An installation of the common parts, by the rule that governs its inspection and the law's codes, if any: [intervalCode]
 * the months between periodic inspections, [firstCode] the months from entering service to the first, and the routine
 * check between them — [checkDefaultCode] days where the maker states none, [checkMaxCode] the most days allowed. Readings
 * of the recommended answers of 2026-12-24 (11.1–11.3), not confirmed by counsel. A shared boiler plant, gas, electrical
 * and water installations have no interval found (11.3 OPEN): the certificate's day. A heating appliance is checked before
 * each heating season, and no season's start is sourced: the certificate's day too.
 */
// TODO(legal): PM-MNT-009 — recommended answer, not confirmed by counsel: heating appliances before each heating season (чл. 38 ал. 1 Наредба № 8121з-647/2014); the season's start day, and the boiler, gas, electrical and water intervals, are not sourced.
enum class AssetType(
    val ruleId: String, val intervalCode: String?, val firstCode: String? = null, val checkDefaultCode: String? = null, val checkMaxCode: String? = null,
) {
    LIFT(ScheduledTasks.MNT_LIFT_INSPECTION, LIFT_INSPECTION_INTERVAL_MONTHS, firstCode = LIFT_FIRST_INSPECTION_MONTHS, checkDefaultCode = LIFT_FUNCTION_CHECK_DEFAULT_DAYS),
    BOILER(ScheduledTasks.MNT_INSTALLATION_INSPECTION, null),
    HEATING_APPLIANCE(ScheduledTasks.MNT_INSTALLATION_INSPECTION, null),
    GAS(ScheduledTasks.MNT_INSTALLATION_INSPECTION, null),
    ELECTRICAL(ScheduledTasks.MNT_INSTALLATION_INSPECTION, null),
    WATER(ScheduledTasks.MNT_INSTALLATION_INSPECTION, null),
    FIRE_SAFETY(ScheduledTasks.MNT_FIRE_SAFETY, FIRE_SAFETY_SERVICE_INTERVAL_MONTHS, checkMaxCode = FIRE_EXTINGUISHER_CHECK_MAX_DAYS),
    // Rule: PM-MNT-010 — where present, registered and inspected like any asset; no interval is sourced: the certificate's day.
    // TODO(legal): PM-MNT-010 — the sectoral ordinances' inspection intervals for playgrounds, green areas and parking are not held.
    PLAYGROUND(ScheduledTasks.MNT_OUTDOOR_INSPECTION, null),
    GREEN_AREA(ScheduledTasks.MNT_OUTDOOR_INSPECTION, null),
    PARKING(ScheduledTasks.MNT_OUTDOOR_INSPECTION, null),
    OTHER(ScheduledTasks.MNT_INSTALLATION_INSPECTION, null);

    /** Whether the type owes routine checks between its periodic inspections: a lift's function checks, the extinguishers'. */
    val checked: Boolean get() = checkDefaultCode != null || checkMaxCode != null
}

enum class InspectionOutcome { PASSED, FAILED }

/** The periodic inspection (a fire installation's servicing), or the routine check between them (PM-MNT-007, PM-MNT-008). */
enum class InspectionKind { PERIODIC, CHECK }

/** Why an asset is not compliant on a day. */
enum class AssetLapse { NEVER_INSPECTED, INSPECTION_FAILED, INSPECTION_LAPSED, NO_SERVICE_CONTRACT, NEVER_CHECKED, CHECK_FAILED, CHECK_LAPSED }

data class RegisterAsset(val type: AssetType? = null, val description: String? = null, val enteredServiceOn: LocalDate? = null)
data class RecordServiceContract(val contractor: String? = null, val licenceRef: String? = null, val validFrom: LocalDate? = null, val validUntil: LocalDate? = null)
data class RecordInspection(
    val inspectedOn: LocalDate? = null, val inspector: String? = null, val documentId: UUID? = null, val outcome: InspectionOutcome? = null, val nextDueOn: LocalDate? = null,
    val kind: InspectionKind? = null,
)

data class ServiceContract(val contractId: UUID, val contractor: String, val licenceRef: String?, val validFrom: LocalDate, val validUntil: LocalDate?, val recordedAt: Instant)

/** An inspection as recorded, with the calendar task its next-due day became, that task's state on the day read, and its owner. */
data class Inspection(
    val inspectionId: UUID, val inspectedOn: LocalDate, val inspector: String, val documentId: UUID, val outcome: InspectionOutcome, val nextDueOn: LocalDate,
    val taskId: UUID, val recordedAt: Instant, val taskState: TaskState? = null, val owner: Role = Role.BM, val kind: InspectionKind = InspectionKind.PERIODIC,
)

/**
 * [firstInspectionTaskId]: the calendar task its registration raised for the first inspection (PM-MNT-009); null only for
 * an asset registered before MNT-07. [enteredServiceOn]: the day it entered service, where the manager states it (PM-MNT-007).
 */
data class Asset(
    val assetId: UUID, val type: AssetType, val description: String, val recordedAt: Instant, val contracts: List<ServiceContract>, val inspections: List<Inspection>,
    val firstInspectionTaskId: UUID? = null, val enteredServiceOn: LocalDate? = null,
)

/** An asset on a day: compliant only with none of [lapses]; [nextDueOn] its latest inspection's next-due day. */
data class AssetStanding(val asset: Asset, val on: LocalDate, val compliant: Boolean, val lapses: List<AssetLapse>, val nextDueOn: LocalDate?)

data class AssetRegister(val entranceId: UUID, val on: LocalDate, val assets: List<AssetStanding>)

/** The latest inspection of [kind] held by [on], if any. */
private fun Asset.latest(kind: InspectionKind, on: LocalDate? = null): Inspection? =
    inspections.filter { it.kind == kind && (on == null || !it.inspectedOn.isAfter(on)) }.maxWithOrNull(compareBy({ it.inspectedOn }, { it.recordedAt }))

/**
 * The day a first periodic inspection is owed by (Rule: PM-MNT-007): [enteredServiceOn] and the law's months to it, in
 * force the day the asset entered service, rolled off a weekend or holiday; none where either is missing — then it is owed
 * from registration.
 */
// Rule: PM-MNT-007, PM-SYS-004, PM-SYS-005
fun firstInspectionDue(type: AssetType, enteredServiceOn: LocalDate?): LocalDate? =
    enteredServiceOn?.let { monthsAfter(it, type.firstCode) }

/** [from] and the months the law holds for [code] on [from], through the one deadline utility; none where no row is held. */
// Rule: PM-SYS-004, PM-SYS-005
private fun monthsAfter(from: LocalDate, code: String?): LocalDate? =
    code?.let { constantInForce(it, from.toString()) }?.let { LocalDate.parse(statutoryMonthDeadline(from.toString(), it.value.toInt(), from.toString())) }

/**
 * An asset's standing on the legal date [on] (Rule: PM-MNT-007, PM-MNT-008, PM-MNT-009): its latest periodic inspection by
 * then decides — none (once the first is owed), failed, or past its next-due day is a lapse; a type that owes routine checks
 * is judged on its latest check the same way; a lift needs, besides, a service contract in force that day with a licensed
 * body's reference. Compliant only with no lapse — never assumed.
 */
// Rule: PM-MNT-007, PM-MNT-008, PM-MNT-009
fun assetStanding(asset: Asset, on: LocalDate): AssetStanding {
    val latest = asset.latest(InspectionKind.PERIODIC, on)
    val lapses = buildList {
        val firstDue = firstInspectionDue(asset.type, asset.enteredServiceOn)
        when {
            latest == null -> if (firstDue == null || on.isAfter(firstDue)) add(AssetLapse.NEVER_INSPECTED)
            latest.outcome == InspectionOutcome.FAILED -> add(AssetLapse.INSPECTION_FAILED)
            on.isAfter(latest.nextDueOn) -> add(AssetLapse.INSPECTION_LAPSED)
        }
        val check = asset.latest(InspectionKind.CHECK, on)
        if (asset.type.checked) when {
            check == null -> add(AssetLapse.NEVER_CHECKED)
            check.outcome == InspectionOutcome.FAILED -> add(AssetLapse.CHECK_FAILED)
            on.isAfter(check.nextDueOn) -> add(AssetLapse.CHECK_LAPSED)
        }
        val contracted = asset.contracts.any { !it.validFrom.isAfter(on) && (it.validUntil == null || !on.isAfter(it.validUntil)) && it.licenceRef != null }
        if (asset.type == AssetType.LIFT && !contracted) add(AssetLapse.NO_SERVICE_CONTRACT)
    }
    return AssetStanding(asset, on, lapses.isEmpty(), lapses, latest?.nextDueOn)
}

/**
 * The next-due day of an inspection (Rule: PM-MNT-007, PM-MNT-008, PM-MNT-009), each law row read in force on the
 * inspection day. Periodic: as the certificate states it, else the type's interval, else none — the caller must name it.
 * A check: as stated (the maker's interval), else the type's default days; never later than its most days allowed —
 * absent a stated day, that most. No interval is typed here. A day counted from the law's figure goes through the one
 * deadline utility, so it never falls on a weekend or holiday; a day the certificate or maker states is kept as stated.
 */
// Rule: PM-MNT-007, PM-MNT-008, PM-MNT-009, PM-SYS-004, PM-SYS-005
// TODO(legal): PM-MNT-007, PM-MNT-008 — recommended answer, not confirmed by counsel: the intervals are the law module's rows of 2026-12-24.
fun nextDue(type: AssetType, inspectedOn: LocalDate, stated: LocalDate?, kind: InspectionKind = InspectionKind.PERIODIC): LocalDate? {
    fun days(code: String?) = code?.let { constantInForce(it, inspectedOn.toString()) }
        ?.let { LocalDate.parse(statutoryDeadline(inspectedOn.toString(), it.value.toInt(), inspectedOn.toString())) }
    if (kind == InspectionKind.PERIODIC) return stated ?: monthsAfter(inspectedOn, type.intervalCode)
    require(type.checked) { "no routine check is owed by a $type: record its inspection (${type.ruleId})" }
    val most = days(type.checkMaxCode)
    require(stated == null || most == null || !stated.isAfter(most)) { "a check of the $type is due at most on $most (${type.ruleId})" }
    return stated ?: days(type.checkDefaultCode) ?: most
}

/** The calendar task an inspection's next obligation becomes (Rule: PM-MNT-006): owed by the manager, due its next-due day. */
// Rule: PM-MNT-006
fun inspectionTask(asset: Asset, i: Inspection): ScheduleTask = ScheduleTask(
    asset.type.ruleId, "${asset.assetId}/${i.inspectionId}", i.nextDueOn,
    "next ${if (i.kind == InspectionKind.CHECK) "routine check" else "periodic inspection"} of the ${asset.type} ${asset.assetId} (${asset.description}), owed by the entrance's manager: the inspection of " +
        "${i.inspectedOn} by ${i.inspector} (${i.outcome}, certificate ${i.documentId}) states it due ${i.nextDueOn}",
)

/**
 * The calendar task an asset owes from its registration (Rule: PM-MNT-007, PM-MNT-009): an installation never inspected is
 * not silent — its first inspection is due the day it is registered, so legal health shows it overdue until one is
 * recorded; a lift that states the day it entered service owes it by the law's months after that day instead.
 */
// Rule: PM-MNT-007, PM-MNT-009
fun firstInspectionTask(asset: Asset, registeredOn: LocalDate): ScheduleTask {
    val due = firstInspectionDue(asset.type, asset.enteredServiceOn)
    return ScheduleTask(
        asset.type.ruleId, "${asset.assetId}/first", due ?: registeredOn,
        "first inspection of the ${asset.type} ${asset.assetId} (${asset.description}), owed by the entrance's manager: registered $registeredOn with no inspection recorded" +
            (due?.let { ", in service since ${asset.enteredServiceOn}" } ?: ""),
    )
}

/** The module's asset tables, added to and read; all append-only — the database sees to that. */
@Repository
class AssetStore(private val jdbc: JdbcClient) {

    fun addAsset(entranceId: UUID, a: Asset, actedBy: UUID?) {
        jdbc.sql("INSERT INTO maintenance.asset (id, entrance_id, asset_type, description, recorded_at, acted_by, first_inspection_task_id, entered_service_on) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
            .params(a.assetId, entranceId, a.type.name, a.description, Timestamp.from(a.recordedAt), actedBy, a.firstInspectionTaskId, a.enteredServiceOn).update()
    }

    fun addContract(entranceId: UUID, assetId: UUID, c: ServiceContract, actedBy: UUID?) {
        jdbc.sql("INSERT INTO maintenance.asset_contract (id, asset_id, entrance_id, contractor, licence_ref, valid_from, valid_until, recorded_at, acted_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
            .params(c.contractId, assetId, entranceId, c.contractor, c.licenceRef, c.validFrom, c.validUntil, Timestamp.from(c.recordedAt), actedBy).update()
    }

    fun addInspection(entranceId: UUID, assetId: UUID, i: Inspection, actedBy: UUID?) {
        jdbc.sql("INSERT INTO maintenance.asset_inspection (id, asset_id, entrance_id, inspected_on, inspector, document_id, outcome, next_due_on, task_id, recorded_at, acted_by, kind) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
            .params(i.inspectionId, assetId, entranceId, i.inspectedOn, i.inspector, i.documentId, i.outcome.name, i.nextDueOn, i.taskId, Timestamp.from(i.recordedAt), actedBy, i.kind.name).update()
    }

    fun assets(entranceId: UUID): List<Asset> {
        val contracts = jdbc.sql("SELECT id, asset_id, contractor, licence_ref, valid_from, valid_until, recorded_at FROM maintenance.asset_contract WHERE entrance_id = ? ORDER BY valid_from, recorded_at")
            .param(entranceId).query { rs, _ ->
                rs.getObject("asset_id", UUID::class.java) to ServiceContract(
                    rs.getObject("id", UUID::class.java), rs.getString("contractor"), rs.getString("licence_ref"), rs.getObject("valid_from", LocalDate::class.java),
                    rs.getObject("valid_until", LocalDate::class.java), rs.getTimestamp("recorded_at").toInstant(),
                )
            }.list().groupBy({ it.first }, { it.second })
        val inspections = jdbc.sql("SELECT id, asset_id, inspected_on, inspector, document_id, outcome, next_due_on, task_id, recorded_at, kind FROM maintenance.asset_inspection WHERE entrance_id = ? ORDER BY inspected_on, recorded_at")
            .param(entranceId).query { rs, _ ->
                rs.getObject("asset_id", UUID::class.java) to Inspection(
                    rs.getObject("id", UUID::class.java), rs.getObject("inspected_on", LocalDate::class.java), rs.getString("inspector"), rs.getObject("document_id", UUID::class.java),
                    InspectionOutcome.valueOf(rs.getString("outcome")), rs.getObject("next_due_on", LocalDate::class.java), rs.getObject("task_id", UUID::class.java), rs.getTimestamp("recorded_at").toInstant(),
                    kind = InspectionKind.valueOf(rs.getString("kind")),
                )
            }.list().groupBy({ it.first }, { it.second })
        return jdbc.sql("SELECT id, asset_type, description, recorded_at, first_inspection_task_id, entered_service_on FROM maintenance.asset WHERE entrance_id = ? ORDER BY recorded_at, id")
            .param(entranceId).query { rs, _ ->
                val id = rs.getObject("id", UUID::class.java)
                Asset(id, AssetType.valueOf(rs.getString("asset_type")), rs.getString("description"), rs.getTimestamp("recorded_at").toInstant(), contracts[id].orEmpty(), inspections[id].orEmpty(), rs.getObject("first_inspection_task_id", UUID::class.java),
                    rs.getObject("entered_service_on", LocalDate::class.java))
            }.list()
    }
}

/**
 * An entrance's asset register (MNT-06, Rule: PM-MNT-006, PM-MNT-007, PM-MNT-008, PM-MNT-009). Recorded by the manager
 * and the board, read by them and the controller — the work orders' access, no line of its own. Each inspection's next
 * obligation is a task on compliance's calendar, met by the next inspection; the certificate is evidence's (ADR-003).
 * Serves BOTH modes.
 */
@Service
class Assets(
    private val store: AssetStore, private val policy: Policy, private val documents: Documents, private val calendar: ScheduledTasks, private val units: Units, private val clock: Clock,
) {

    // Rule: PM-MNT-007, PM-MNT-009
    @Transactional
    fun register(by: Asking, entranceId: UUID, asset: RegisterAsset): AssetStanding {
        val today = gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val type = requireNotNull(asset.type) { "the asset's type is required (PM-MNT-009)" }
        val description = clean(asset.description, 500, "what the asset is")   // not-legal: a column width
        require(asset.enteredServiceOn == null || !asset.enteredServiceOn.isAfter(today)) { "the day it entered service is not after today (PM-MNT-007)" }
        if (!units.entranceExists(entranceId)) throw NoSuchElementException("no entrance $entranceId")
        val id = UUID.randomUUID()
        val draft = Asset(id, type, description, now(), emptyList(), emptyList(), enteredServiceOn = asset.enteredServiceOn)
        store.addAsset(entranceId, draft.copy(firstInspectionTaskId = calendar.schedule(entranceId, firstInspectionTask(draft, today)).id), by.party)
        return standing(entranceId, id, today)
    }

    // Rule: PM-MNT-007
    @Transactional
    fun contract(by: Asking, entranceId: UUID, assetId: UUID, c: RecordServiceContract): AssetStanding {
        val today = gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val asset = asset(entranceId, assetId)
        val contractor = clean(c.contractor, 200, "the contractor")   // not-legal: a column width
        val licence = c.licenceRef?.let { clean(it, 100, "the licensed body's reference") }   // not-legal: a column width
        require(asset.type != AssetType.LIFT || licence != null) { "a lift's service contract is with a licensed body: its reference is required (PM-MNT-007)" }
        val from = requireNotNull(c.validFrom) { "the day the contract runs from is required (PM-MNT-007)" }
        require(c.validUntil == null || !c.validUntil.isBefore(from)) { "a contract ends on or after it starts" }
        store.addContract(entranceId, assetId, ServiceContract(UUID.randomUUID(), contractor, licence, from, c.validUntil, now()), by.party)
        return standing(entranceId, asset.assetId, today)
    }

    /** Records an inspection; its next obligation becomes a calendar task, and the one the previous inspection owed is met by it. */
    // Rule: PM-MNT-006, PM-MNT-007, PM-MNT-008, PM-MNT-009
    @Transactional
    fun inspect(by: Asking, entranceId: UUID, assetId: UUID, r: RecordInspection): AssetStanding {
        val today = gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val asset = asset(entranceId, assetId)
        val on = requireNotNull(r.inspectedOn) { "the day of the inspection is required (PM-MNT-009)" }
        require(!on.isAfter(today)) { "an inspection is recorded once held: not after today" }
        val kind = r.kind ?: InspectionKind.PERIODIC
        val previous = asset.latest(kind)
        require(previous == null || !on.isBefore(previous.inspectedOn)) { "the register runs forward: an inspection not before the latest recorded, ${previous?.inspectedOn}" }
        val inspector = clean(r.inspector, 200, "the inspector or inspecting body")   // not-legal: a column width
        val documentId = requireNotNull(r.documentId) { "the certificate's stored document is required (PM-MNT-006)" }
        val outcome = requireNotNull(r.outcome) { "the inspection's outcome is required (PM-MNT-009)" }
        val due = requireNotNull(nextDue(asset.type, on, r.nextDueOn, kind)) { "the next-due day as the certificate states it is required: no statutory interval is held for ${asset.type} (${asset.type.ruleId})" }
        require(!due.isBefore(on)) { "the next inspection is due on or after this one" }
        documents.find(entranceId, documentId) ?: throw NoSuchElementException("no document $documentId in entrance $entranceId")
        val draft = Inspection(UUID.randomUUID(), on, inspector, documentId, outcome, due, UUID(0, 0), now(), kind = kind)
        val inspection = draft.copy(taskId = calendar.schedule(entranceId, inspectionTask(asset, draft)).id)
        (previous?.taskId ?: asset.firstInspectionTaskId.takeIf { kind == InspectionKind.PERIODIC })?.let { calendar.complete(entranceId, it, on, "met by the inspection of $on by $inspector (${outcome.name}, certificate $documentId)") }
        store.addInspection(entranceId, assetId, inspection, by.party)
        return standing(entranceId, assetId, today)
    }

    // Rule: PM-MNT-006, PM-MNT-007, PM-MNT-009
    @Transactional(readOnly = true)
    fun register(by: Asking, entranceId: UUID): AssetRegister {
        val today = gate(by, Action.READ_WORK_ORDERS, entranceId)
        return AssetRegister(entranceId, today, withStates(entranceId, today).map { assetStanding(it, today) })
    }

    private fun standing(entranceId: UUID, assetId: UUID, on: LocalDate) = assetStanding(withStates(entranceId, on).single { it.assetId == assetId }, on)

    private fun asset(entranceId: UUID, assetId: UUID) = store.assets(entranceId).firstOrNull { it.assetId == assetId } ?: throw NoSuchElementException("no asset $assetId in entrance $entranceId")

    /** The entrance's assets, each inspection with its calendar task's state on [on]. */
    private fun withStates(entranceId: UUID, on: LocalDate): List<Asset> {
        val states = AssetType.entries.map { it.ruleId }.distinct().flatMap { calendar.onDay(entranceId, it, on) }.associate { it.task.id to it.state }
        return store.assets(entranceId).map { a -> a.copy(inspections = a.inspections.map { it.copy(taskState = states[it.taskId]) }) }
    }

    private fun clean(text: String?, max: Int, what: String): String =
        text.orEmpty().filterNot { it.isISOControl() }.trim().also { require(it.isNotEmpty() && it.length <= max) { "$what is named, in at most $max characters" } }

    /** Today in Sofia when the policy allows; otherwise refused. */
    private fun gate(by: Asking, action: Action, entranceId: UUID): LocalDate {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        if (by.login == null || !policy.decide(by, action, Resource.OfEntrance(entranceId), today).allowed) throw WorkOrderForbidden(action.governedBy)
        return today
    }

    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}
