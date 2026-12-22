package zues.app.identity_org

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.app.policy.Role
import zues.app.policy.RoleSource
import zues.kernel.toSofiaDate
import zues.law.delegableActsOn
import java.sql.Timestamp
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/**
 * A firm's staff member put on one entrance under the firm's own mandate there (ADR-002 amendment 2026-12-22, §2.2) —
 * who the firm put on which entrance, from when, on which written assignment. It carries no role and no permission.
 * It runs from [validFrom] up to and not including [validTo] — open where none is given — and never from [endedOn].
 */
data class StaffAssignment(
    val id: UUID,
    val entranceId: UUID,
    val mandateId: UUID,
    val firmId: UUID,
    val personId: UUID,
    val validFrom: LocalDate,
    val validTo: LocalDate?,
    val assignmentRef: String,
    val endedOn: LocalDate?,
) {
    /** Whether the assignment itself runs on [date]: its own dates and its recorded end, nothing else. */
    fun runsOn(date: LocalDate): Boolean =
        !date.isBefore(validFrom) && (validTo == null || date.isBefore(validTo)) && (endedOn == null || date.isBefore(endedOn))

    /**
     * Whether the person holds PMC_STAFF in the assignment's entrance on [date] (Rule: PM-PMC-007): the assignment runs
     * that day, and the firm's own mandate it serves under — the firm's, in this entrance — is in force that day among
     * [ofTheEntrance]. End either, and the role is gone from that day, with nothing revoked by hand.
     */
    // Rule: PM-PMC-007
    // Rule: PM-SEC-001
    fun carriesStaffOn(date: LocalDate, ofTheEntrance: List<Mandate>): Boolean =
        runsOn(date) && ofTheEntrance.any { m ->
            m.id == mandateId && m.entranceId == entranceId && m.body == FIRM_BODY && m.partyId == firmId && m.inForceOn(date, ofTheEntrance)
        }

    companion object {
        /** The firm's own mandate's body. */
        const val FIRM_BODY = "PMC"
    }
}

/** This module's table of staff assignments. Added, its end recorded once; the table refuses anything else (Rule: PM-SEC-004). */
@Repository
class StaffAssignmentStore(private val jdbc: JdbcClient, private val clock: Clock) {

    fun add(a: StaffAssignment) {
        jdbc.sql(
            "INSERT INTO identity_org.staff_assignment (id, entrance_id, mandate_id, firm_party_id, person_party_id, valid_from, valid_to, assignment_ref, recorded_at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ).params(a.id, a.entranceId, a.mandateId, a.firmId, a.personId, a.validFrom, a.validTo, a.assignmentRef, Timestamp.from(clock.instant())).update()
    }

    /** Every assignment of the entrance, past ones among them, earliest first — or only one person's. */
    fun ofEntrance(entranceId: UUID, personId: UUID? = null): List<StaffAssignment> =
        jdbc.sql(
            "SELECT id, entrance_id, mandate_id, firm_party_id, person_party_id, valid_from, valid_to, assignment_ref, ended_on FROM identity_org.staff_assignment " +
                "WHERE entrance_id = :entrance AND (CAST(:person AS uuid) IS NULL OR person_party_id = :person) ORDER BY valid_from, id",
        ).param("entrance", entranceId).param("person", personId).query { rs, _ ->
            StaffAssignment(
                rs.getObject("id", UUID::class.java), rs.getObject("entrance_id", UUID::class.java), rs.getObject("mandate_id", UUID::class.java),
                rs.getObject("firm_party_id", UUID::class.java), rs.getObject("person_party_id", UUID::class.java),
                rs.getObject("valid_from", LocalDate::class.java), rs.getObject("valid_to", LocalDate::class.java),
                rs.getString("assignment_ref"), rs.getObject("ended_on", LocalDate::class.java),
            )
        }.list()

    /** Records the end, once: false when one is recorded already. */
    fun end(id: UUID, entranceId: UUID, on: LocalDate): Boolean =
        jdbc.sql("UPDATE identity_org.staff_assignment SET ended_on = ? WHERE id = ? AND entrance_id = ? AND ended_on IS NULL").params(on, id, entranceId).update() == 1
}

/** One entry of the record of who put which person on which entrance (Rule: PM-SEC-004). */
data class StaffAssignmentAct(
    val act: String,
    val entranceId: UUID,
    val by: Login,
    val assignmentId: UUID? = null,
    val mandateId: UUID? = null,
    val personId: UUID? = null,
    val validFrom: LocalDate? = null,
    val validTo: LocalDate? = null,
    val onDay: LocalDate? = null,
    val reference: String? = null,
)

@Repository
class StaffAssignmentActLog(private val jdbc: JdbcClient, private val clock: Clock) {

    // Rule: PM-SEC-004
    fun record(e: StaffAssignmentAct) {
        jdbc.sql(
            "INSERT INTO identity_org.staff_assignment_act (id, act, entrance_id, assignment_id, mandate_id, person_party_id, valid_from, valid_to, on_day, reference, " +
                "by_issuer, by_subject, rule_id, at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ).params(
            UUID.randomUUID(), e.act, e.entranceId, e.assignmentId, e.mandateId, e.personId, e.validFrom, e.validTo, e.onDay, e.reference,
            e.by.issuer, e.by.subject, Action.RECORD_STAFF_ASSIGNMENT.governedBy, Timestamp.from(clock.instant()),
        ).update()
    }
}

/**
 * PMC_STAFF, derived (ADR-002 amendment 2026-12-22, §2.1): the asker's party holds it in an entrance on a day exactly
 * when an assignment of theirs there runs and the firm's mandate it serves under is in force. Never stored; read in the
 * scope of the entrance asked about ([AskedEntrance]); an assignment in another entrance answers nothing here. It carries
 * the powers that mandate's checklist in force that day delegates and the law marks delegable that day (§2.3–§2.4) —
 * the policy allows a staff line only for one of them.
 */
@Service
class StaffRoles(
    private val assignments: StaffAssignmentStore,
    private val mandates: MandateStore,
    private val asked: AskedEntrance,
    private val checklists: DelegatedPowersStore,
    /** The acts the law marks delegable on a day (Rule: PM-PMC-017): the law module's own, save where a test names some. */
    private val delegable: (LocalDate) -> Set<String>,
) : RoleSource {

    @Autowired
    constructor(assignments: StaffAssignmentStore, mandates: MandateStore, asked: AskedEntrance, checklists: DelegatedPowersStore) :
        this(assignments, mandates, asked, checklists, { day -> delegableActsOn(day.toString()) })

    // Rule: PM-PMC-007
    // Rule: PM-PMC-005
    // Rule: PM-PMC-017
    // Rule: PM-SEC-011
    override fun held(who: Asking, entranceId: UUID, asAt: LocalDate): Set<Held> {
        val party = who.party ?: return emptySet()
        return asked.read(entranceId) {
            val mine = assignments.ofEntrance(entranceId, party).filter { it.runsOn(asAt) }
            if (mine.isEmpty()) emptySet()
            else setOfNotNull(staffHeld(entranceId, asAt, mine, mandates.ofEntrance(entranceId), checklists.ofEntrance(entranceId), delegable(asAt)))
        }
    }

    companion object {
        /**
         * PMC_STAFF in [entranceId] on [asAt], from the person's assignments [mine] there, or none: an assignment carries
         * it under a firm's mandate in force ([StaffAssignment.carriesStaffOn]), with the powers on that mandate's
         * checklist in force that day that are also [delegable] that day — never more.
         */
        // Rule: PM-PMC-005
        // Rule: PM-PMC-007
        // Rule: PM-PMC-017
        fun staffHeld(entranceId: UUID, asAt: LocalDate, mine: List<StaffAssignment>, mandates: List<Mandate>, lists: List<DelegatedPowers>, delegable: Set<String>): Held? {
            val serving = mine.filter { it.entranceId == entranceId && it.carriesStaffOn(asAt, mandates) }
            if (serving.isEmpty()) return null
            val delegated = serving.map { it.mandateId }.toSet().flatMapTo(mutableSetOf()) { DelegatedPowers.inForceOn(lists, it, asAt)?.powers.orEmpty() }
            return Held(Role.PMC_STAFF, entranceId, powers = delegated intersect delegable)
        }
    }
}

/** An assignment to record, as the firm's written assignment gives it. Each field may be missing: what is missing is said only to whoever may record. */
data class RecordStaffAssignment(
    val mandateId: UUID? = null,
    val personId: UUID? = null,
    val validFrom: LocalDate? = null,
    val validTo: LocalDate? = null,
    val assignmentRef: String? = null,
)

/** The day an assignment ended, and the firm's written act that ended it. */
data class EndStaffAssignment(val on: LocalDate? = null, val reference: String? = null)

data class StaffAssignmentRecorded(val assignmentId: UUID)
data class StaffAssignmentEnded(val assignmentId: UUID, val on: LocalDate)

/** The assignment has an end already: the day is recorded once. */
class StaffAssignmentAlreadyEnded(message: String) : RuntimeException(message)

/**
 * Who the firm put on an entrance (ADR-002 amendment 2026-12-22): recorded, and ended, by the deployment's administrator
 * from the firm's written assignment, as a mandate is from its protocol — a default pending the owner; read by the
 * entrance's manager, board and controller. The policy decides first, as at today in Sofia; a refused caller learns
 * nothing else, and a signed-in refusal is an entry that stays. A professional deployment only (PM-PMC-014).
 */
@Service
class StaffAssignmentAdministration(
    private val store: StaffAssignmentStore,
    private val mandates: MandateStore,
    private val acts: StaffAssignmentActLog,
    private val policy: Policy,
    private val clock: Clock,
    private val deployment: Deployment,
) {

    // Rule: PM-PMC-007
    // Rule: PM-SEC-004
    // Rule: PM-PMC-014
    @Transactional
    fun record(by: Asking, entranceId: UUID, request: RecordStaffAssignment): MandateAnswer<StaffAssignmentRecorded> {
        val login = allowed(by, Action.RECORD_STAFF_ASSIGNMENT, entranceId)
            ?: return refused(by, StaffAssignmentAct("RECORD_REFUSED", entranceId, LOGINLESS, mandateId = request.mandateId, personId = request.personId))
        deployment.require(DeploymentFeature.PROFESSIONAL_MANAGER, "a firm's staff assignment")
        val mandateId = requireNotNull(request.mandateId) { "the firm's mandate the assignment serves under is required" }
        val person = requireNotNull(request.personId) { "the person assigned is required" }
        val from = requireNotNull(request.validFrom) { "the assignment's first day is required" }
        require(request.validTo == null || request.validTo.isAfter(from)) { "an assignment runs up to a day after its first" }
        val ref = referenceOf(request.assignmentRef) { "the firm's written assignment is required, in at most $REF_MAX characters" }
        val firm = mandates.ofEntrance(entranceId).firstOrNull { it.id == mandateId && it.body == StaffAssignment.FIRM_BODY }
            ?: throw NoSuchElementException("the entrance has no firm's mandate $mandateId")
        val firmId = requireNotNull(firm.partyId) { "the firm's mandate names no firm" }
        require(person != firmId) { "a person is assigned, never the firm itself (PM-PMC-013)" }
        require(!from.isBefore(firm.validFrom)) { "an assignment begins no earlier than the firm's mandate it serves under" }
        val assignment = StaffAssignment(UUID.randomUUID(), entranceId, mandateId, firmId, person, from, request.validTo, ref, null)
        try {
            store.add(assignment)
        } catch (e: DataIntegrityViolationException) {
            throw IllegalArgumentException("no party $person is registered")
        }
        acts.record(StaffAssignmentAct("RECORDED", entranceId, login, assignment.id, mandateId, person, from, request.validTo, reference = ref))
        return MandateAnswer.Done(StaffAssignmentRecorded(assignment.id))
    }

    // Rule: PM-PMC-007
    // Rule: PM-SEC-004
    @Transactional
    fun end(by: Asking, entranceId: UUID, assignmentId: UUID, request: EndStaffAssignment): MandateAnswer<StaffAssignmentEnded> {
        val login = allowed(by, Action.RECORD_STAFF_ASSIGNMENT, entranceId)
            ?: return refused(by, StaffAssignmentAct("END_REFUSED", entranceId, LOGINLESS, assignmentId, onDay = request.on))
        val day = requireNotNull(request.on) { "the day the assignment ended is required" }
        require(!day.isAfter(today())) { "the day an assignment ended is not in the future" }
        val ref = referenceOf(request.reference) { "the firm's written act that ended the assignment is required, in at most $REF_MAX characters" }
        val assignment = store.ofEntrance(entranceId).firstOrNull { it.id == assignmentId } ?: throw NoSuchElementException("the entrance has no staff assignment $assignmentId")
        assignment.endedOn?.let { throw StaffAssignmentAlreadyEnded("the assignment ended on $it: the day is recorded once") }
        require(!day.isBefore(assignment.validFrom)) { "an assignment does not end before its first day" }
        if (!store.end(assignmentId, entranceId, day)) throw StaffAssignmentAlreadyEnded("the assignment has an end recorded already")
        acts.record(StaffAssignmentAct("ENDED", entranceId, login, assignmentId, onDay = day, reference = ref))
        return MandateAnswer.Done(StaffAssignmentEnded(assignmentId, day))
    }

    /** Every assignment of the entrance, past ones among them — for its manager, board and controller. */
    // Rule: PM-PMC-007
    @Transactional(readOnly = true)
    fun read(by: Asking, entranceId: UUID): MandateAnswer<List<StaffAssignment>> {
        val decision = policy.decide(by, Action.READ_STAFF_ASSIGNMENTS, Resource.OfEntrance(entranceId), today())
        return if (decision.allowed) MandateAnswer.Done(store.ofEntrance(entranceId)) else MandateAnswer.Refused(decision.ruleId)
    }

    private fun today() = LocalDate.parse(toSofiaDate(clock.instant()))

    /** The administrator's login when the policy allows them, or null: only a login can be put on the record. */
    private fun allowed(by: Asking, action: Action, entranceId: UUID): Login? =
        by.login?.takeIf { policy.decide(by, action, Resource.OfEntrance(entranceId), today()).allowed }

    private fun <T> refused(by: Asking, attempt: StaffAssignmentAct): MandateAnswer<T> {
        by.login?.let { acts.record(attempt.copy(by = it)) }
        return MandateAnswer.Refused(Action.RECORD_STAFF_ASSIGNMENT.governedBy)
    }

    private fun referenceOf(given: String?, lacking: () -> String): String =
        given.orEmpty().filterNot { it.isISOControl() }.trim().also { require(it.isNotEmpty() && it.length <= REF_MAX, lacking) }

    private companion object {
        const val REF_MAX = 500
        /** A placeholder replaced by the refused login before anything is written; never stored. */
        val LOGINLESS = Login("", "")
    }
}
