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
import zues.app.evidence.Documents
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.app.registry.Holdings
import zues.app.registry.TitleRole
import zues.app.registry.Units
import zues.kernel.toSofiaDate
import zues.law.ACCESS_NOTICE_PERIOD_DAYS
import zues.law.ACCESS_REFUSAL_SIGNING_OWNERS
import zues.law.MAYOR_ACCESS_ORDER_MONTHS
import zues.law.constantInForce
import zues.law.statutoryDeadline
import zues.law.statutoryMonthDeadline

/** The works on the common parts an owner must let into their unit for (PM-MNT-004, чл. 6 ал. 1 т. 12 ЗУЕС). */
enum class AccessPurpose { SURVEY, DESIGN, MEASUREMENT, CONSTRUCTION, INSTALLATION }

enum class AccessAnswer { GRANTED, REFUSED }

/**
 * Where a request stands on a day: refused, or unanswered past its due day, it is for escalation until escalated; a
 * refusal of approved works taken to the mayor awaits the order, overdue past its due day, until the order is recorded.
 */
enum class AccessStatus { AWAITING_ANSWER, GRANTED, REFUSED, UNANSWERED, ESCALATED, MAYOR_ORDER_DUE, MAYOR_ORDER_OVERDUE, MAYOR_ORDERED }

data class RequestAccess(
    val workOrderId: UUID? = null, val unitId: UUID? = null, val purpose: AccessPurpose? = null, val noticeGivenOn: LocalDate? = null,
    val noticeDocumentId: UUID? = null, val answerDueOn: LocalDate? = null, val accessOn: LocalDate? = null,
)
data class RecordAccessAnswer(val answer: AccessAnswer? = null, val refusalReason: String? = null, val answeredOn: LocalDate? = null)
data class RecordEscalation(val note: String? = null, val documentId: UUID? = null)
/** The refusal record — its document, its day, the two owners who signed it with the board — and the request to the mayor on its day. */
data class RequestMayorOrder(
    val refusalRecordDocumentId: UUID? = null, val refusalRecordedOn: LocalDate? = null, val signingOwners: List<UUID>? = null,
    val requestedOn: LocalDate? = null, val requestDocumentId: UUID? = null,
)
data class RecordMayorOrder(val orderedOn: LocalDate? = null, val documentId: UUID? = null)

data class AccessAnswered(val answer: AccessAnswer, val refusalReason: String?, val answeredOn: LocalDate, val recordedAt: Instant)
data class AccessEscalated(val escalatedOn: LocalDate, val note: String, val documentId: UUID?, val recordedAt: Instant)
/** [orderDueOn]: one month (the law's) from [requestedOn], rolled off a non-working day; none while the law holds no term then. */
data class MayorRequested(
    val refusalRecordDocumentId: UUID, val refusalRecordedOn: LocalDate, val signingOwners: List<UUID>, val requestedOn: LocalDate,
    val requestDocumentId: UUID?, val orderDueOn: LocalDate?, val recordedAt: Instant,
)
data class MayorOrdered(val orderedOn: LocalDate, val documentId: UUID, val recordedAt: Instant)

/** A request as recorded; [owners] the unit's owners' party ids in force on the day read — ids only, no name. */
data class AccessRequest(
    val requestId: UUID, val workOrderId: UUID, val unitId: UUID, val purpose: AccessPurpose, val noticeGivenOn: LocalDate, val noticeDocumentId: UUID?,
    val answerDueOn: LocalDate, val accessOn: LocalDate, val noticePeriodDays: Int?, val recordedAt: Instant,
    val answer: AccessAnswered? = null, val escalation: AccessEscalated? = null, val owners: List<UUID> = emptyList(), val status: AccessStatus? = null,
    val mayorRequest: MayorRequested? = null, val mayorOrder: MayorOrdered? = null,
)

/** A request's standing on [on] (Rule: PM-MNT-004): an answer decides; none by the due day is UNANSWERED; an escalation closes either. */
// Rule: PM-MNT-004
fun accessStatus(r: AccessRequest, on: LocalDate): AccessStatus = when {
    r.mayorOrder != null && !r.mayorOrder.orderedOn.isAfter(on) -> AccessStatus.MAYOR_ORDERED
    r.mayorRequest != null && !r.mayorRequest.requestedOn.isAfter(on) ->
        if (r.mayorRequest.orderDueOn != null && on.isAfter(r.mayorRequest.orderDueOn)) AccessStatus.MAYOR_ORDER_OVERDUE else AccessStatus.MAYOR_ORDER_DUE
    r.escalation != null && !r.escalation.escalatedOn.isAfter(on) -> AccessStatus.ESCALATED
    r.answer != null && !r.answer.answeredOn.isAfter(on) -> if (r.answer.answer == AccessAnswer.GRANTED) AccessStatus.GRANTED else AccessStatus.REFUSED
    on.isAfter(r.answerDueOn) -> AccessStatus.UNANSWERED
    else -> AccessStatus.AWAITING_ANSWER
}

/**
 * The day an owner's answer is due (Rule: PM-MNT-004): the notice period in force on the notice day, if the law module
 * holds one, counted in calendar days and rolled off a weekend or holiday — a stated day earlier than that is refused; with none held, the day the manager
 * states, never a typed default. Null when neither is there: the caller must name it.
 */
// Rule: PM-MNT-004, PM-SYS-004, PM-SYS-005
// TODO(legal): PM-MNT-004 — the rule states no notice period; none is sourced (zues.law ACCESS_NOTICE_PERIOD_DAYS).
fun answerDue(noticeGivenOn: LocalDate, stated: LocalDate?): Pair<LocalDate?, Int?> {
    val period = constantInForce(ACCESS_NOTICE_PERIOD_DAYS, noticeGivenOn.toString())?.value?.toInt()
    val earliest = period?.let { LocalDate.parse(statutoryDeadline(noticeGivenOn.toString(), it, noticeGivenOn.toString())) }
    require(stated == null || earliest == null || !stated.isBefore(earliest)) { "the owner is given the notice period of $period days: the answer is due no earlier than $earliest (PM-MNT-004)" }
    return (stated ?: earliest) to period
}

/**
 * The day the mayor's order on a refused access is due (Rule: PM-MNT-004): the months the law holds on the request's
 * day, from it, rolled off a weekend or holiday as every statutory term is; none while the law holds no such term then.
 */
// Rule: PM-MNT-004
// TODO(legal): PM-MNT-004 — the one month for the mayor's order is the recommended answer of 2026-12-24 (12.4), not confirmed by counsel.
fun mayorOrderDue(requestedOn: LocalDate): LocalDate? =
    constantInForce(MAYOR_ACCESS_ORDER_MONTHS, requestedOn.toString())?.value?.toInt()?.let { LocalDate.parse(statutoryMonthDeadline(requestedOn.toString(), it, requestedOn.toString())) }

// Rule: PM-SEC-010
internal val REFUSAL_REASON = PersonalField("maintenance.access_answer.refusal_reason")
internal val ESCALATION_NOTE = PersonalField("maintenance.access_escalation.note")

/** The module's access-request tables, added to and read; all append-only — the database sees to that. */
@Repository
class AccessRequestStore(private val jdbc: JdbcClient, private val cipher: FieldCipher) {

    fun add(entranceId: UUID, r: AccessRequest, actedBy: UUID?) {
        jdbc.sql("INSERT INTO maintenance.access_request (id, entrance_id, work_order_id, unit_id, purpose, notice_given_on, notice_document_id, answer_due_on, access_on, notice_period_days, recorded_at, acted_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
            .params(r.requestId, entranceId, r.workOrderId, r.unitId, r.purpose.name, r.noticeGivenOn, r.noticeDocumentId, r.answerDueOn, r.accessOn, r.noticePeriodDays, Timestamp.from(r.recordedAt), actedBy).update()
    }

    // Rule: PM-SEC-010
    fun answer(entranceId: UUID, requestId: UUID, a: AccessAnswered, actedBy: UUID?) {
        jdbc.sql("INSERT INTO maintenance.access_answer (request_id, entrance_id, answer, refusal_reason_sealed, answered_on, recorded_at, acted_by) VALUES (?, ?, ?, ?, ?, ?, ?)")
            .params(requestId, entranceId, a.answer.name, a.refusalReason?.let { cipher.seal(entranceId, REFUSAL_REASON, it) }, a.answeredOn, Timestamp.from(a.recordedAt), actedBy).update()
    }

    // Rule: PM-SEC-010
    fun escalate(entranceId: UUID, requestId: UUID, e: AccessEscalated, actedBy: UUID?) {
        jdbc.sql("INSERT INTO maintenance.access_escalation (request_id, entrance_id, escalated_on, note_sealed, document_id, recorded_at, acted_by) VALUES (?, ?, ?, ?, ?, ?, ?)")
            .params(requestId, entranceId, e.escalatedOn, cipher.seal(entranceId, ESCALATION_NOTE, e.note), e.documentId, Timestamp.from(e.recordedAt), actedBy).update()
    }

    fun requestMayor(entranceId: UUID, requestId: UUID, m: MayorRequested, actedBy: UUID?) {
        jdbc.sql("INSERT INTO maintenance.access_mayor_request (request_id, entrance_id, refusal_record_document_id, refusal_recorded_on, signing_owners, requested_on, request_document_id, order_due_on, recorded_at, acted_by) VALUES (?, ?, ?, ?, ?::uuid[], ?, ?, ?, ?, ?)")
            .params(requestId, entranceId, m.refusalRecordDocumentId, m.refusalRecordedOn, m.signingOwners.joinToString(",", "{", "}"), m.requestedOn, m.requestDocumentId, m.orderDueOn, Timestamp.from(m.recordedAt), actedBy).update()
    }

    fun recordMayorOrder(entranceId: UUID, requestId: UUID, o: MayorOrdered, actedBy: UUID?) {
        jdbc.sql("INSERT INTO maintenance.access_mayor_order (request_id, entrance_id, ordered_on, document_id, recorded_at, acted_by) VALUES (?, ?, ?, ?, ?, ?)")
            .params(requestId, entranceId, o.orderedOn, o.documentId, Timestamp.from(o.recordedAt), actedBy).update()
    }

    fun requests(entranceId: UUID): List<AccessRequest> {
        val mayor = jdbc.sql("SELECT request_id, refusal_record_document_id, refusal_recorded_on, signing_owners, requested_on, request_document_id, order_due_on, recorded_at FROM maintenance.access_mayor_request WHERE entrance_id = ?").param(entranceId)
            .query { rs, _ ->
                rs.getObject("request_id", UUID::class.java) to MayorRequested(
                    rs.getObject("refusal_record_document_id", UUID::class.java), rs.getObject("refusal_recorded_on", LocalDate::class.java),
                    (rs.getArray("signing_owners").array as Array<*>).map { it as UUID }, rs.getObject("requested_on", LocalDate::class.java),
                    rs.getObject("request_document_id", UUID::class.java), rs.getObject("order_due_on", LocalDate::class.java), rs.getTimestamp("recorded_at").toInstant(),
                )
            }.list().toMap()
        val ordered = jdbc.sql("SELECT request_id, ordered_on, document_id, recorded_at FROM maintenance.access_mayor_order WHERE entrance_id = ?").param(entranceId)
            .query { rs, _ -> rs.getObject("request_id", UUID::class.java) to MayorOrdered(rs.getObject("ordered_on", LocalDate::class.java), rs.getObject("document_id", UUID::class.java), rs.getTimestamp("recorded_at").toInstant()) }
            .list().toMap()
        val answers = jdbc.sql("SELECT request_id, answer, refusal_reason, refusal_reason_sealed, answered_on, recorded_at FROM maintenance.access_answer WHERE entrance_id = ?").param(entranceId)
            .query { rs, _ -> rs.getObject("request_id", UUID::class.java) to AccessAnswered(AccessAnswer.valueOf(rs.getString("answer")), rs.personal(cipher, entranceId, REFUSAL_REASON), rs.getObject("answered_on", LocalDate::class.java), rs.getTimestamp("recorded_at").toInstant()) }
            .list().toMap()
        val escalations = jdbc.sql("SELECT request_id, escalated_on, note, note_sealed, document_id, recorded_at FROM maintenance.access_escalation WHERE entrance_id = ?").param(entranceId)
            .query { rs, _ -> rs.getObject("request_id", UUID::class.java) to AccessEscalated(rs.getObject("escalated_on", LocalDate::class.java), rs.personal(cipher, entranceId, ESCALATION_NOTE)!!, rs.getObject("document_id", UUID::class.java), rs.getTimestamp("recorded_at").toInstant()) }
            .list().toMap()
        return jdbc.sql("SELECT id, work_order_id, unit_id, purpose, notice_given_on, notice_document_id, answer_due_on, access_on, notice_period_days, recorded_at FROM maintenance.access_request WHERE entrance_id = ? ORDER BY recorded_at, id")
            .param(entranceId).query { rs, _ ->
                val id = rs.getObject("id", UUID::class.java)
                AccessRequest(
                    id, rs.getObject("work_order_id", UUID::class.java), rs.getObject("unit_id", UUID::class.java), AccessPurpose.valueOf(rs.getString("purpose")),
                    rs.getObject("notice_given_on", LocalDate::class.java), rs.getObject("notice_document_id", UUID::class.java), rs.getObject("answer_due_on", LocalDate::class.java),
                    rs.getObject("access_on", LocalDate::class.java), rs.getObject("notice_period_days", Integer::class.java)?.toInt(), rs.getTimestamp("recorded_at").toInstant(),
                    answers[id], escalations[id], mayorRequest = mayor[id], mayorOrder = ordered[id],
                )
            }.list()
    }
}

/**
 * Requests to owners for access to their unit for works on the common parts (MNT-07, Rule: PM-MNT-004): each tied to a
 * work order, recorded with its notice, answered once — granted, or refused with a reason — and escalated once when
 * refused or unanswered past its due day. The unit's owners are registry's, read through its published [Holdings];
 * documents are evidence's (ADR-003). Recorded by the manager and the board, read by them and the controller — the work
 * orders' access, no line of its own. Serves BOTH modes.
 */
@Service
class AccessRequests(
    private val store: AccessRequestStore, private val orders: WorkOrderStore, private val units: Units, private val holdings: Holdings,
    private val documents: Documents, private val policy: Policy, private val clock: Clock,
) {

    // Rule: PM-MNT-004
    @Transactional
    fun request(by: Asking, entranceId: UUID, r: RequestAccess): AccessRequest {
        val today = gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val orderId = requireNotNull(r.workOrderId) { "the work order the access is for is required (PM-MNT-004)" }
        orders.orders(entranceId).firstOrNull { it.workOrderId == orderId } ?: throw NoSuchElementException("no work order $orderId in entrance $entranceId")
        val unitId = requireNotNull(r.unitId) { "the unit is required (PM-MNT-004)" }
        if (units.entranceOf(unitId) != entranceId) throw NoSuchElementException("no unit $unitId in entrance $entranceId")
        val purpose = requireNotNull(r.purpose) { "the purpose of the works is required: survey, design, measurement, construction or installation (PM-MNT-004)" }
        val noticed = requireNotNull(r.noticeGivenOn) { "the day the owner was given notice is required (PM-MNT-004)" }
        require(!noticed.isAfter(today)) { "a notice is recorded once given: not after today" }
        require(owners(entranceId, unitId, noticed).isNotEmpty()) { "the unit has no owner on record on $noticed to ask (PM-MNT-004)" }
        r.noticeDocumentId?.let { documents.find(entranceId, it) ?: throw NoSuchElementException("no document $it in entrance $entranceId") }
        val (due, period) = answerDue(noticed, r.answerDueOn)
        requireNotNull(due) { "the day the answer is due is required: no notice period is held (PM-MNT-004)" }
        require(!due.isBefore(noticed)) { "the answer is due on or after the notice" }
        val accessOn = requireNotNull(r.accessOn) { "the day access is needed is required (PM-MNT-004)" }
        require(!accessOn.isBefore(due)) { "access is needed on or after the day the answer is due, $due" }
        val id = UUID.randomUUID()
        store.add(entranceId, AccessRequest(id, orderId, unitId, purpose, noticed, r.noticeDocumentId, due, accessOn, period, now()), by.party)
        return read(entranceId, id, today)
    }

    // Rule: PM-MNT-004
    @Transactional
    fun answer(by: Asking, entranceId: UUID, requestId: UUID, a: RecordAccessAnswer): AccessRequest {
        val today = gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val request = read(entranceId, requestId, today)
        require(request.answer == null) { "the owner's answer is recorded once: ${request.answer?.answer} on ${request.answer?.answeredOn}" }
        val answer = requireNotNull(a.answer) { "the answer is required: granted or refused (PM-MNT-004)" }
        val reason = a.refusalReason?.let { clean(it, "the reason for the refusal") }
        require((answer == AccessAnswer.REFUSED) == (reason != null)) { "a refusal states its reason, and only a refusal does (PM-MNT-004)" }
        val on = requireNotNull(a.answeredOn) { "the day of the answer is required" }
        require(!on.isAfter(today) && !on.isBefore(request.noticeGivenOn)) { "an answer comes between the notice, ${request.noticeGivenOn}, and today" }
        store.answer(entranceId, requestId, AccessAnswered(answer, reason, on, now()), by.party)
        return read(entranceId, requestId, today)
    }

    // Rule: PM-MNT-004
    @Transactional
    fun escalate(by: Asking, entranceId: UUID, requestId: UUID, e: RecordEscalation): AccessRequest {
        val today = gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val request = read(entranceId, requestId, today)
        require(request.status == AccessStatus.REFUSED || request.status == AccessStatus.UNANSWERED) {
            "only a refused request, or one unanswered past its due day ${request.answerDueOn}, is escalated: this one is ${request.status} (PM-MNT-004)"
        }
        e.documentId?.let { documents.find(entranceId, it) ?: throw NoSuchElementException("no document $it in entrance $entranceId") }
        store.escalate(entranceId, requestId, AccessEscalated(today, clean(e.note, "how it is escalated"), e.documentId, now()), by.party)
        return read(entranceId, requestId, today)
    }

    /**
     * A refusal of access to works the assembly approved goes to the mayor (Rule: PM-MNT-004, чл. 54а ЗУЕС as the
     * recommended answer reads it): a refusal record, a document, signed by the board and the law's count of the entrance's
     * owners other than the unit's, then the request to the mayor on its day — once; the order is due a month on, the law's.
     */
    // Rule: PM-MNT-004
    @Transactional
    fun requestMayor(by: Asking, entranceId: UUID, requestId: UUID, m: RequestMayorOrder): AccessRequest {
        val today = gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val request = read(entranceId, requestId, today)
        require(request.answer?.answer == AccessAnswer.REFUSED) { "only a refused access goes to the mayor (PM-MNT-004)" }
        require(request.mayorRequest == null) { "the request to the mayor is recorded once: on ${request.mayorRequest?.requestedOn}" }
        val order = orders.orders(entranceId).single { it.workOrderId == request.workOrderId }
        require(order.history.any { it.status == WorkStatus.APPROVED }) { "only works the general assembly approved go to the mayor on a refusal (PM-MNT-004)" }
        val record = requireNotNull(m.refusalRecordDocumentId) { "the refusal record, signed by the board and two owners, is required as a document (PM-MNT-004)" }
        documents.find(entranceId, record) ?: throw NoSuchElementException("no document $record in entrance $entranceId")
        val recordedOn = requireNotNull(m.refusalRecordedOn) { "the day of the refusal record is required (PM-MNT-004)" }
        require(!recordedOn.isBefore(request.answer.answeredOn) && !recordedOn.isAfter(today)) { "the refusal record is drawn up between the refusal, ${request.answer.answeredOn}, and today" }
        val signers = m.signingOwners.orEmpty().distinct()
        val eligible = holdings.inForce(entranceId, recordedOn, TitleRole.OWN).holdings.filter { it.unitId != request.unitId }.map { it.partyId }.toSet()
        val needed = requireNotNull(constantInForce(ACCESS_REFUSAL_SIGNING_OWNERS, recordedOn.toString())) { "the law holds no count of owners who sign a refusal record on $recordedOn (PM-MNT-004)" }.value.toInt()
        require(signers.size == needed && eligible.containsAll(signers)) { "the refusal record is signed by $needed owners of the entrance, other than the unit's, on $recordedOn (PM-MNT-004)" }
        val requestedOn = requireNotNull(m.requestedOn) { "the day of the request to the mayor is required (PM-MNT-004)" }
        require(!requestedOn.isBefore(recordedOn) && !requestedOn.isAfter(today)) { "the mayor is asked between the refusal record, $recordedOn, and today" }
        m.requestDocumentId?.let { documents.find(entranceId, it) ?: throw NoSuchElementException("no document $it in entrance $entranceId") }
        store.requestMayor(entranceId, requestId, MayorRequested(record, recordedOn, signers, requestedOn, m.requestDocumentId, mayorOrderDue(requestedOn), now()), by.party)
        return read(entranceId, requestId, today)
    }

    /** The mayor's order on a refused access, with its document, recorded once (Rule: PM-MNT-004). */
    // Rule: PM-MNT-004
    @Transactional
    fun recordMayorOrder(by: Asking, entranceId: UUID, requestId: UUID, o: RecordMayorOrder): AccessRequest {
        val today = gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val request = read(entranceId, requestId, today)
        val asked = requireNotNull(request.mayorRequest) { "the mayor's order follows a request to the mayor: none is recorded (PM-MNT-004)" }
        require(request.mayorOrder == null) { "the mayor's order is recorded once: on ${request.mayorOrder?.orderedOn}" }
        val on = requireNotNull(o.orderedOn) { "the day of the mayor's order is required (PM-MNT-004)" }
        require(!on.isBefore(asked.requestedOn) && !on.isAfter(today)) { "the mayor's order comes between the request, ${asked.requestedOn}, and today" }
        val document = requireNotNull(o.documentId) { "the mayor's order is kept as a document (PM-MNT-004)" }
        documents.find(entranceId, document) ?: throw NoSuchElementException("no document $document in entrance $entranceId")
        store.recordMayorOrder(entranceId, requestId, MayorOrdered(on, document, now()), by.party)
        return read(entranceId, requestId, today)
    }

    // Rule: PM-MNT-004
    @Transactional(readOnly = true)
    fun requests(by: Asking, entranceId: UUID): List<AccessRequest> {
        val today = gate(by, Action.READ_WORK_ORDERS, entranceId)
        return store.requests(entranceId).map { standing(entranceId, it, today) }
    }

    private fun read(entranceId: UUID, requestId: UUID, on: LocalDate): AccessRequest =
        store.requests(entranceId).firstOrNull { it.requestId == requestId }?.let { standing(entranceId, it, on) } ?: throw NoSuchElementException("no access request $requestId in entrance $entranceId")

    private fun standing(entranceId: UUID, r: AccessRequest, on: LocalDate) = r.copy(owners = owners(entranceId, r.unitId, on), status = accessStatus(r, on))

    private fun owners(entranceId: UUID, unitId: UUID, on: LocalDate): List<UUID> =
        holdings.inForce(entranceId, on, TitleRole.OWN).holdings.filter { it.unitId == unitId }.map { it.partyId }.distinct()

    private fun clean(text: String?, what: String): String =
        text.orEmpty().filterNot { it.isISOControl() }.trim().also { require(it.isNotEmpty() && it.length <= 1000) { "$what is stated, in at most 1000 characters" } }   // not-legal: a column width

    /** Today in Sofia when the policy allows; otherwise refused. */
    private fun gate(by: Asking, action: Action, entranceId: UUID): LocalDate {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        if (by.login == null || !policy.decide(by, action, Resource.OfEntrance(entranceId), today).allowed) throw WorkOrderForbidden(action.governedBy)
        return today
    }

    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}
