package zues.app.maintenance

import java.sql.SQLException
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.assembly.GaDecisions
import zues.app.compliance.PassportOnDay
import zues.app.compliance.PassportStandingSource
import zues.app.compliance.PassportState
import zues.app.compliance.ScheduleTask
import zues.app.compliance.ScheduledTasks
import zues.app.compliance.TaskState
import zues.app.evidence.Documents
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate

/** A remedial measure as the passport prescribes it: what, by when the passport says, and its fund estimate in EUR minor units. */
data class PrescribedMeasure(val description: String? = null, val dueOn: LocalDate? = null, val fundEstimateMinor: Long? = null)

/**
 * A technical passport as issued (PM-MNT-005): the general assembly's decision that commissioned it, the day it was
 * issued, by whom, the stored document, the validity the passport itself states — none where it states none — and the
 * measures it prescribes.
 */
data class RecordPassport(
    val decisionId: String? = null, val issuedOn: LocalDate? = null, val issuer: String? = null, val documentId: UUID? = null,
    val validUntil: LocalDate? = null, val measures: List<PrescribedMeasure>? = null,
)

/** A measure as recorded, with the compliance task it became and that task's state on the day read. */
data class PassportMeasure(val seq: Int, val description: String, val dueOn: LocalDate, val fundEstimateMinor: Long, val taskId: UUID, val taskState: TaskState? = null)

data class TechnicalPassport(
    val passportId: UUID, val decisionId: String, val issuedOn: LocalDate, val issuer: String, val documentId: UUID,
    val validUntil: LocalDate?, val recordedAt: Instant, val measures: List<PassportMeasure>,
)

enum class PassportStatus { NONE, VALID, EXPIRED }

/** Whether the entrance has a passport on [on], and whether it is valid then; [current] the latest issued. */
data class PassportStanding(val entranceId: UUID, val on: LocalDate, val status: PassportStatus, val current: UUID?, val passports: List<TechnicalPassport>)

/**
 * The standing on the legal date [on] (Rule: PM-MNT-005): none without a passport; else the latest issued by then is
 * valid to the end of the validity it states — any statutory validity is the law's, and none is encoded — and expired after.
 */
// Rule: PM-MNT-005
fun passportStanding(entranceId: UUID, passports: List<TechnicalPassport>, on: LocalDate): PassportStanding {
    val current = passports.filter { !it.issuedOn.isAfter(on) }.maxWithOrNull(compareBy({ it.issuedOn }, { it.recordedAt }))
    val status = when {
        current == null -> PassportStatus.NONE
        current.validUntil != null && on.isAfter(current.validUntil) -> PassportStatus.EXPIRED
        else -> PassportStatus.VALID
    }
    return PassportStanding(entranceId, on, status, current?.passportId, passports)
}

/**
 * A measure's compliance task (Rule: PM-MNT-005): once per passport and measure, due the day the passport states, with its
 * fund estimate in its basis. Its text names no issuer: that is personal and stored only sealed, on the passport (PM-SEC-010).
 */
// Rule: PM-MNT-005
fun measureTask(passportId: UUID, decisionId: String, issuedOn: LocalDate, documentId: UUID, seq: Int, m: PassportMeasure): ScheduleTask =
    ScheduleTask(
        ScheduledTasks.MNT_PASSPORT_MEASURE, "$passportId/$seq", m.dueOn,
        "remedial measure $seq of the technical passport $passportId (issued on $issuedOn, document $documentId; " +
            "commissioned by the general assembly's decision $decisionId): ${m.description}; fund estimate ${m.fundEstimateMinor} EUR minor units; " +
            "due ${m.dueOn} as the passport states",
    )

// Rule: PM-SEC-010
internal val PASSPORT_ISSUER = PersonalField("maintenance.technical_passport.issuer")

/** The module's passport tables, added to and read; both append-only — the database sees to that. */
@Repository
class PassportStore(private val jdbc: JdbcClient, private val cipher: FieldCipher) {

    // Rule: PM-SEC-010
    fun add(entranceId: UUID, p: TechnicalPassport, actedBy: UUID?) {
        jdbc.sql("INSERT INTO maintenance.technical_passport (id, entrance_id, decision_id, issued_on, issuer_sealed, document_id, valid_until, recorded_at, acted_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
            .params(p.passportId, entranceId, p.decisionId, p.issuedOn, cipher.seal(entranceId, PASSPORT_ISSUER, p.issuer), p.documentId, p.validUntil, Timestamp.from(p.recordedAt), actedBy).update()
        for (m in p.measures) {
            jdbc.sql("INSERT INTO maintenance.passport_measure (passport_id, entrance_id, seq, description, due_on, fund_estimate_minor, task_id) VALUES (?, ?, ?, ?, ?, ?, ?)")
                .params(p.passportId, entranceId, m.seq, m.description, m.dueOn, m.fundEstimateMinor, m.taskId).update()
        }
    }

    fun passports(entranceId: UUID): List<TechnicalPassport> {
        val measures = jdbc.sql("SELECT passport_id, seq, description, due_on, fund_estimate_minor, task_id FROM maintenance.passport_measure WHERE entrance_id = ? ORDER BY seq")
            .param(entranceId).query { rs, _ ->
                rs.getObject("passport_id", UUID::class.java) to PassportMeasure(
                    rs.getInt("seq"), rs.getString("description"), rs.getObject("due_on", LocalDate::class.java), rs.getLong("fund_estimate_minor"), rs.getObject("task_id", UUID::class.java),
                )
            }.list().groupBy({ it.first }, { it.second })
        return jdbc.sql("SELECT id, decision_id, issued_on, issuer, issuer_sealed, document_id, valid_until, recorded_at FROM maintenance.technical_passport WHERE entrance_id = ? ORDER BY issued_on, recorded_at, id")
            .param(entranceId).query { rs, _ ->
                val id = rs.getObject("id", UUID::class.java)
                TechnicalPassport(
                    id, rs.getString("decision_id"), rs.getObject("issued_on", LocalDate::class.java), rs.personal(cipher, entranceId, PASSPORT_ISSUER)!!, rs.getObject("document_id", UUID::class.java),
                    rs.getObject("valid_until", LocalDate::class.java), rs.getTimestamp("recorded_at").toInstant(), measures[id].orEmpty(),
                )
            }.list()
    }
}

/**
 * An entrance's technical passports (MNT-04, Rule: PM-MNT-005). Recorded by the manager and the board, read by them and
 * the controller — the work orders' access, no line of its own. The assembly's decision is read through its published
 * port, the document through evidence's, and each measure is scheduled through compliance's (ADR-003). Serves BOTH modes.
 */
@Service
class TechnicalPassports(
    private val store: PassportStore, private val policy: Policy, private val decisions: GaDecisions, private val documents: Documents,
    private val calendar: ScheduledTasks, private val clock: Clock,
) {

    // Rule: PM-MNT-005
    @Transactional
    fun record(by: Asking, entranceId: UUID, passport: RecordPassport): TechnicalPassport {
        val today = gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val decisionId = passport.decisionId?.trim().orEmpty()
        require(decisionId.isNotEmpty() && decisionId.length <= 100) { "the general assembly's decision that commissioned the passport is named by its id (PM-MNT-005)" }   // not-legal: a column width
        val issuedOn = requireNotNull(passport.issuedOn) { "the day the passport was issued is required (PM-MNT-005)" }
        require(!issuedOn.isAfter(today)) { "a passport is recorded once issued: not after today (PM-MNT-005)" }
        val issuer = passport.issuer.orEmpty().filterNot { it.isISOControl() }.trim()
        require(issuer.isNotEmpty() && issuer.length <= 200) { "who issued the passport is named, in at most 200 characters (PM-MNT-005)" }   // not-legal: a column width
        val documentId = requireNotNull(passport.documentId) { "the passport's stored document is required (PM-MNT-005)" }
        require(passport.validUntil == null || !passport.validUntil.isBefore(issuedOn)) { "a passport is valid from its issue (PM-MNT-005)" }
        val asked = passport.measures.orEmpty()
        require(asked.size <= 500) { "at most 500 measures in one passport" }   // not-legal: a request bound
        check(decisions.passed(entranceId, decisionId)) { "the general assembly commissions the technical passport: $decisionId is no passed decision of it (PM-MNT-005)" }
        documents.find(entranceId, documentId) ?: throw NoSuchElementException("no document $documentId in entrance $entranceId")
        val id = UUID.randomUUID()
        val measures = asked.mapIndexed { i, m ->
            val description = m.description.orEmpty().filterNot { it.isISOControl() && it !in "\n\t" }.trim()
            require(description.isNotEmpty() && description.length <= 2000) { "measure ${i + 1}: what the passport prescribes is required, in at most 2000 characters (PM-MNT-005)" }
            val due = requireNotNull(m.dueOn) { "measure ${i + 1}: the deadline the passport states is required (PM-MNT-005)" }
            require(!due.isBefore(issuedOn)) { "measure ${i + 1}: due on or after the passport's issue (PM-MNT-005)" }
            val estimate = requireNotNull(m.fundEstimateMinor) { "measure ${i + 1}: its fund estimate, in EUR minor units, is required (PM-MNT-005)" }
            require(estimate > 0) { "measure ${i + 1}: a fund estimate is above zero EUR minor units (PM-MNT-005)" }
            val measure = PassportMeasure(i + 1, description, due, estimate, UUID(0, 0))
            measure.copy(taskId = calendar.schedule(entranceId, measureTask(id, decisionId, issuedOn, documentId, i + 1, measure)).id)
        }
        try {
            store.add(entranceId, TechnicalPassport(id, decisionId, issuedOn, issuer, documentId, passport.validUntil, now(), measures), by.party)
        } catch (e: DataIntegrityViolationException) {
            if ((e.rootCause as? SQLException)?.sqlState == "23503") throw NoSuchElementException("no entrance $entranceId") else throw e
        }
        return withStates(entranceId, today).passports.single { it.passportId == id }
    }

    // Rule: PM-MNT-005
    @Transactional(readOnly = true)
    fun standing(by: Asking, entranceId: UUID): PassportStanding = withStates(entranceId, gate(by, Action.READ_WORK_ORDERS, entranceId))

    /** The standing on [on], each measure with its task's state that day. */
    private fun withStates(entranceId: UUID, on: LocalDate): PassportStanding {
        val states = calendar.onDay(entranceId, ScheduledTasks.MNT_PASSPORT_MEASURE, on).associate { it.task.id to it.state }
        val passports = store.passports(entranceId).map { p -> p.copy(measures = p.measures.map { it.copy(taskState = states[it.taskId]) }) }
        return passportStanding(entranceId, passports, on)
    }

    /** Today in Sofia when the policy allows; otherwise refused. */
    private fun gate(by: Asking, action: Action, entranceId: UUID): LocalDate {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        if (by.login == null || !policy.decide(by, action, Resource.OfEntrance(entranceId), today).allowed) throw WorkOrderForbidden(action.governedBy)
        return today
    }

    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}

/**
 * The passport's standing on a given legal date, published to compliance's legal health through its port (Rule:
 * PM-MNT-005, PM-SYS-008). Ungated on purpose: legal health holds the gate (READ_DEVIATIONS) and passes its own legal
 * today, so both read the same day. Answers the standing alone — no passport, measure or document leaves the module.
 */
@Component
class PassportHealthSource(private val store: PassportStore) : PassportStandingSource {

    // Rule: PM-MNT-005, PM-SYS-008
    @Transactional(readOnly = true)
    override fun standingOn(entranceId: UUID, on: LocalDate): PassportOnDay {
        val standing = passportStanding(entranceId, store.passports(entranceId), on)
        val current = standing.passports.firstOrNull { it.passportId == standing.current }
        val state = when (standing.status) {
            PassportStatus.NONE -> PassportState.NONE
            PassportStatus.VALID -> PassportState.VALID
            PassportStatus.EXPIRED -> PassportState.EXPIRED
        }
        return PassportOnDay(on, state, current?.validUntil)
    }
}
