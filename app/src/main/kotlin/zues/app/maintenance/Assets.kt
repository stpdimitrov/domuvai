package zues.app.maintenance

import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.assembly.GaDecisions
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
import zues.kernel.addCalendarDays
import zues.kernel.toSofiaDate
import zues.law.Constant
import zues.law.EVACUATION_PLAN_EXEMPT_CLASSES
import zues.law.FIRE_EXTINGUISHER_CHECK_MAX_DAYS
import zues.law.FIRE_SAFETY_SERVICE_INTERVAL_MONTHS
import zues.law.LIFT_FIRST_INSPECTION_MONTHS
import zues.law.LIFT_FUNCTION_CHECK_DEFAULT_DAYS
import zues.law.LIFT_INSPECTION_INTERVAL_MONTHS
import zues.law.VIDEO_FOOTAGE_RETENTION_DAYS
import zues.law.constantInForce
import zues.law.statutoryDeadline
import zues.law.statutoryMonthDeadline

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
    // Rule: PM-SEC-009 — video surveillance of the common parts: registered only on its basis ([Surveillance]); it owes no
    // inspection on the register, so it raises no task.
    CAMERA(ScheduledTasks.MNT_INSTALLATION_INSPECTION, null),
    OTHER(ScheduledTasks.MNT_INSTALLATION_INSPECTION, null);

    /** Whether the type owes routine checks between its periodic inspections: a lift's function checks, the extinguishers'. */
    val checked: Boolean get() = checkDefaultCode != null || checkMaxCode != null

    /** Whether the building profile must state the feature present before it is registered (PM-MNT-010). */
    val optional: Boolean get() = this == PLAYGROUND || this == GREEN_AREA || this == PARKING
}

enum class InspectionOutcome { PASSED, FAILED }

/**
 * What an inspection record is: the periodic inspection (a fire installation's servicing), the routine check between them
 * (PM-MNT-007, PM-MNT-008), or one of a fire-safety asset's own items (PM-MNT-008) — its evacuation signage, its evacuation
 * plan, its escape routes kept clear — each with its lapses: none recorded, failed (a route found blocked), past due.
 */
enum class InspectionKind(val label: String, val never: AssetLapse, val failed: AssetLapse, val lapsed: AssetLapse, val fireItem: Boolean = false) {
    PERIODIC("periodic inspection", AssetLapse.NEVER_INSPECTED, AssetLapse.INSPECTION_FAILED, AssetLapse.INSPECTION_LAPSED),
    CHECK("routine check", AssetLapse.NEVER_CHECKED, AssetLapse.CHECK_FAILED, AssetLapse.CHECK_LAPSED),
    SIGNAGE("check of the evacuation signage", AssetLapse.SIGNAGE_NEVER_CHECKED, AssetLapse.SIGNAGE_FAILED, AssetLapse.SIGNAGE_LAPSED, fireItem = true),
    EVACUATION_PLAN("review of the evacuation plan", AssetLapse.EVACUATION_PLAN_MISSING, AssetLapse.EVACUATION_PLAN_FAILED, AssetLapse.EVACUATION_PLAN_LAPSED, fireItem = true),
    ESCAPE_ROUTE("check that the escape routes are clear", AssetLapse.ESCAPE_ROUTE_NEVER_CHECKED, AssetLapse.ESCAPE_ROUTE_BLOCKED, AssetLapse.ESCAPE_ROUTE_LAPSED, fireItem = true),
}

/** Why an asset is not compliant on a day. */
enum class AssetLapse {
    NEVER_INSPECTED, INSPECTION_FAILED, INSPECTION_LAPSED, NO_SERVICE_CONTRACT, NEVER_CHECKED, CHECK_FAILED, CHECK_LAPSED,
    SIGNAGE_NEVER_CHECKED, SIGNAGE_FAILED, SIGNAGE_LAPSED, EVACUATION_PLAN_MISSING, EVACUATION_PLAN_FAILED, EVACUATION_PLAN_LAPSED,
    ESCAPE_ROUTE_NEVER_CHECKED, ESCAPE_ROUTE_BLOCKED, ESCAPE_ROUTE_LAPSED,
}

/**
 * [fireClass]: a fire-safety asset's building class of functional fire hazard, as its fire-safety documents name it (e.g. Ф1.3).
 * A camera's [lawfulBasis], [decisionId] and [signageDocumentId]: what its surveillance rests on (PM-SEC-009); no other type's.
 */
data class RegisterAsset(
    val type: AssetType? = null, val description: String? = null, val enteredServiceOn: LocalDate? = null, val fireClass: String? = null,
    val lawfulBasis: String? = null, val decisionId: String? = null, val signageDocumentId: UUID? = null,
)

/**
 * What a camera's surveillance of the common parts rests on (Rule: PM-SEC-009): the lawful basis stated, the general
 * assembly's passed decision, the signage's stored evidence, and the most days its footage may be kept — the law's row in
 * force the day it was registered, named by its day in force and source. The platform stores no footage.
 */
data class Surveillance(
    val lawfulBasis: String, val decisionId: String, val signageDocumentId: UUID, val retentionDays: Int, val retentionInForceFrom: LocalDate, val retentionSource: String,
)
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
 * [fireClass]: a fire-safety asset's building class, where the manager states it (PM-MNT-008).
 */
data class Asset(
    val assetId: UUID, val type: AssetType, val description: String, val recordedAt: Instant, val contracts: List<ServiceContract>, val inspections: List<Inspection>,
    val firstInspectionTaskId: UUID? = null, val enteredServiceOn: LocalDate? = null, val fireClass: String? = null, val surveillance: Surveillance? = null,
)

/** An asset on a day: compliant only with none of [lapses]; [nextDueOn] its latest inspection's next-due day. */
data class AssetStanding(val asset: Asset, val on: LocalDate, val compliant: Boolean, val lapses: List<AssetLapse>, val nextDueOn: LocalDate?)

/** The optional features an entrance states present or absent (Rule: PM-MNT-010); all three, so silence is never "absent". */
data class RecordFeatureProfile(val playground: Boolean? = null, val greenArea: Boolean? = null, val parking: Boolean? = null)

data class FeatureProfile(val playground: Boolean, val greenArea: Boolean, val parking: Boolean, val recordedAt: Instant)

/**
 * [profile]: the latest building profile recorded, none until one is (Rule: PM-MNT-010). [missingAssets]: the features it
 * states present with no asset of their type on the register — a lapse of the register, not of any one asset.
 */
data class AssetRegister(
    val entranceId: UUID, val on: LocalDate, val assets: List<AssetStanding>, val profile: FeatureProfile? = null, val missingAssets: List<AssetType> = emptyList(),
)

/** The optional asset types [profile] enables (Rule: PM-MNT-010): none until a profile is recorded. */
// Rule: PM-MNT-010
fun enabledTypes(profile: FeatureProfile?): List<AssetType> = listOfNotNull(
    AssetType.PLAYGROUND.takeIf { profile?.playground == true },
    AssetType.GREEN_AREA.takeIf { profile?.greenArea == true },
    AssetType.PARKING.takeIf { profile?.parking == true },
)

/** Whether an asset of [type] may be registered under [profile]: an optional type only where stated present. */
// Rule: PM-MNT-010
fun registrable(type: AssetType, profile: FeatureProfile?): Boolean = !type.optional || type in enabledTypes(profile)

/** The features [profile] states present that no asset of [registered] covers. */
// Rule: PM-MNT-010
fun missingAssets(profile: FeatureProfile?, registered: Collection<AssetType>): List<AssetType> = enabledTypes(profile).filter { it !in registered }

/**
 * A camera's surveillance basis on [on] (Rule: PM-SEC-009): a lawful basis stated, a decision named and the signage's
 * document named, else refused (IllegalArgumentException); the decision one [passed] answers true for, and a footage
 * retention the law holds in force on [on], else refused ([SurveillanceRefused]) — a retention not held is never
 * defaulted. [table] is the law's own; a test passes another.
 */
/** A camera refused on its basis (Rule: PM-SEC-009): its decision is no passed one, or no footage retention is held. */
class SurveillanceRefused(message: String) : RuntimeException(message)

// Rule: PM-SEC-009, PM-SYS-002
// TODO(legal): PM-SEC-009 — the footage retention is the law module's row VIDEO_FOOTAGE_RETENTION_DAYS; none is sourced, so none is registered.
fun surveillanceBasis(
    lawfulBasis: String?, decisionId: String?, signageDocumentId: UUID?, on: LocalDate, passed: (String) -> Boolean, table: List<Constant>? = null,
): Surveillance {
    val basis = lawfulBasis.orEmpty().filterNot { it.isISOControl() }.trim()
    require(basis.isNotEmpty() && basis.length <= 500) { "a camera states its lawful basis for the surveillance, in at most 500 characters (PM-SEC-009)" }   // not-legal: a column width
    val decision = decisionId?.trim().orEmpty()
    require(decision.isNotEmpty() && decision.length <= 100) { "a camera is enabled by a general-assembly decision: name it by its id (PM-SEC-009)" }   // not-legal: a column width
    val signage = requireNotNull(signageDocumentId) { "a camera's signage is evidenced by a stored document: name it (PM-SEC-009)" }
    if (!passed(decision)) throw SurveillanceRefused("video surveillance is enabled by the general assembly: $decision is no passed decision of it (PM-SEC-009)")
    val retention = (if (table == null) constantInForce(VIDEO_FOOTAGE_RETENTION_DAYS, on.toString()) else constantInForce(VIDEO_FOOTAGE_RETENTION_DAYS, on.toString(), table))
        ?: throw SurveillanceRefused("no footage retention is held in force on $on: a camera is registered only once one is configured (PM-SEC-009)")
    return Surveillance(basis, decision, signage, retention.value.toInt(), LocalDate.parse(retention.inForceFrom), retention.source)
}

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
 * Whether a building of [fireClass] owes no evacuation plan on [on] (Rule: PM-MNT-008): only a class the law's row in force
 * that day names. A class not stated is not exempt — the plan is owed until the manager states one the law exempts.
 */
// Rule: PM-MNT-008
// TODO(legal): PM-MNT-008 — the exempt classes are the law module's row of 2026-12-24, not confirmed by counsel.
fun evacuationPlanExempt(fireClass: String?, on: LocalDate): Boolean =
    fireClass != null && constantInForce(EVACUATION_PLAN_EXEMPT_CLASSES, on.toString())?.value?.split(',')?.any { it.trim() == fireClass } == true

/**
 * What an asset owes on [on] (Rule: PM-MNT-007, PM-MNT-008, PM-MNT-009): its periodic inspection; its routine checks where
 * its type owes them; a fire-safety asset, besides, its evacuation signage and clear escape routes, and its evacuation plan
 * unless its building's class is exempt.
 */
// Rule: PM-MNT-007, PM-MNT-008, PM-MNT-009
fun owedKinds(asset: Asset, on: LocalDate): List<InspectionKind> = InspectionKind.entries.filter {
    when {
        asset.type == AssetType.CAMERA -> false   // Rule: PM-SEC-009 — its basis, not an inspection, is what it owes
        it == InspectionKind.CHECK -> asset.type.checked
        it == InspectionKind.EVACUATION_PLAN -> asset.type == AssetType.FIRE_SAFETY && !evacuationPlanExempt(asset.fireClass, on)
        it.fireItem -> asset.type == AssetType.FIRE_SAFETY
        else -> true
    }
}

/**
 * An asset's standing on the legal date [on] (Rule: PM-MNT-007, PM-MNT-008, PM-MNT-009): for each thing it owes, its latest
 * record by then decides — none (for the periodic inspection, once the first is owed), failed, or past its next-due day is
 * a lapse; a lift needs, besides, a service contract in force that day with a licensed body's reference. Compliant only
 * with no lapse — never assumed.
 */
// Rule: PM-MNT-007, PM-MNT-008, PM-MNT-009
fun assetStanding(asset: Asset, on: LocalDate): AssetStanding {
    val latest = asset.latest(InspectionKind.PERIODIC, on)
    val lapses = buildList {
        val firstDue = firstInspectionDue(asset.type, asset.enteredServiceOn)
        for (kind in owedKinds(asset, on)) {
            val held = asset.latest(kind, on)
            when {
                held == null -> if (kind != InspectionKind.PERIODIC || firstDue == null || on.isAfter(firstDue)) add(kind.never)
                held.outcome == InspectionOutcome.FAILED -> add(kind.failed)
                on.isAfter(held.nextDueOn) -> add(kind.lapsed)
            }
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
 * absent a stated day, that most. A fire-safety item (signage, evacuation plan, escape routes): as stated, or none — no
 * interval is held for them. No interval is typed here. A default counted from the law's figure goes through the one
 * deadline utility, so it never falls on a weekend or holiday; a most is a safety maximum, counted in calendar days and
 * never rolled forward; a day the certificate or maker states is kept as stated.
 */
// Rule: PM-MNT-007, PM-MNT-008, PM-MNT-009, PM-SYS-004, PM-SYS-005
// TODO(legal): PM-MNT-007, PM-MNT-008 — recommended answer, not confirmed by counsel: the intervals are the law module's rows of 2026-12-24.
fun nextDue(type: AssetType, inspectedOn: LocalDate, stated: LocalDate?, kind: InspectionKind = InspectionKind.PERIODIC): LocalDate? {
    fun held(code: String?) = code?.let { constantInForce(it, inspectedOn.toString()) }?.value?.toInt()
    if (kind == InspectionKind.PERIODIC) return stated ?: monthsAfter(inspectedOn, type.intervalCode)
    if (kind.fireItem) return stated.also { require(type == AssetType.FIRE_SAFETY) { "the ${kind.label} is a fire-safety asset's (PM-MNT-008)" } }
    require(type.checked) { "no routine check is owed by a $type: record its inspection (${type.ruleId})" }
    val most = held(type.checkMaxCode)?.let { LocalDate.parse(addCalendarDays(inspectedOn.toString(), it)) }
    require(stated == null || most == null || !stated.isAfter(most)) { "a check of the $type is due at most on $most (${type.ruleId})" }
    return stated ?: held(type.checkDefaultCode)?.let { LocalDate.parse(statutoryDeadline(inspectedOn.toString(), it, inspectedOn.toString())) } ?: most
}

/**
 * The calendar task an inspection's next obligation becomes (Rule: PM-MNT-006): owed by the manager, due its next-due day.
 * Its text names no inspector: who that was is personal and stored only sealed, on the inspection (PM-SEC-010).
 */
// Rule: PM-MNT-006
fun inspectionTask(asset: Asset, i: Inspection): ScheduleTask = ScheduleTask(
    asset.type.ruleId, "${asset.assetId}/${i.inspectionId}", i.nextDueOn,
    "next ${i.kind.label} of the ${asset.type} ${asset.assetId} (${asset.description}), owed by the entrance's manager: the inspection of " +
        "${i.inspectedOn} (${i.outcome}, certificate ${i.documentId}) states it due ${i.nextDueOn}",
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

// Rule: PM-SEC-010
internal val CONTRACTOR_OF_CONTRACT = PersonalField("maintenance.asset_contract.contractor")
internal val INSPECTOR = PersonalField("maintenance.asset_inspection.inspector")

/** The module's asset tables, added to and read; all append-only — the database sees to that. */
@Repository
class AssetStore(private val jdbc: JdbcClient, private val cipher: FieldCipher) {

    fun addAsset(entranceId: UUID, a: Asset, actedBy: UUID?) {
        val v = a.surveillance
        jdbc.sql("INSERT INTO maintenance.asset (id, entrance_id, asset_type, description, recorded_at, acted_by, first_inspection_task_id, entered_service_on, fire_class, " +
            "lawful_basis, surveillance_decision_id, signage_document_id, footage_retention_days, footage_retention_from, footage_retention_source) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
            .params(a.assetId, entranceId, a.type.name, a.description, Timestamp.from(a.recordedAt), actedBy, a.firstInspectionTaskId, a.enteredServiceOn, a.fireClass,
                v?.lawfulBasis, v?.decisionId, v?.signageDocumentId, v?.retentionDays, v?.retentionInForceFrom, v?.retentionSource).update()
    }

    fun addProfile(entranceId: UUID, p: FeatureProfile, actedBy: UUID?) {
        jdbc.sql("INSERT INTO maintenance.feature_profile (id, entrance_id, playground, green_area, parking, recorded_at, acted_by) VALUES (?, ?, ?, ?, ?, ?, ?)")
            .params(UUID.randomUUID(), entranceId, p.playground, p.greenArea, p.parking, Timestamp.from(p.recordedAt), actedBy).update()
    }

    /** The latest profile recorded, if any. */
    fun profile(entranceId: UUID): FeatureProfile? =
        jdbc.sql("SELECT playground, green_area, parking, recorded_at FROM maintenance.feature_profile WHERE entrance_id = ? ORDER BY recorded_at DESC, id LIMIT 1")
            .param(entranceId).query { rs, _ ->
                FeatureProfile(rs.getBoolean("playground"), rs.getBoolean("green_area"), rs.getBoolean("parking"), rs.getTimestamp("recorded_at").toInstant())
            }.optional().orElse(null)

    // Rule: PM-SEC-010
    fun addContract(entranceId: UUID, assetId: UUID, c: ServiceContract, actedBy: UUID?) {
        jdbc.sql("INSERT INTO maintenance.asset_contract (id, asset_id, entrance_id, contractor_sealed, licence_ref, valid_from, valid_until, recorded_at, acted_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
            .params(c.contractId, assetId, entranceId, cipher.seal(entranceId, CONTRACTOR_OF_CONTRACT, c.contractor), c.licenceRef, c.validFrom, c.validUntil, Timestamp.from(c.recordedAt), actedBy).update()
    }

    // Rule: PM-SEC-010
    fun addInspection(entranceId: UUID, assetId: UUID, i: Inspection, actedBy: UUID?) {
        jdbc.sql("INSERT INTO maintenance.asset_inspection (id, asset_id, entrance_id, inspected_on, inspector_sealed, document_id, outcome, next_due_on, task_id, recorded_at, acted_by, kind) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
            .params(i.inspectionId, assetId, entranceId, i.inspectedOn, cipher.seal(entranceId, INSPECTOR, i.inspector), i.documentId, i.outcome.name, i.nextDueOn, i.taskId, Timestamp.from(i.recordedAt), actedBy, i.kind.name).update()
    }

    fun assets(entranceId: UUID): List<Asset> {
        val contracts = jdbc.sql("SELECT id, asset_id, contractor, contractor_sealed, licence_ref, valid_from, valid_until, recorded_at FROM maintenance.asset_contract WHERE entrance_id = ? ORDER BY valid_from, recorded_at")
            .param(entranceId).query { rs, _ ->
                rs.getObject("asset_id", UUID::class.java) to ServiceContract(
                    rs.getObject("id", UUID::class.java), rs.personal(cipher, entranceId, CONTRACTOR_OF_CONTRACT)!!, rs.getString("licence_ref"), rs.getObject("valid_from", LocalDate::class.java),
                    rs.getObject("valid_until", LocalDate::class.java), rs.getTimestamp("recorded_at").toInstant(),
                )
            }.list().groupBy({ it.first }, { it.second })
        val inspections = jdbc.sql("SELECT id, asset_id, inspected_on, inspector, inspector_sealed, document_id, outcome, next_due_on, task_id, recorded_at, kind FROM maintenance.asset_inspection WHERE entrance_id = ? ORDER BY inspected_on, recorded_at")
            .param(entranceId).query { rs, _ ->
                rs.getObject("asset_id", UUID::class.java) to Inspection(
                    rs.getObject("id", UUID::class.java), rs.getObject("inspected_on", LocalDate::class.java), rs.personal(cipher, entranceId, INSPECTOR)!!, rs.getObject("document_id", UUID::class.java),
                    InspectionOutcome.valueOf(rs.getString("outcome")), rs.getObject("next_due_on", LocalDate::class.java), rs.getObject("task_id", UUID::class.java), rs.getTimestamp("recorded_at").toInstant(),
                    kind = InspectionKind.valueOf(rs.getString("kind")),
                )
            }.list().groupBy({ it.first }, { it.second })
        return jdbc.sql("SELECT id, asset_type, description, recorded_at, first_inspection_task_id, entered_service_on, fire_class, lawful_basis, surveillance_decision_id, signage_document_id, " +
            "footage_retention_days, footage_retention_from, footage_retention_source FROM maintenance.asset WHERE entrance_id = ? ORDER BY recorded_at, id")
            .param(entranceId).query { rs, _ ->
                val id = rs.getObject("id", UUID::class.java)
                val surveillance = rs.getString("surveillance_decision_id")?.let {
                    Surveillance(rs.getString("lawful_basis"), it, rs.getObject("signage_document_id", UUID::class.java), rs.getInt("footage_retention_days"),
                        rs.getObject("footage_retention_from", LocalDate::class.java), rs.getString("footage_retention_source"))
                }
                Asset(id, AssetType.valueOf(rs.getString("asset_type")), rs.getString("description"), rs.getTimestamp("recorded_at").toInstant(), contracts[id].orEmpty(), inspections[id].orEmpty(), rs.getObject("first_inspection_task_id", UUID::class.java),
                    rs.getObject("entered_service_on", LocalDate::class.java), rs.getString("fire_class"), surveillance)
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
    private val store: AssetStore, private val policy: Policy, private val documents: Documents, private val calendar: ScheduledTasks, private val units: Units,
    private val decisions: GaDecisions, private val clock: Clock,
) {

    // Rule: PM-MNT-007, PM-MNT-008, PM-MNT-009, PM-MNT-010, PM-SEC-009
    @Transactional
    fun register(by: Asking, entranceId: UUID, asset: RegisterAsset): AssetStanding {
        val today = gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val type = requireNotNull(asset.type) { "the asset's type is required (PM-MNT-009)" }
        val description = clean(asset.description, 500, "what the asset is")   // not-legal: a column width
        require(asset.enteredServiceOn == null || !asset.enteredServiceOn.isAfter(today)) { "the day it entered service is not after today (PM-MNT-007)" }
        val fireClass = asset.fireClass?.let { clean(it, 10, "the building's fire-hazard class") }   // not-legal: a column width
        require(fireClass == null || type == AssetType.FIRE_SAFETY) { "a building's fire-hazard class is stated on its fire-safety asset (PM-MNT-008)" }
        if (!units.entranceExists(entranceId)) throw NoSuchElementException("no entrance $entranceId")
        require(registrable(type, store.profile(entranceId))) { "a $type is registered only where the entrance's building profile states it present (PM-MNT-010)" }
        require(type == AssetType.CAMERA || (asset.lawfulBasis == null && asset.decisionId == null && asset.signageDocumentId == null)) { "a surveillance basis is a camera's (PM-SEC-009)" }
        val surveillance = if (type != AssetType.CAMERA) null else surveillanceBasis(asset.lawfulBasis, asset.decisionId, asset.signageDocumentId, today, { decisions.passed(entranceId, it) })
            .also { documents.find(entranceId, it.signageDocumentId) ?: throw NoSuchElementException("no document ${it.signageDocumentId} in entrance $entranceId") }
        val id = UUID.randomUUID()
        val draft = Asset(id, type, description, now(), emptyList(), emptyList(), enteredServiceOn = asset.enteredServiceOn, fireClass = fireClass, surveillance = surveillance)
        store.addAsset(entranceId, if (surveillance != null) draft else draft.copy(firstInspectionTaskId = calendar.schedule(entranceId, firstInspectionTask(draft, today)).id), by.party)
        return standing(entranceId, id, today)
    }

    /** Records the entrance's optional features; the latest recorded stands. Assets already registered stay, and keep owing. */
    // Rule: PM-MNT-010
    @Transactional
    fun profile(by: Asking, entranceId: UUID, r: RecordFeatureProfile): AssetRegister {
        val today = gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val stated = "state whether the entrance has a playground, a common green area and parking: all three (PM-MNT-010)"
        val profile = FeatureProfile(requireNotNull(r.playground) { stated }, requireNotNull(r.greenArea) { stated }, requireNotNull(r.parking) { stated }, now())
        if (!units.entranceExists(entranceId)) throw NoSuchElementException("no entrance $entranceId")
        store.addProfile(entranceId, profile, by.party)
        return registerOn(entranceId, today)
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
        require(asset.type != AssetType.CAMERA) { "a camera owes no inspection on the register: its basis is its decision, signage and retention (PM-SEC-009)" }
        val on = requireNotNull(r.inspectedOn) { "the day of the inspection is required (PM-MNT-009)" }
        require(!on.isAfter(today)) { "an inspection is recorded once held: not after today" }
        val kind = r.kind ?: InspectionKind.PERIODIC
        require(kind != InspectionKind.EVACUATION_PLAN || !evacuationPlanExempt(asset.fireClass, on)) { "no evacuation plan is required of a building of class ${asset.fireClass} (PM-MNT-008)" }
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
        (previous?.taskId ?: asset.firstInspectionTaskId.takeIf { kind == InspectionKind.PERIODIC })?.let { calendar.complete(entranceId, it, on, "met by the inspection of $on (${outcome.name}, certificate $documentId)") }
        store.addInspection(entranceId, assetId, inspection, by.party)
        return standing(entranceId, assetId, today)
    }

    // Rule: PM-MNT-006, PM-MNT-007, PM-MNT-009, PM-MNT-010
    @Transactional(readOnly = true)
    fun register(by: Asking, entranceId: UUID): AssetRegister = registerOn(entranceId, gate(by, Action.READ_WORK_ORDERS, entranceId))

    private fun registerOn(entranceId: UUID, today: LocalDate): AssetRegister {
        val assets = withStates(entranceId, today)
        val profile = store.profile(entranceId)
        return AssetRegister(entranceId, today, assets.map { assetStanding(it, today) }, profile, missingAssets(profile, assets.map { it.type }))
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
