package zues.app.policy

import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.kernel.toSofiaDate
import zues.law.SUBJECT_REQUEST_ANSWER_DAYS
import zues.law.constantOn
import zues.law.statutoryDeadline
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Clock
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

/**
 * The day a request received on [receivedOn] is due: the period in force that day, in Sofia calendar days through the one
 * deadline utility, rolled off a non-working day (PM-SYS-005).
 */
// Rule: PM-SEC-007
fun subjectRequestDueOn(receivedOn: LocalDate): LocalDate {
    val on = receivedOn.toString()
    return LocalDate.parse(statutoryDeadline(on, constantOn(SUBJECT_REQUEST_ANSWER_DAYS, on).value.toInt(), on))
}

sealed interface PrivacyAnswer<out T> {
    data class Done<T>(val value: T) : PrivacyAnswer<T>
    data class Refused(val ruleId: String) : PrivacyAnswer<Nothing>
}

/** The module's own tables, added to and read; every one append-only — the database sees to that. */
@Repository
class PersonalDataStore(private val jdbc: JdbcClient) {

    fun addRequest(entranceId: UUID, id: UUID, kind: SubjectRight, receivedOn: LocalDate, reference: String, at: Instant) {
        jdbc.sql("INSERT INTO policy.subject_request (id, entrance_id, kind, received_on, reference, recorded_at) VALUES (?, ?, ?, ?, ?, ?)")
            .params(id, entranceId, kind.name, receivedOn, reference, Timestamp.from(at)).update()
    }

    fun addAnswer(entranceId: UUID, requestId: UUID, answeredOn: LocalDate, at: Instant) {
        jdbc.sql("INSERT INTO policy.subject_request_answer (request_id, entrance_id, answered_on, recorded_at) VALUES (?, ?, ?, ?)")
            .params(requestId, entranceId, answeredOn, Timestamp.from(at)).update()
    }

    fun requests(entranceId: UUID, today: LocalDate): List<SubjectRequest> =
        jdbc.sql(
            "SELECT r.id, r.kind, r.received_on, r.reference, a.answered_on FROM policy.subject_request r " +
                "LEFT JOIN policy.subject_request_answer a ON a.request_id = r.id WHERE r.entrance_id = ? ORDER BY r.received_on, r.recorded_at",
        ).param(entranceId).query { rs, _ ->
            val received = rs.getObject("received_on", LocalDate::class.java)
            val answered = rs.getObject("answered_on", LocalDate::class.java)
            val due = subjectRequestDueOn(received)
            SubjectRequest(rs.getObject("id", UUID::class.java), SubjectRight.valueOf(rs.getString("kind")), received, rs.getString("reference"),
                due, answered, (answered ?: today).isAfter(due))
        }.list()

    /** Who did what, or was refused it, and when (PM-SEC-004): a read of these records is an access to personal data, and is kept too. */
    // Rule: PM-SEC-004
    fun act(act: String, entranceId: UUID, recordId: UUID?, by: Login, ruleId: String, at: Instant) {
        jdbc.sql("INSERT INTO policy.personal_data_act (id, act, entrance_id, record_id, by_issuer, by_subject, rule_id, at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
            .params(UUID.randomUUID(), act, entranceId, recordId, by.issuer, by.subject, ruleId, Timestamp.from(at)).update()
    }
}

/**
 * Data subjects' requests, each on its clock. The policy decides first, as at today in Sofia, and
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
