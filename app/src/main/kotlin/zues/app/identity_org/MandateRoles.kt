package zues.app.identity_org

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Role
import zues.app.policy.RoleSource
import zues.law.constantOn
import zues.law.numberOn
import java.time.LocalDate
import java.util.UUID

/** How often a remuneration is due: the GA decision says per month or per year (Rule: PM-GOV-015). */
enum class RemunerationPeriod { MONTH, YEAR }

/**
 * The remuneration a GA decision set for a mandate's office (Rule: PM-GOV-015): [amountMinor] EUR minor units per
 * [period], set by the decision [decisionRef]. 0 is the GA's resolution to pay nothing — a value set, not a missing one;
 * a mandate with no remuneration at all (null) is "not set".
 */
// Rule: PM-GOV-015
data class Remuneration(val amountMinor: Long, val period: RemunerationPeriod, val decisionRef: String) {
    val currency: String get() = "EUR"
}

/**
 * A mandate as the table holds it: a body's office in an entrance, a party's unless it is the firm's, with its dates.
 * [chair] marks the board member who chairs the management board (Rule: PM-FUND-004), from the mandate's own protocol;
 * [remuneration] what the GA set for it (Rule: PM-GOV-015), null where none is recorded; [protocolRef] the protocol
 * that gave the mandate, as it was recorded (Rule: PM-REG-003) — null on a row that carries none.
 */
data class Mandate(
    val id: UUID,
    val entranceId: UUID,
    val body: String,
    val partyId: UUID?,
    val validFrom: LocalDate,
    val validTo: LocalDate,
    val succeededAt: LocalDate?,
    val chair: Boolean = false,
    val remuneration: Remuneration? = null,
    val protocolRef: String? = null,
) {
    /** The role this office is — none for the firm's own mandate (`PMC`): its staff hold PMC_STAFF through their assignments ([StaffAssignment]), the firm itself nothing. */
    val role: Role? get() = OFFICES[body]

    /** The executive offices — the manager, the board, and a firm the powers were delegated to: a later one of these is a successor. */
    val executive: Boolean get() = body in EXECUTIVE

    /**
     * Whether this mandate takes [earlier]'s place — the one reading of "a successor is elected" (Rule: PM-GOV-004),
     * asked by the side that records a mandate and by the side that reads who holds an office. A later manager succeeds
     * every earlier executive mandate of the entrance. A later board member succeeds an earlier manager, and an earlier
     * board member only when it begins on or after the day that member's term ends — `validTo`, the first day outside
     * it: a board is several seats, and a member elected while another's term runs succeeds nobody (the owner's
     * decision, 2026-10-11). A firm's mandate counts as a board member's does. A successor that has itself ended, or
     * names no party, is a successor still: the office passed on the day it began.
     *
     * A controller succeeds an earlier controller as a board member does a fellow member — on or after the day that
     * one's term ends — since a control board is several seats too (PM-GOV-007; the owner's decision of 2026-10-21 that
     * a later controller succeeds the earlier, read by the board's seat rule). No office crosses between the executive
     * and the controller, and the cashier succeeds nobody. This names who took a controller's place, and changes nothing
     * about continuing: a controller does not continue past their dates ([inForceOn]).
     */
    // Rule: PM-GOV-004
    // Rule: PM-GOV-007
    fun succeeds(earlier: Mandate): Boolean =
        entranceId == earlier.entranceId && validFrom.isAfter(earlier.validFrom) && when {
            executive && earlier.executive -> body == MANAGER || earlier.body == MANAGER || !validFrom.isBefore(earlier.validTo)
            body == CONTROLLER && earlier.body == CONTROLLER -> !validFrom.isBefore(earlier.validTo)
            else -> false
        }

    /**
     * Whether the mandate counts on [date], given every mandate of its entrance. It runs from `validFrom` up to and not
     * including `validTo`, and never from the day `succeededAt` records, nor from the first day of a mandate that
     * [succeeds] this one (Rule: PM-GOV-004): a successor nobody stamped ends the mandate as one stamped does, within
     * its term as past it, so a later manager is never in force beside an earlier one. The manager and the board continue past
     * `validTo` until then — with no successor they continue: an expired member keeps the office until a successor or
     * an end is recorded. The controller and the cashier do not continue: the rule names the board and the manager only.
     */
    // Rule: PM-GOV-004
    fun inForceOn(date: LocalDate, ofTheEntrance: List<Mandate>): Boolean {
        if (date.isBefore(validFrom)) return false
        if (succeededAt != null && !date.isBefore(succeededAt)) return false
        if (ofTheEntrance.any { it.succeeds(this) && !it.validFrom.isAfter(date) }) return false
        return date.isBefore(validTo) || role in CONTINUING
    }

    /**
     * The first day this mandate is no longer in force, as far as the record says — the day [inForceOn] turns false:
     * the day an end is recorded, the first day of the earliest mandate that [succeeds] it, or, for an office that does
     * not continue, the day its term ends, whichever comes first. Null only for a manager or a board member nothing on
     * record ends: that one is open.
     */
    // Rule: PM-GOV-004
    fun endsOnRecord(ofTheEntrance: List<Mandate>): LocalDate? {
        val successor = ofTheEntrance.filter { it.succeeds(this) }.minOfOrNull { it.validFrom }
        return listOfNotNull(succeededAt, successor, validTo.takeUnless { role in CONTINUING }).minOrNull()
    }

    /**
     * How the mandate stands on [date] (Rule: PM-GOV-004) — or null when it is not in force that day. A derived fact,
     * from the mandate's own dates and the one reading of "successor"; nothing is stored, so nothing can disagree with
     * the mandate. **A standing is a fact to be read**: the acceptance's election task is `compliance`'s, raised by its
     * sweep from [MandateStanding]; nothing is scheduled here.
     *
     * The manager and the board: **in term**; then **an election is due**, once the date is within [reminderDays] of the
     * day the office is left — the day the term ends, or an earlier day an end is recorded for — unless a mandate that
     * succeeds this one is already on record; then **acting past term**, from the day the term ends for as long as
     * nobody has taken the place (the incumbent continues). An end recorded with nobody to succeed — a resignation —
     * silences nothing: the election is due by that day. The controller and the cashier are in term or not in force:
     * the rule names the board and the manager only.
     */
    // Rule: PM-GOV-004
    fun standingOn(date: LocalDate, ofTheEntrance: List<Mandate>, reminderDays: (leaves: LocalDate) -> Long?): Standing? {
        if (!inForceOn(date, ofTheEntrance)) return null
        val until = endsOnRecord(ofTheEntrance)
        if (role !in CONTINUING) return Standing(StandingKind.IN_TERM, until = until)
        if (!date.isBefore(validTo)) return Standing(StandingKind.EXPIRED_ACTING, electBy = validTo, actingSince = validTo, until = until)
        if (ofTheEntrance.any { it.succeeds(this) }) return Standing(StandingKind.IN_TERM, until = until)   // somebody is elected to follow
        val leaves = listOfNotNull(validTo, succeededAt).min()
        val reminder = reminderDays(leaves) ?: return Standing(StandingKind.IN_TERM, until = until)        // the law holds no period for that day
        return if (date.isBefore(leaves.minusDays(reminder))) Standing(StandingKind.IN_TERM, until = until)
        else Standing(StandingKind.ELECTION_DUE, electBy = leaves, until = until)
    }

    /**
     * Whether this mandate and [other] are in force on a common day — each from its first day up to [endsOnRecord],
     * open where that is null. Both are in force over one unbroken run of days, so the runs are compared.
     */
    // Rule: PM-FUND-004
    fun overlaps(other: Mandate, ofTheEntrance: List<Mandate>): Boolean {
        val ends = endsOnRecord(ofTheEntrance)
        val otherEnds = other.endsOnRecord(ofTheEntrance)
        return (otherEnds == null || validFrom.isBefore(otherEnds)) && (ends == null || other.validFrom.isBefore(ends))
    }

    private companion object {
        val OFFICES = mapOf("BM" to Role.BM, "MB" to Role.MB, "CTL" to Role.CTL, "CSH" to Role.CSH)
        val CONTINUING = setOf(Role.BM, Role.MB)
        val EXECUTIVE = setOf("BM", "MB", "PMC")
        const val MANAGER = "BM"
        const val CONTROLLER = "CTL"
    }
}

/** How a mandate in force stands (Rule: PM-GOV-004): within its dates, an election due, or acting past them until a successor. */
enum class StandingKind { IN_TERM, ELECTION_DUE, EXPIRED_ACTING }

/**
 * A mandate's standing on a date. [electBy] is the day the office is left — the day the term ends, or an earlier
 * recorded end: PM-GOV-005 wants the election no later; [actingSince] the day from which the office is held past its
 * term; [until] the first day the mandate is no longer in force, where the record says ([Mandate.endsOnRecord]).
 */
data class Standing(val kind: StandingKind, val electBy: LocalDate? = null, val actingSince: LocalDate? = null, val until: LocalDate? = null)

/**
 * A mandate in force in an entrance on a date, with how it stands. The office-holder is a party's id — or nobody, where
 * the mandate names none — and [partyName] the registry's name for it, only where the reader may read the book
 * ([PartyNames]); absent otherwise. [chair] is the board member who chairs the management board that day (PM-FUND-004).
 * [remuneration] is what the GA set for the office (PM-GOV-015) — absent where none is recorded, which is "not set";
 * an amount of 0 is the GA's resolution to pay nothing. [electionDueBy] is the day a manager's or a board member's
 * mandate expires — its `validTo`, no later than which the next election is to be scheduled (PM-GOV-005) — and
 * [daysLeft] the calendar days from the legal today to it, negative once it has passed; both absent for the controller
 * and the cashier, whose election the rule does not name. [protocolRef] is the protocol that elected the office-holder,
 * as the mandate was recorded with it — what a municipal filing names as the electing protocol (PM-REG-003); absent
 * where the mandate carries none. It is the reference only: a certified copy is not this module's to make.
 */
data class StandingMandate(
    val mandateId: UUID,
    val partyId: UUID?,
    val role: Role,
    val validFrom: LocalDate,
    val validTo: LocalDate,
    val standing: Standing,
    val partyName: String? = null,
    val chair: Boolean = false,
    val remuneration: Remuneration? = null,
    val electionDueBy: LocalDate? = null,
    val daysLeft: Long? = null,
    val protocolRef: String? = null,
)

/** A mandate that takes another's place (PM-GOV-004): its id and its first day. */
data class FollowingMandate(val mandateId: UUID, val validFrom: LocalDate)

/** A party holding a role in an entrance on a date, and the mandate that says so. */
data class RoleHolder(val partyId: UUID, val role: Role, val mandateId: UUID)

/**
 * Roles from mandates (ADR-002): the manager, the board, the controller and the cashier are whoever holds a mandate in
 * force on the date asked about — derived from the mandate, never copied beside it, so the two cannot disagree. Any
 * past date is an ordinary question (Rule: PM-SEC-011).
 */
@Service
class MandateRoles(private val mandates: MandateStore, private val asked: AskedEntrance) : RoleSource {

    /** Read in the scope of the entrance asked about ([AskedEntrance]): the asker's roles there, whatever their request's path names. */
    // Rule: PM-SEC-011
    // Rule: PM-PMC-007
    override fun held(who: Asking, entranceId: UUID, asAt: LocalDate): Set<Held> {
        val party = who.party ?: return emptySet()
        val all = asked.read(entranceId) { mandates.ofEntrance(entranceId) }
        return all.filter { it.partyId == party && it.inForceOn(asAt, all) }.mapNotNullTo(mutableSetOf()) { m -> m.role?.let { Held(it, m.entranceId) } }
    }

    /** Rule: PM-SEC-011 — who held which role in the entrance on that date. */
    @Transactional(readOnly = true)
    fun holdersOn(entranceId: UUID, asAt: LocalDate): Set<RoleHolder> {
        val all = mandates.ofEntrance(entranceId)
        return all.filter { it.inForceOn(asAt, all) }.mapNotNullTo(mutableSetOf()) { m -> m.role?.let { role -> m.partyId?.let { RoleHolder(it, role, m.id) } } }
    }
}

/**
 * How every mandate in force in an entrance stands on a date (Rule: PM-GOV-004): who is in term, for whom an election
 * is due and by when, who is acting past term and since when. In-process only: no endpoint serves it; `compliance`'s
 * sweep raises the election task from it (PM-GOV-004). The same mandates, read the same way, as [MandateRoles]: a mandate has a
 * standing exactly when it is in force — one that names no party included, since its office still needs an election.
 * [successorOf] is the same reading of "a successor is elected" — what closes the election task the sweep raises.
 */
@Service
class MandateStanding(private val mandates: MandateStore) {

    init {
        // A period the law module does not know at all is a mistake here, not "no reminder": say so when the application starts.
        constantOn(REMINDER, FAR_AHEAD)
    }

    // Rule: PM-GOV-015
    // Rule: PM-REG-003
    @Transactional(readOnly = true)
    fun of(entranceId: UUID, on: LocalDate): List<StandingMandate> {
        val all = mandates.ofEntrance(entranceId)
        return all.mapNotNull { m ->
            val role = m.role ?: return@mapNotNull null
            m.standingOn(on, all, ::reminderDays)?.let { StandingMandate(m.id, m.partyId, role, m.validFrom, m.validTo, it, chair = m.chair, remuneration = m.remuneration, protocolRef = m.protocolRef) }
        }
    }

    /**
     * The earliest mandate on record that [Mandate.succeeds] the mandate [mandateId] of the entrance (Rule: PM-GOV-004) —
     * its id and first day — or null: none yet, or no such mandate. A recorded end with nobody to follow is no successor.
     */
    // Rule: PM-GOV-004
    @Transactional(readOnly = true)
    fun successorOf(entranceId: UUID, mandateId: UUID): FollowingMandate? {
        val all = mandates.ofEntrance(entranceId)
        val earlier = all.firstOrNull { it.id == mandateId } ?: return null
        return all.filter { it.succeeds(earlier) }.minByOrNull { it.validFrom }?.let { FollowingMandate(it.id, it.validFrom) }
    }

    /**
     * The parties an entrance's mandates name, each with the mandates that name it — every mandate on record, standing
     * or ended (Rule: PM-BOOK-002). A mandate is recorded in one entrance, so this is the entrance it shows its party in;
     * registry ties a party registered with no entrance by it (#451). Read in the caller's scope: one that does not
     * cover the entrance sees no mandate of it.
     */
    // Rule: PM-BOOK-002
    @Transactional(readOnly = true)
    fun partiesNamed(entranceId: UUID): Map<UUID, List<UUID>> =
        mandates.ofEntrance(entranceId).filter { it.partyId != null }.groupBy({ it.partyId!! }, { it.id })

    /**
     * How long before an office is left the election is called due: the law module's value in force on that day
     * (Rule: PM-SYS-002) — or null on a day the law holds none, when no reminder is given and none is invented.
     */
    // TODO(legal): PM-GOV-004 — MANDATE_ELECTION_REMINDER_DAYS is the catalogue's reminder, not a statutory period; unconfirmed.
    private fun reminderDays(leaves: LocalDate): Long? =
        try {
            numberOn(REMINDER, leaves.toString()).toLong()
        } catch (e: NoSuchElementException) {
            null
        }

    private companion object {
        const val REMINDER = "MANDATE_ELECTION_REMINDER_DAYS"
        const val FAR_AHEAD = "9999-12-31"
    }
}
