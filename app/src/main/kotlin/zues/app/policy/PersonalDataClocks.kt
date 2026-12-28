package zues.app.policy

import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Component
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.PlaintextToSeal
import zues.kernel.toSofiaDate
import zues.law.BREACH_REPORT_HOURS
import zues.law.SUBJECT_REQUEST_ANSWER_DAYS
import zues.law.constantOn
import zues.law.statutoryDeadline
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Who is asking, from the request's token: answered by the module that keeps the logins (ADR-011) — the policy reads no table. */
fun interface WhoIsAsking {
    fun of(signedIn: JwtAuthenticationToken?): Asking
}

/** The rights a data subject's request may invoke (PM-SEC-007) — these and no others. */
enum class SubjectRight { ACCESS, RECTIFICATION, ERASURE, OBJECTION }

/** A request as received. Each field may be missing: what is missing is said only to whoever may record. */
data class RecordSubjectRequest(val kind: SubjectRight? = null, val receivedOn: LocalDate? = null, val reference: String? = null)

data class AnswerSubjectRequest(val answeredOn: LocalDate? = null)

/** A request, with the day it is due by and whether it was — or, still open, is — answered late. */
data class SubjectRequest(
    val requestId: UUID, val kind: SubjectRight, val receivedOn: LocalDate, val reference: String,
    val dueOn: LocalDate, val answeredOn: LocalDate?, val late: Boolean, val rule: String = "PM-SEC-007",
)

/** A breach as detected: the clock starts at [detectedAt], not when it is recorded. */
data class RecordBreach(val detectedAt: Instant? = null, val description: String? = null)

data class ReportBreach(val reportedAt: Instant? = null)

/** A breach, with the moment it is reportable by and whether it was — or, still unreported, is — reported late. */
data class BreachIncident(
    val incidentId: UUID, val detectedAt: Instant, val description: String,
    val reportableBy: Instant, val reportedAt: Instant?, val late: Boolean, val rule: String = "PM-SEC-008",
)

/**
 * The day a request received on [receivedOn] is due: the period in force that day, in Sofia calendar days through the one
 * deadline utility, rolled off a non-working day (PM-SYS-005).
 */
// Rule: PM-SEC-007
fun subjectRequestDueOn(receivedOn: LocalDate): LocalDate {
    val on = receivedOn.toString()
    return LocalDate.parse(statutoryDeadline(on, constantOn(SUBJECT_REQUEST_ANSWER_DAYS, on).value.toInt(), on))
}

/** The moment a breach detected at [detectedAt] is reportable by: elapsed hours, the number in force on the Sofia day of detection. */
// Rule: PM-SEC-008
fun breachReportableBy(detectedAt: Instant): Instant =
    detectedAt.plus(Duration.ofHours(constantOn(BREACH_REPORT_HOURS, toSofiaDate(detectedAt)).value.toLong()))

sealed interface PrivacyAnswer<out T> {
    data class Done<T>(val value: T) : PrivacyAnswer<T>
    data class Refused(val ruleId: String) : PrivacyAnswer<Nothing>
}

// This module's personal fields (PM-SEC-005, PM-SEC-010; ADR-017 §2.3): free text that may name or describe a person.
internal val REQUEST_REFERENCE = PersonalField("policy.subject_request.reference")
internal val INCIDENT_DESCRIPTION = PersonalField("policy.breach_incident.description")

/** The module's own tables, added to and read; every one append-only — the database sees to that. */
@Repository
class PersonalDataStore(private val jdbc: JdbcClient, private val cipher: FieldCipher) {

    // Rule: PM-SEC-010 — the reference is stored only sealed
    fun addRequest(entranceId: UUID, id: UUID, kind: SubjectRight, receivedOn: LocalDate, reference: String, at: Instant) {
        jdbc.sql("INSERT INTO policy.subject_request (id, entrance_id, kind, received_on, reference_sealed, recorded_at) VALUES (?, ?, ?, ?, ?, ?)")
            .params(id, entranceId, kind.name, receivedOn, cipher.seal(entranceId, REQUEST_REFERENCE, reference), Timestamp.from(at)).update()
    }

    fun addAnswer(entranceId: UUID, requestId: UUID, answeredOn: LocalDate, at: Instant) {
        jdbc.sql("INSERT INTO policy.subject_request_answer (request_id, entrance_id, answered_on, recorded_at) VALUES (?, ?, ?, ?)")
            .params(requestId, entranceId, answeredOn, Timestamp.from(at)).update()
    }

    fun requests(entranceId: UUID, today: LocalDate): List<SubjectRequest> =
        jdbc.sql(
            "SELECT r.id, r.kind, r.received_on, r.reference, r.reference_sealed, a.answered_on FROM policy.subject_request r " +
                "LEFT JOIN policy.subject_request_answer a ON a.request_id = r.id WHERE r.entrance_id = ? ORDER BY r.received_on, r.recorded_at",
        ).param(entranceId).query { rs, _ ->
            val received = rs.getObject("received_on", LocalDate::class.java)
            val answered = rs.getObject("answered_on", LocalDate::class.java)
            val due = subjectRequestDueOn(received)
            SubjectRequest(rs.getObject("id", UUID::class.java), SubjectRight.valueOf(rs.getString("kind")), received,
                open(entranceId, REQUEST_REFERENCE, rs.getBytes("reference_sealed"), rs.getString("reference")),
                due, answered, (answered ?: today).isAfter(due))
        }.list()

    // Rule: PM-SEC-010 — what the breach was is stored only sealed
    fun addIncident(entranceId: UUID, id: UUID, detectedAt: Instant, description: String, at: Instant) {
        jdbc.sql("INSERT INTO policy.breach_incident (id, entrance_id, detected_at, description_sealed, recorded_at) VALUES (?, ?, ?, ?, ?)")
            .params(id, entranceId, Timestamp.from(detectedAt), cipher.seal(entranceId, INCIDENT_DESCRIPTION, description), Timestamp.from(at)).update()
    }

    fun addReport(entranceId: UUID, incidentId: UUID, reportedAt: Instant, at: Instant) {
        jdbc.sql("INSERT INTO policy.breach_report (incident_id, entrance_id, reported_at, recorded_at) VALUES (?, ?, ?, ?)")
            .params(incidentId, entranceId, Timestamp.from(reportedAt), Timestamp.from(at)).update()
    }

    fun incidents(entranceId: UUID, now: Instant): List<BreachIncident> =
        jdbc.sql(
            "SELECT i.id, i.detected_at, i.description, i.description_sealed, r.reported_at FROM policy.breach_incident i " +
                "LEFT JOIN policy.breach_report r ON r.incident_id = i.id WHERE i.entrance_id = ? ORDER BY i.detected_at, i.recorded_at",
        ).param(entranceId).query { rs, _ ->
            val detected = rs.getTimestamp("detected_at").toInstant()
            val reported = rs.getTimestamp("reported_at")?.toInstant()
            val by = breachReportableBy(detected)
            BreachIncident(rs.getObject("id", UUID::class.java), detected,
                open(entranceId, INCIDENT_DESCRIPTION, rs.getBytes("description_sealed"), rs.getString("description")), by, reported, (reported ?: now).isAfter(by))
        }.list()

    // Rule: PM-SEC-010 — opened under the row's own entrance; a row not yet sealed is read as it stands
    private fun open(entranceId: UUID, field: PersonalField, sealed: ByteArray?, plaintext: String?): String =
        checkNotNull(sealed?.let { cipher.open(entranceId, field, it) } ?: plaintext)

    /** Who did what, or was refused it, and when (PM-SEC-004): a read of these records is an access to personal data, and is kept too. */
    // Rule: PM-SEC-004
    fun act(act: String, entranceId: UUID, recordId: UUID?, by: Login, ruleId: String, at: Instant) {
        jdbc.sql("INSERT INTO policy.personal_data_act (id, act, entrance_id, record_id, by_issuer, by_subject, rule_id, at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
            .params(UUID.randomUUID(), act, entranceId, recordId, by.issuer, by.subject, ruleId, Timestamp.from(at)).update()
    }
}

/**
 * The references and breach descriptions written in plaintext before the field cipher (PM-SEC-010, ADR-017 §2.3), sealed
 * in place by the one-off `DOMUVAI_SEAL_EXISTING=1` command — the one change each table lets through, once. A second run
 * finds none.
 */
@Component
class PersonalDataToSeal(private val jdbc: JdbcClient, private val cipher: FieldCipher) : PlaintextToSeal {
    override val what = "policy (subject_request.reference, breach_incident.description)"

    private class Plain(val id: UUID, val entranceId: UUID, val value: String)

    // Rule: PM-SEC-010
    @Transactional
    override fun sealExisting(): Int =
        each("policy.subject_request", "reference") {
            jdbc.sql("UPDATE policy.subject_request SET reference = NULL, reference_sealed = ? WHERE id = ? AND reference_sealed IS NULL")
                .params(sealedAndOpened(it, REQUEST_REFERENCE), it.id).update()
        } + each("policy.breach_incident", "description") {
            jdbc.sql("UPDATE policy.breach_incident SET description = NULL, description_sealed = ? WHERE id = ? AND description_sealed IS NULL")
                .params(sealedAndOpened(it, INCIDENT_DESCRIPTION), it.id).update()
        }

    private fun each(table: String, column: String, seal: (Plain) -> Int): Int {
        val plain = jdbc.sql("SELECT id, entrance_id, $column FROM $table WHERE $column IS NOT NULL ORDER BY id FOR UPDATE")
            .query { rs, _ -> Plain(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getString(3)) }.list()
        // a row nothing was changed for stops the command, and the transaction rolls every row back
        plain.forEach { check(seal(it) == 1) { "$table ${it.id} was not sealed: the table let no change through; nothing is sealed" } }
        return plain.size
    }

    /** Sealed, and opened again before the plaintext is let go: a value that does not round-trip stops the command. */
    private fun sealedAndOpened(row: Plain, field: PersonalField): ByteArray = cipher.seal(row.entranceId, field, row.value).also {
        check(cipher.open(row.entranceId, field, it) == row.value) { "a sealed ${field.qualified} of entrance ${row.entranceId} does not open to what was sealed; nothing is emptied" }
    }
}

/**
 * Data subjects' requests and personal-data breaches, each on its clock. The policy decides first, as at today in Sofia, and
 * a refused caller learns nothing else; nobody signed in is refused. Every act, read and refusal of a login is kept.
 */
@Service
class PersonalDataClocks(private val store: PersonalDataStore, private val policy: Policy, private val clock: Clock) {

    // Rule: PM-SEC-007
    // Rule: PM-SEC-004
    @Transactional
    fun recordRequest(by: Asking, entranceId: UUID, request: RecordSubjectRequest): PrivacyAnswer<SubjectRequest> {
        val (login, today) = gate(by, Action.RECORD_SUBJECT_REQUEST, entranceId) ?: return refused(Action.RECORD_SUBJECT_REQUEST)
        val kind = requireNotNull(request.kind) { "the right invoked is required: one of ${SubjectRight.entries}" }
        val received = aDay(request.receivedOn, "the day the request was received")
        require(!received.isAfter(today)) { "the day the request was received is not in the future" }
        val id = UUID.randomUUID()
        written(entranceId) { store.addRequest(entranceId, id, kind, received, text(request.reference, "the request's reference", 500), now()) }
        store.act("REQUEST_RECORDED", entranceId, id, login, "PM-SEC-007", now())
        return PrivacyAnswer.Done(store.requests(entranceId, today).single { it.requestId == id })
    }

    // Rule: PM-SEC-007
    // Rule: PM-SEC-004
    @Transactional
    fun answerRequest(by: Asking, entranceId: UUID, requestId: UUID, answer: AnswerSubjectRequest): PrivacyAnswer<SubjectRequest> {
        val (login, today) = gate(by, Action.RECORD_SUBJECT_REQUEST, entranceId) ?: return refused(Action.RECORD_SUBJECT_REQUEST)
        val request = store.requests(entranceId, today).singleOrNull { it.requestId == requestId } ?: throw NoSuchElementException("no request $requestId")
        val answered = aDay(answer.answeredOn, "the day the request was answered")
        require(!answered.isBefore(request.receivedOn) && !answered.isAfter(today)) { "the day the request was answered is between its receipt (${request.receivedOn}) and today" }
        once("the request was already answered") { store.addAnswer(entranceId, requestId, answered, now()) }
        store.act("REQUEST_ANSWERED", entranceId, requestId, login, "PM-SEC-007", now())
        return PrivacyAnswer.Done(store.requests(entranceId, today).single { it.requestId == requestId })
    }

    // Rule: PM-SEC-007
    // Rule: PM-SEC-004
    @Transactional
    fun requests(by: Asking, entranceId: UUID): PrivacyAnswer<List<SubjectRequest>> {
        val (login, today) = gate(by, Action.READ_SUBJECT_REQUESTS, entranceId) ?: return refused(Action.READ_SUBJECT_REQUESTS)
        store.act("REQUESTS_READ", entranceId, null, login, "PM-SEC-007", now())
        return PrivacyAnswer.Done(store.requests(entranceId, today))
    }

    // Rule: PM-SEC-008
    // Rule: PM-SEC-004
    @Transactional
    fun recordBreach(by: Asking, entranceId: UUID, breach: RecordBreach): PrivacyAnswer<BreachIncident> {
        val (login, _) = gate(by, Action.RECORD_BREACH, entranceId) ?: return refused(Action.RECORD_BREACH)
        val detected = requireNotNull(breach.detectedAt) { "the moment the breach was detected is required" }.truncatedTo(ChronoUnit.MICROS)
        require(!detected.isAfter(now()) && detected.isAfter(Instant.parse("1900-01-01T00:00:00Z"))) { "the moment the breach was detected is not in the future" }
        val id = UUID.randomUUID()
        written(entranceId) { store.addIncident(entranceId, id, detected, text(breach.description, "the breach's description", 4000), now()) }
        store.act("BREACH_RECORDED", entranceId, id, login, "PM-SEC-008", now())
        return PrivacyAnswer.Done(store.incidents(entranceId, now()).single { it.incidentId == id })
    }

    // Rule: PM-SEC-008
    // Rule: PM-SEC-004
    @Transactional
    fun reportBreach(by: Asking, entranceId: UUID, incidentId: UUID, report: ReportBreach): PrivacyAnswer<BreachIncident> {
        val (login, _) = gate(by, Action.RECORD_BREACH, entranceId) ?: return refused(Action.RECORD_BREACH)
        val incident = store.incidents(entranceId, now()).singleOrNull { it.incidentId == incidentId } ?: throw NoSuchElementException("no breach $incidentId")
        val reported = requireNotNull(report.reportedAt) { "the moment the breach was reported is required" }.truncatedTo(ChronoUnit.MICROS)
        require(!reported.isBefore(incident.detectedAt) && !reported.isAfter(now())) { "the breach was reported between its detection (${incident.detectedAt}) and now" }
        once("the breach was already reported") { store.addReport(entranceId, incidentId, reported, now()) }
        store.act("BREACH_REPORTED", entranceId, incidentId, login, "PM-SEC-008", now())
        return PrivacyAnswer.Done(store.incidents(entranceId, now()).single { it.incidentId == incidentId })
    }

    // Rule: PM-SEC-008
    // Rule: PM-SEC-004
    @Transactional
    fun breaches(by: Asking, entranceId: UUID): PrivacyAnswer<List<BreachIncident>> {
        val (login, _) = gate(by, Action.READ_BREACHES, entranceId) ?: return refused(Action.READ_BREACHES)
        store.act("BREACHES_READ", entranceId, null, login, "PM-SEC-008", now())
        return PrivacyAnswer.Done(store.incidents(entranceId, now()))
    }

    /** The login and today in Sofia when the policy allows; otherwise none, the refusal of a login kept. */
    private fun gate(by: Asking, action: Action, entranceId: UUID): Pair<Login, LocalDate>? {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        val login = by.login
        if (login != null && policy.decide(by, action, Resource.OfEntrance(entranceId), today).allowed) return login to today
        login?.let { store.act("REFUSED", entranceId, null, it, action.governedBy, now()) }
        return null
    }

    private fun refused(action: Action) = PrivacyAnswer.Refused(action.governedBy)
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)

    private fun aDay(given: LocalDate?, what: String): LocalDate = requireNotNull(given?.takeIf { it.year in 1900..2999 }) { "$what is required" }

    private fun text(given: String?, what: String, max: Int): String =
        given.orEmpty().filterNot { it.isISOControl() && it !in "\n\t" }.trim().also { require(it.isNotEmpty() && it.length <= max) { "$what is required, in at most $max characters" } }

    private fun written(entranceId: UUID, insert: () -> Unit) =
        try { insert() } catch (e: DataIntegrityViolationException) {
            if ((e.rootCause as? SQLException)?.sqlState == "23503") throw NoSuchElementException("no entrance $entranceId") else throw e   // a foreign key
        }

    private fun once(already: String, insert: () -> Unit) = try { insert() } catch (e: DuplicateKeyException) { throw IllegalStateException(already) }
}
