package zues.app.maintenance

import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.evidence.Documents
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.app.registry.Units
import zues.kernel.addCalendarDays
import zues.kernel.toSofiaDate

/** How urgent the manager finds a reported defect (PM-MNT-014) — the class its SLA is set for. */
enum class UrgencyClass { EMERGENCY, URGENT, ROUTINE }

/** Where a report stands: as reported, triaged to a class, a work order raised from it, resolved. */
enum class DefectStatus { REPORTED, TRIAGED, CONVERTED, RESOLVED }

/** A defect as reported: where — a unit of the entrance or a named common part, one of the two — what, and its photos. */
data class ReportDefect(val unitId: UUID? = null, val commonPart: String? = null, val description: String? = null, val photoDocumentIds: List<UUID>? = null)
data class TriageDefect(val urgency: UrgencyClass? = null)
data class ConvertDefect(val workClass: WorkClass? = null)
data class RecordDefectSla(val urgency: UrgencyClass? = null, val effectiveFrom: LocalDate? = null, val days: Int? = null)

/** The entrance's own SLA for [urgency] from [effectiveFrom]: [days] Sofia calendar days from the day reported to resolve. Practice, not statute. */
data class DefectSla(val settingId: UUID, val urgency: UrgencyClass, val effectiveFrom: LocalDate, val days: Int, val recordedAt: Instant)

data class DefectEntry(val seq: Int, val status: DefectStatus, val urgency: UrgencyClass?, val workOrderId: UUID?, val recordedAt: Instant)

/** A report with its status — its last entry — and, once triaged under a setting, the day it is due and whether it is overdue. */
data class DefectReport(
    val defectReportId: UUID, val reportedBy: UUID, val unitId: UUID?, val commonPart: String?, val description: String, val photoDocumentIds: List<UUID>,
    val reportedOn: LocalDate, val status: DefectStatus, val urgency: UrgencyClass?, val workOrderId: UUID?, val dueOn: LocalDate?, val overdue: Boolean,
    val history: List<DefectEntry>,
)

/** The policy refused the caller → 403 naming the rule. */
class DefectForbidden(val ruleId: String) : RuntimeException("refused by $ruleId")

/** The setting for [urgency] in force on [day]: the latest effective by then, the later recorded on a tie; none → null. */
// Rule: PM-MNT-014
fun defectSlaOn(settings: List<DefectSla>, urgency: UrgencyClass, day: LocalDate): DefectSla? =
    settings.filter { it.urgency == urgency && !it.effectiveFrom.isAfter(day) }.maxWithOrNull(compareBy<DefectSla>({ it.effectiveFrom }, { it.recordedAt }))

/** Due [sla]'s days after the day reported, in Sofia calendar days (PM-SYS-004); overdue once [resolvedOn] — or, unresolved, [today] — is after it. */
// Rule: PM-MNT-014
fun defectDue(reportedOn: LocalDate, sla: DefectSla?, resolvedOn: LocalDate?, today: LocalDate): Pair<LocalDate?, Boolean> {
    val due = sla?.let { LocalDate.parse(addCalendarDays(reportedOn.toString(), it.days)) } ?: return null to false
    return due to (resolvedOn ?: today).isAfter(due)
}

// Rule: PM-SEC-010
internal val DEFECT_DESCRIPTION = PersonalField("maintenance.defect_report.description")

/** The module's defect tables, added to and read; all append-only — the database sees to that. */
@Repository
class DefectStore(private val jdbc: JdbcClient, private val cipher: FieldCipher) {

    // Rule: PM-SEC-010
    fun add(entranceId: UUID, id: UUID, by: UUID, r: ReportDefect, description: String, photos: List<UUID>, on: LocalDate, at: Instant) {
        jdbc.sql("INSERT INTO maintenance.defect_report (id, entrance_id, reported_by, unit_id, common_part, description_sealed, photo_document_ids, reported_on, recorded_at) VALUES (?, ?, ?, ?, ?, ?, ?::uuid[], ?, ?)")
            .params(id, entranceId, by, r.unitId, r.commonPart, cipher.seal(entranceId, DEFECT_DESCRIPTION, description), photos.joinToString(",", "{", "}"), on, Timestamp.from(at)).update()
    }

    fun addEntry(entranceId: UUID, reportId: UUID, e: DefectEntry, actedBy: UUID?) {
        jdbc.sql("INSERT INTO maintenance.defect_report_entry (defect_report_id, entrance_id, seq, status, urgency, work_order_id, recorded_at, acted_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
            .params(reportId, entranceId, e.seq, e.status.name, e.urgency?.name, e.workOrderId, Timestamp.from(e.recordedAt), actedBy).update()
    }

    fun addSla(entranceId: UUID, s: DefectSla, actedBy: UUID?) {
        jdbc.sql("INSERT INTO maintenance.defect_sla_setting (id, entrance_id, urgency, effective_from, days, recorded_at, acted_by) VALUES (?, ?, ?, ?, ?, ?, ?)")
            .params(s.settingId, entranceId, s.urgency.name, s.effectiveFrom, s.days, Timestamp.from(s.recordedAt), actedBy).update()
    }

    fun slas(entranceId: UUID): List<DefectSla> =
        jdbc.sql("SELECT id, urgency, effective_from, days, recorded_at FROM maintenance.defect_sla_setting WHERE entrance_id = ? ORDER BY effective_from, recorded_at")
            .param(entranceId).query { rs, _ ->
                DefectSla(rs.getObject("id", UUID::class.java), UrgencyClass.valueOf(rs.getString("urgency")), rs.getObject("effective_from", LocalDate::class.java), rs.getInt("days"), rs.getTimestamp("recorded_at").toInstant())
            }.list()

    /** When each of the entrance's reports was recorded: the moment a firm's service level counts from (PM-PMC-012). */
    fun reportedAt(entranceId: UUID): Map<UUID, Instant> =
        jdbc.sql("SELECT id, recorded_at FROM maintenance.defect_report WHERE entrance_id = ?").param(entranceId)
            .query { rs, _ -> rs.getObject("id", UUID::class.java) to rs.getTimestamp("recorded_at").toInstant() }.list().toMap()

    /** The entrance's reports — only [reportedBy]'s when named — as read on [today]. */
    fun reports(entranceId: UUID, today: LocalDate, reportedBy: UUID? = null): List<DefectReport> {
        val entries = jdbc.sql("SELECT defect_report_id, seq, status, urgency, work_order_id, recorded_at FROM maintenance.defect_report_entry WHERE entrance_id = ? ORDER BY seq")
            .param(entranceId).query { rs, _ ->
                rs.getObject("defect_report_id", UUID::class.java) to DefectEntry(
                    rs.getInt("seq"), DefectStatus.valueOf(rs.getString("status")), rs.getString("urgency")?.let(UrgencyClass::valueOf),
                    rs.getObject("work_order_id", UUID::class.java), rs.getTimestamp("recorded_at").toInstant(),
                )
            }.list().groupBy({ it.first }, { it.second })
        val slas = slas(entranceId)
        return jdbc.sql(
            "SELECT id, reported_by, unit_id, common_part, description, description_sealed, photo_document_ids, reported_on FROM maintenance.defect_report " +
                "WHERE entrance_id = ? AND (?::uuid IS NULL OR reported_by = ?::uuid) ORDER BY reported_on, recorded_at, id",
        ).params(entranceId, reportedBy, reportedBy).query { rs, _ ->
            val id = rs.getObject("id", UUID::class.java)
            val on = rs.getObject("reported_on", LocalDate::class.java)
            val history = entries[id].orEmpty()
            val urgency = history.lastOrNull { it.urgency != null }?.urgency
            val resolvedOn = history.firstOrNull { it.status == DefectStatus.RESOLVED }?.let { LocalDate.parse(toSofiaDate(it.recordedAt)) }
            val (due, overdue) = defectDue(on, urgency?.let { defectSlaOn(slas, it, on) }, resolvedOn, today)
            @Suppress("UNCHECKED_CAST")
            DefectReport(
                id, rs.getObject("reported_by", UUID::class.java), rs.getObject("unit_id", UUID::class.java), rs.getString("common_part"), rs.personal(cipher, entranceId, DEFECT_DESCRIPTION)!!,
                (rs.getArray("photo_document_ids").array as Array<UUID>).toList(), on, history.lastOrNull()?.status ?: DefectStatus.REPORTED, urgency,
                history.firstNotNullOfOrNull { it.workOrderId }, due, overdue, history,
            )
        }.list()
    }
}

/**
 * Residents' defect reports (MNT-11, Rule: PM-MNT-014): an owner or user reports a defect with its photos — evidence's
 * photographs (ADR-003) — and its location, and reads their own reports with their status; the manager and the board
 * triage each to an urgency class, raise a work order from it and resolve it — the work orders' access, no line of its
 * own. The SLA per class is the entrance's own dated setting, in Sofia calendar days from the day reported: practice,
 * not statute, so no number of it lives in zues.law and with none in force a report has no due day. Serves BOTH modes.
 */
@Service
class DefectReports(
    private val store: DefectStore, private val orders: WorkOrders, private val units: Units,
    private val documents: Documents, private val policy: Policy, private val clock: Clock,
) {

    // Rule: PM-MNT-014
    @Transactional
    fun report(by: Asking, entranceId: UUID, r: ReportDefect): DefectReport {
        val today = gate(by, Action.REPORT_DEFECT, entranceId)
        val party = by.party ?: throw DefectForbidden(Action.REPORT_DEFECT.governedBy)
        val part = r.commonPart?.filterNot { it.isISOControl() }?.trim()?.takeIf { it.isNotEmpty() }
        require((r.unitId == null) != (part == null)) { "a defect is located in a unit of the entrance or in a named common part, one of the two (PM-MNT-014)" }
        require(part == null || part.length <= 200) { "the common part is named in at most 200 characters (PM-MNT-014)" }   // not-legal: a column width
        r.unitId?.let { if (units.entranceOf(it) != entranceId) throw NoSuchElementException("no unit $it in entrance $entranceId") }
        val description = r.description.orEmpty().filterNot { it.isISOControl() && it !in "\n\t" }.trim()
        require(description.isNotEmpty() && description.length <= 2000) { "what the defect is is required, in at most 2000 characters (PM-MNT-014)" }   // not-legal: a column width
        val photos = r.photoDocumentIds.orEmpty().distinct()
        require(photos.isNotEmpty()) { "a defect is reported with its photos: at least one (PM-MNT-014)" }
        photos.forEach {
            val doc = documents.find(entranceId, it) ?: throw NoSuchElementException("no document $it in entrance $entranceId")
            require(doc.photoMetadata != null) { "document $it is not a photograph: it carries no capture time (PM-MNT-014, PM-DOC-009)" }
        }
        val id = UUID.randomUUID()
        store.add(entranceId, id, party, r.copy(commonPart = part), description, photos, today, now())
        return read(entranceId, id, today)
    }

    /** The caller's own reports, with their status: nobody else's (Rule: PM-MNT-014). */
    // Rule: PM-MNT-014
    @Transactional(readOnly = true)
    fun mine(by: Asking, entranceId: UUID): List<DefectReport> {
        val today = gate(by, Action.READ_OWN_DEFECTS, entranceId)
        return store.reports(entranceId, today, by.party ?: return emptyList())
    }

    // Rule: PM-MNT-014
    @Transactional(readOnly = true)
    fun all(by: Asking, entranceId: UUID): List<DefectReport> = store.reports(entranceId, gate(by, Action.READ_WORK_ORDERS, entranceId))

    // Rule: PM-MNT-014
    @Transactional
    fun triage(by: Asking, entranceId: UUID, reportId: UUID, t: TriageDefect): DefectReport {
        val urgency = requireNotNull(t.urgency) { "the urgency class is required: one of ${UrgencyClass.entries} (PM-MNT-014)" }
        return step(by, entranceId, reportId) { DefectEntry(it, DefectStatus.TRIAGED, urgency, null, now()) }
    }

    /** A work order is raised from the report, once, in the class the manager gives it — the work orders' own route (PM-MNT-001). */
    // Rule: PM-MNT-014
    @Transactional
    fun convert(by: Asking, entranceId: UUID, reportId: UUID, c: ConvertDefect): DefectReport {
        val workClass = requireNotNull(c.workClass) { "a work order's class is required: one of ${WorkClass.entries} (PM-MNT-001)" }
        return step(by, entranceId, reportId) { seq ->
            val report = store.reports(entranceId, today()).single { it.defectReportId == reportId }
            check(report.workOrderId == null) { "a work order is already raised from defect report $reportId (PM-MNT-014)" }
            val order = orders.raise(by, entranceId, RaiseWorkOrder(report.description, workClass))
            DefectEntry(seq, DefectStatus.CONVERTED, null, order.workOrderId, now())
        }
    }

    // Rule: PM-MNT-014
    @Transactional
    fun resolve(by: Asking, entranceId: UUID, reportId: UUID): DefectReport =
        step(by, entranceId, reportId) { DefectEntry(it, DefectStatus.RESOLVED, null, null, now()) }

    // Rule: PM-MNT-014
    @Transactional
    fun recordSla(by: Asking, entranceId: UUID, r: RecordDefectSla): DefectSla {
        gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val urgency = requireNotNull(r.urgency) { "the urgency class is required: one of ${UrgencyClass.entries} (PM-MNT-014)" }
        val from = requireNotNull(r.effectiveFrom) { "the day the setting takes effect is required (PM-MNT-014)" }
        val days = requireNotNull(r.days) { "the SLA, in calendar days from the day reported, is required (PM-MNT-014)" }
        require(days in 0..3650) { "the SLA is a whole number of calendar days, from 0 (PM-MNT-014)" }   // not-legal: 3650 bounds the date arithmetic
        return DefectSla(UUID.randomUUID(), urgency, from, days, now()).also { store.addSla(entranceId, it, by.party) }
    }

    // Rule: PM-MNT-014
    @Transactional(readOnly = true)
    fun slas(by: Asking, entranceId: UUID): List<DefectSla> {
        gate(by, Action.READ_WORK_ORDERS, entranceId)
        return store.slas(entranceId)
    }

    /** The manager's next entry on an unresolved report; refused once it is resolved. */
    private fun step(by: Asking, entranceId: UUID, reportId: UUID, entry: (Int) -> DefectEntry): DefectReport {
        val today = gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val report = store.reports(entranceId, today).singleOrNull { it.defectReportId == reportId } ?: throw NoSuchElementException("no defect report $reportId in entrance $entranceId")
        check(report.status != DefectStatus.RESOLVED) { "defect report $reportId is resolved: nothing is added after (PM-MNT-014)" }
        try {
            store.addEntry(entranceId, reportId, entry(report.history.size + 1), by.party)
        } catch (e: DuplicateKeyException) {
            throw IllegalStateException("the report changed meanwhile; read it again")
        }
        return read(entranceId, reportId, today)
    }

    private fun read(entranceId: UUID, id: UUID, today: LocalDate) = store.reports(entranceId, today).single { it.defectReportId == id }

    /** Today in Sofia when the policy allows; otherwise refused. */
    private fun gate(by: Asking, action: Action, entranceId: UUID): LocalDate {
        val today = today()
        if (by.login == null || !policy.decide(by, action, Resource.OfEntrance(entranceId), today).allowed) throw DefectForbidden(action.governedBy)
        return today
    }

    private fun today(): LocalDate = LocalDate.parse(toSofiaDate(clock.instant()))

    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}
