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
import zues.app.evidence.DocumentKind
import zues.app.evidence.Documents
import zues.app.evidence.StoredDocument
import zues.app.identity_org.HouseRulesReading
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.app.registry.Units
import zues.kernel.toSofiaDate

/** The works an owner must not carry out (PM-MNT-011, чл. 6 ал. 1 т. 3, 5, 19 ЗУЕС). */
enum class ViolationKind { LOAD_BEARING_STRUCTURE, ARCHITECTURAL_APPEARANCE, SEIZURE_OF_COMMON_PARTS }

/** OPEN when recorded; CONFIRMED by a constative protocol; then REMEDIED or REFERRED, which closes it. */
enum class ViolationStatus { OPEN, CONFIRMED, REMEDIED, REFERRED }

data class RecordViolation(
    val unitId: UUID? = null, val kind: ViolationKind? = null, val description: String? = null,
    val observedOn: LocalDate? = null, val photoDocumentIds: List<UUID>? = null,
)
data class RecordViolationStep(val status: ViolationStatus? = null, val on: LocalDate? = null, val protocolDocumentId: UUID? = null, val note: String? = null)

data class ViolationStep(val status: ViolationStatus, val on: LocalDate, val protocolDocumentId: UUID?, val note: String?, val recordedAt: Instant)

/** The internal rules in force on the day the violation was seen — identity_org's version, named without its text. */
data class CitedHouseRules(val versionId: UUID, val number: Int)

/** A violation as recorded, with every change of its status in order; [status] is the latest. [houseRules] is null when none was in force. */
data class Violation(
    val violationId: UUID, val unitId: UUID?, val kind: ViolationKind, val description: String, val observedOn: LocalDate,
    val photoDocumentIds: List<UUID>, val houseRules: CitedHouseRules?, val recordedAt: Instant,
    val steps: List<ViolationStep> = emptyList(), val status: ViolationStatus = ViolationStatus.OPEN,
)

/** The status after [steps], in order (Rule: PM-MNT-011). */
// Rule: PM-MNT-011
fun violationStatus(steps: List<ViolationStep>): ViolationStatus = steps.lastOrNull()?.status ?: ViolationStatus.OPEN

/** Whether a violation in [from] may move to [to] (Rule: PM-MNT-011): OPEN → CONFIRMED → REMEDIED or REFERRED; nothing after. */
// Rule: PM-MNT-011
fun violationMayMove(from: ViolationStatus, to: ViolationStatus): Boolean = when (from) {
    ViolationStatus.OPEN -> to == ViolationStatus.CONFIRMED
    ViolationStatus.CONFIRMED -> to == ViolationStatus.REMEDIED || to == ViolationStatus.REFERRED
    ViolationStatus.REMEDIED, ViolationStatus.REFERRED -> false
}

// Rule: PM-SEC-010
internal val VIOLATION_DESCRIPTION = PersonalField("maintenance.violation.description")
internal val VIOLATION_NOTE = PersonalField("maintenance.violation_step.note")

/** The module's violation tables, added to and read; both append-only — the database sees to that. */
@Repository
class ViolationStore(private val jdbc: JdbcClient, private val cipher: FieldCipher) {

    // Rule: PM-SEC-010
    fun add(entranceId: UUID, v: Violation, actedBy: UUID?) {
        jdbc.sql("INSERT INTO maintenance.violation (id, entrance_id, unit_id, kind, description_sealed, observed_on, photo_document_ids, house_rules_version_id, house_rules_number, recorded_at, acted_by) VALUES (?, ?, ?, ?, ?, ?, ?::uuid[], ?, ?, ?, ?)")
            .params(v.violationId, entranceId, v.unitId, v.kind.name, cipher.seal(entranceId, VIOLATION_DESCRIPTION, v.description), v.observedOn, v.photoDocumentIds.joinToString(",", "{", "}"), v.houseRules?.versionId, v.houseRules?.number, Timestamp.from(v.recordedAt), actedBy).update()
    }

    // Rule: PM-SEC-010
    fun step(entranceId: UUID, violationId: UUID, s: ViolationStep, actedBy: UUID?) {
        jdbc.sql("INSERT INTO maintenance.violation_step (violation_id, entrance_id, status, on_day, protocol_document_id, note_sealed, recorded_at, acted_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
            .params(violationId, entranceId, s.status.name, s.on, s.protocolDocumentId, s.note?.let { cipher.seal(entranceId, VIOLATION_NOTE, it) }, Timestamp.from(s.recordedAt), actedBy).update()
    }

    fun violations(entranceId: UUID): List<Violation> {
        val steps = jdbc.sql("SELECT violation_id, status, on_day, protocol_document_id, note, note_sealed, recorded_at FROM maintenance.violation_step WHERE entrance_id = ? ORDER BY recorded_at")
            .param(entranceId).query { rs, _ ->
                rs.getObject("violation_id", UUID::class.java) to ViolationStep(
                    ViolationStatus.valueOf(rs.getString("status")), rs.getObject("on_day", LocalDate::class.java), rs.getObject("protocol_document_id", UUID::class.java),
                    rs.personal(cipher, entranceId, VIOLATION_NOTE), rs.getTimestamp("recorded_at").toInstant(),
                )
            }.list().groupBy({ it.first }, { it.second })
        return jdbc.sql("SELECT id, unit_id, kind, description, description_sealed, observed_on, photo_document_ids, house_rules_version_id, house_rules_number, recorded_at FROM maintenance.violation WHERE entrance_id = ? ORDER BY recorded_at, id")
            .param(entranceId).query { rs, _ ->
                val id = rs.getObject("id", UUID::class.java)
                @Suppress("UNCHECKED_CAST")
                val photos = (rs.getArray("photo_document_ids").array as Array<UUID>).toList()
                val rules = rs.getObject("house_rules_version_id", UUID::class.java)?.let { CitedHouseRules(it, rs.getInt("house_rules_number")) }
                val own = steps[id].orEmpty()
                Violation(
                    id, rs.getObject("unit_id", UUID::class.java), ViolationKind.valueOf(rs.getString("kind")), rs.personal(cipher, entranceId, VIOLATION_DESCRIPTION)!!,
                    rs.getObject("observed_on", LocalDate::class.java), photos, rules, rs.getTimestamp("recorded_at").toInstant(), own, violationStatus(own),
                )
            }.list()
    }
}

/**
 * The entrance's register of works that impair the load-bearing structure or the architectural appearance, or seize
 * common parts (MNT-08, Rule: PM-MNT-011). Each record links its photos, the version of the internal rules in force on
 * the day it was seen — identity_org's, read through its published [HouseRulesReading] — and, once confirmed, the
 * constative protocol; photos and protocol are evidence's documents (ADR-003). No fine and no deadline: none is sourced.
 * Recorded by the manager and the board, read by them and the controller — the work orders' access, no line of its own.
 * Serves BOTH modes.
 */
@Service
class Violations(
    private val store: ViolationStore, private val units: Units, private val houseRules: HouseRulesReading,
    private val documents: Documents, private val policy: Policy, private val clock: Clock,
) {

    // Rule: PM-GOV-017
    // Rule: PM-MNT-011
    @Transactional
    fun record(by: Asking, entranceId: UUID, r: RecordViolation): Violation {
        val today = gate(by, Action.RECORD_WORK_ORDER, entranceId)
        r.unitId?.let { if (units.entranceOf(it) != entranceId) throw NoSuchElementException("no unit $it in entrance $entranceId") }
        val kind = requireNotNull(r.kind) { "the kind is required: load-bearing structure, architectural appearance or seizure of common parts (PM-MNT-011)" }
        val description = clean(r.description, "what was seen", 2000)   // not-legal: a column width
        val observed = requireNotNull(r.observedOn) { "the day it was seen is required (PM-MNT-011)" }
        require(!observed.isAfter(today)) { "a violation is recorded once seen: not after today" }
        val photos = r.photoDocumentIds.orEmpty().distinct()
        require(photos.isNotEmpty()) { "a violation links its photos: at least one (PM-MNT-011)" }
        photos.forEach { require(document(entranceId, it).photoMetadata != null) { "document $it is not a photograph: it carries no capture time (PM-MNT-011, PM-DOC-009)" } }
        val rules = houseRules.inForceOn(entranceId, observed)?.let { CitedHouseRules(it.versionId, it.number) }
        val id = UUID.randomUUID()
        store.add(entranceId, Violation(id, r.unitId, kind, description, observed, photos, rules, now()), by.party)
        return read(entranceId, id)
    }

    // Rule: PM-MNT-011
    @Transactional
    fun step(by: Asking, entranceId: UUID, violationId: UUID, s: RecordViolationStep): Violation {
        val today = gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val v = read(entranceId, violationId)
        val to = requireNotNull(s.status) { "the status is required: confirmed, remedied or referred (PM-MNT-011)" }
        require(violationMayMove(v.status, to)) { "a violation ${v.status} does not become $to: open, then confirmed by the constative protocol, then remedied or referred (PM-MNT-011)" }
        val since = v.steps.lastOrNull()?.on ?: v.observedOn
        val on = requireNotNull(s.on) { "the day is required" }
        require(!on.isAfter(today) && !on.isBefore(since)) { "the day falls between $since and today" }
        if (to == ViolationStatus.CONFIRMED) requireNotNull(s.protocolDocumentId) { "a violation is confirmed by its constative protocol (PM-MNT-011)" }
        s.protocolDocumentId?.let { id ->
            val kind = document(entranceId, id).kind
            require(to != ViolationStatus.CONFIRMED || kind == DocumentKind.CONSTATIVE_PROTOCOL) { "document $id is a $kind, not a constative protocol (PM-MNT-011)" }
        }
        store.step(entranceId, violationId, ViolationStep(to, on, s.protocolDocumentId, s.note?.let { clean(it, "the note", 1000) }, now()), by.party)   // not-legal: a column width
        return read(entranceId, violationId)
    }

    // Rule: PM-MNT-011
    @Transactional(readOnly = true)
    fun violations(by: Asking, entranceId: UUID): List<Violation> {
        gate(by, Action.READ_WORK_ORDERS, entranceId)
        return store.violations(entranceId)
    }

    private fun read(entranceId: UUID, violationId: UUID): Violation =
        store.violations(entranceId).firstOrNull { it.violationId == violationId } ?: throw NoSuchElementException("no violation $violationId in entrance $entranceId")

    private fun document(entranceId: UUID, id: UUID): StoredDocument = documents.find(entranceId, id) ?: throw NoSuchElementException("no document $id in entrance $entranceId")

    private fun clean(text: String?, what: String, max: Int): String =
        text.orEmpty().filterNot { it.isISOControl() }.trim().also { require(it.isNotEmpty() && it.length <= max) { "$what is stated, in at most $max characters" } }

    /** Today in Sofia when the policy allows; otherwise refused. */
    private fun gate(by: Asking, action: Action, entranceId: UUID): LocalDate {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        if (by.login == null || !policy.decide(by, action, Resource.OfEntrance(entranceId), today).allowed) throw WorkOrderForbidden(action.governedBy)
        return today
    }

    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}
