package zues.app.assembly

import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.conversion.DbActionExecutionException
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.kernel.toSofiaDate
import zues.law.LegalDate
import zues.law.MajorityNotInForce
import zues.law.MajorityRule
import zues.law.absenteeVotingOn
import zues.law.majorityRuleOn
import java.sql.SQLException
import java.time.Clock
import java.time.Instant
import java.util.UUID

/** Convening, as the service takes it: who convenes is the sign-in's party, put here by the guard, never read from a request. */
data class Convene(
    val convenedBy: UUID,
    val convenedAs: String,
    val scheduledAt: Instant,
    val place: String,
    val mode: String,
    val urgent: Boolean = false,
    val urgencyReason: String? = null,
    /** The body that decides (PM-GOV-014): chosen where the entrance has both, implied where it has one. */
    val decidingBody: String? = null,
)

/** The majority `law` has in force for an item type on a legal date. */
fun interface Majorities {
    fun on(itemType: String, on: LegalDate): MajorityRule
}

@Component
class LawMajorities : Majorities {
    override fun on(itemType: String, on: LegalDate): MajorityRule = majorityRuleOn(itemType, on)
}

/** The capacity of an assembly convened by the owners on a petition — never accepted from a caller. */
const val OWNERS = "OWNERS"

private val AGENDA_OPEN = setOf(AssemblyStatus.DRAFT.name, AssemblyStatus.NOTICED.name)

/** An agenda item as bound, and whether adding it voided a posted notice (PM-GA-006). */
data class AgendaItemBound(val item: AgendaItem, val majority: MajorityRule, val noticeVoided: Boolean)

/**
 * The database's own words for a reference to a row that is not there, or null if the failure is something
 * else. The registry's tables are not this module's to read: the foreign keys say who is missing, and the
 * constraint's name is in the message whatever language the server speaks.
 */
internal fun missingReference(e: Throwable): String? =
    generateSequence(e) { it.cause }.filterIsInstance<SQLException>().firstOrNull()
        ?.takeIf { it.sqlState == FOREIGN_KEY_VIOLATION }?.message.orEmpty().ifEmpty { null }

private const val FOREIGN_KEY_VIOLATION = "23503"   // SQLSTATE

/** The item's type is known to the law, but no majority is in force for it on the meeting's day: the item cannot be bound. */
class MajorityPending(message: String) : RuntimeException(message)

/** Convening a general assembly and building its agenda, while it is a draft. */
@Service
class AssemblyService(
    private val aggregates: JdbcAggregateTemplate,
    private val assemblies: AssemblyRepository,
    private val agenda: AgendaItemRepository,
    private val majorities: Majorities,
    private val clock: Clock,
    private val forms: ManagementForms,
    private val rows: AssemblyRows,
) {
    // Rule: PM-GA-002
    // Rule: PM-GA-005
    // Rule: PM-GOV-014
    @Transactional
    fun convene(entranceId: UUID, request: Convene, by: Actor): Assembly {
        val office = ConvenorOffice.entries.firstOrNull { it.name == request.convenedAs }     // any other capacity may not convene
            ?: throw IllegalArgumentException("an assembly is convened as MB, BM or CTL (PM-GA-002), not as \"${request.convenedAs}\"")
        return draft(entranceId, request.copy(convenedAs = office.name), by) { it }
    }

    /**
     * The owners convene on their petition (PM-GA-003). Not reachable by naming a capacity: [PetitionService]
     * calls it once the petition is weighed, and [onPetition] puts the petition and what unlocked it on the draft.
     */
    // Rule: PM-GA-003
    @Transactional
    fun conveneByOwners(entranceId: UUID, request: Convene, by: Actor, onPetition: (Assembly) -> Assembly): Assembly =
        draft(entranceId, request.copy(convenedAs = OWNERS), by, onPetition)

    /**
     * The draft is the convenor's: [by] is who convenes, and the sign-in behind them goes on the record with them. Owners
     * convening on a petition convene the general assembly (PM-GA-003 is its rule), so where the entrance has both bodies
     * a petition's assembly is the general assembly's, never the association's.
     */
    // Rule: PM-GOV-014
    private fun draft(entranceId: UUID, request: Convene, by: Actor, complete: (Assembly) -> Assembly): Assembly {
        require(by.party == request.convenedBy) { "an assembly is convened by the one who convenes it" }
        val mode = MeetingMode.entries.firstOrNull { it.name == request.mode } ?: throw IllegalArgumentException("unknown mode \"${request.mode}\"")
        require(request.place.isNotBlank()) { "the place of the assembly is required" }
        val reason = request.urgencyReason?.trim()?.ifEmpty { null }
        require(!request.urgent || reason != null) { "an urgent assembly needs its justification (PM-GA-005)" }
        require(request.urgent || reason == null) { "a justification of urgency was given for an assembly not marked urgent (PM-GA-005)" }
        requireNoticeStillPossible(request.scheduledAt, request.urgent)
        val form = forms.of(entranceId) ?: throw NoSuchElementException("no entrance $entranceId")
        val asked = request.decidingBody ?: DecidingBody.GENERAL_ASSEMBLY.name.takeIf { request.convenedAs == OWNERS && form == BOTH_BODIES }
        val body = decidingBody(form, asked)
        val assembly = Assembly(
            id = UUID.randomUUID(), entranceId = entranceId, convenedBy = request.convenedBy, convenedAs = request.convenedAs,
            scheduledAt = request.scheduledAt, place = request.place.trim(), mode = mode.name,
            status = AssemblyStatus.DRAFT.name, urgent = request.urgent, urgencyReason = reason, noticeContentChangedAt = clock.instant(),
            convenedLoginIssuer = by.loginIssuer, convenedLoginSubject = by.loginSubject, decidingBody = body.name,
        )
        try {
            return rows.insert(complete(assembly))
        } catch (e: DbActionExecutionException) {
            // the registry's own tables are not this module's to read: the foreign keys say who is missing
            if (missingReference(e)?.contains("convened_by") == true) throw IllegalArgumentException("the convenor ${request.convenedBy} is not a registered party")
            if (missingReference(e) != null) throw NoSuchElementException("no entrance $entranceId")
            throw e
        }
    }

    /**
     * Puts an item on the agenda, bound to the majority in force for its type on the day the assembly
     * meets — a Sofia calendar day (PM-SYS-004), never today's law (PM-SYS-002). The posted notice
     * stated the full agenda, so an item added after posting voids it: the assembly is a draft again
     * and needs a new posting act, with its own notice period. An item whose majority excludes the respondent (an
     * expulsion) names them, and no other item does. A works item may be marked necessary and urgent, with [necessaryReason]
     * in words (PM-VOTE-008); no other item may be.
     */
    // Rule: PM-VOTE-004
    // Rule: PM-VOTE-006
    // Rule: PM-VOTE-010
    // Rule: PM-GA-006
    // Rule: PM-GA-017
    // Rule: PM-VOTE-008
    @Transactional
    fun addAgendaItem(
        entranceId: UUID, assemblyId: UUID, text: String, itemType: String, absenteeEligible: Boolean = false, respondentPartyId: UUID? = null,
        necessaryReason: String? = null, pendingItemId: UUID? = null, templateRef: String? = null, citedReportId: UUID? = null,
    ): AgendaItemBound {
        require(text.isNotBlank()) { "an agenda item needs its text" }
        require(necessaryReason == null || necessaryReason.isNotBlank()) { "a necessary and urgent item says why, in words (PM-VOTE-008)" }
        val assembly = assemblies.lock(assemblyId, entranceId) ?: throw NoSuchElementException("no assembly $assemblyId in entrance $entranceId")
        check(assembly.status in AGENDA_OPEN) { "the agenda of an assembly that is ${assembly.status} is closed" }
        val majority = try {
            // TODO(legal): PM-VOTE-010 — each type's row in zues.law is the recommended answer of 2026-12-24, not confirmed by counsel;
            // a type with no row (LUXURY_EXPENSE) is refused here as pending, and opens when its MajorityRule lands — no change here.
            majorities.on(itemType, toSofiaDate(assembly.scheduledAt))
        } catch (e: MajorityNotInForce) {
            if (e.known || e.pending != null) throw MajorityPending(e.message.orEmpty())
            throw IllegalArgumentException("unknown agenda item type $itemType")
        }
        require(majority.excludesRespondent == (respondentPartyId != null)) {
            if (majority.excludesRespondent) "an item of type $itemType names the person it concerns (${majority.rule})" else "only an item whose majority excludes the person concerned names one"
        }
        // TODO(legal): PM-GA-017 — only чл. 17 ал. 2 т. 3–6, from 31.12.2023: the recommended answer of 2026-12-24, not confirmed by counsel
        require(!absenteeEligible || absenteeVotingOn(majority.itemType, toSofiaDate(assembly.scheduledAt)) != null) {
            "absent owners vote in writing only on a decision under чл. 17 ал. 2 т. 3–6 (чл. 17а ЗУЕС), from 2023-12-31 — not on an item of type $itemType (PM-GA-017)"
        }
        require(necessaryReason == null || majority.itemType in NECESSARY_WORKS) {
            "only works on the common parts (${NECESSARY_WORKS.sorted().joinToString()}) are marked necessary and urgent (PM-VOTE-008), not $itemType"
        }
        val ordinal = maxOf(agenda.findByAssemblyIdOrderByOrdinal(assemblyId).maxOfOrNull { it.ordinal } ?: 0, agenda.lastRemovedOrdinal(assemblyId) ?: 0) + 1
        val item = try {
            rows.insert(AgendaItem(UUID.randomUUID(), entranceId, assemblyId, ordinal, text.trim(), majority.itemType, majority.id, absenteeEligible, respondentPartyId, necessaryReason?.trim(), pendingItemId, templateRef, citedReportId))
        } catch (e: DbActionExecutionException) {
            if (missingReference(e)?.contains("respondent_party_id") == true) throw IllegalArgumentException("the respondent $respondentPartyId is not a registered party")
            throw e
        }
        aggregates.insert(binding(item, majority, toSofiaDate(assembly.scheduledAt), BindingCause.ADDED, clock.instant()))
        return AgendaItemBound(item, majority, noticeVoided = noticeContentChanged(assembly))
    }

    /**
     * Takes a template item off a draft or posted agenda — only [AgendaTemplate] calls it, and records why. A posted
     * notice stated the item, so it is void (PM-GA-006). Every other item stays where it was put.
     */
    // Rule: PM-GOV-007
    // Rule: PM-GA-006
    @Transactional
    fun takeOff(entranceId: UUID, assemblyId: UUID, itemId: UUID): AgendaItem {
        val assembly = assemblies.lock(assemblyId, entranceId) ?: throw NoSuchElementException("no assembly $assemblyId in entrance $entranceId")
        check(assembly.status in AGENDA_OPEN) { "the agenda of an assembly that is ${assembly.status} is closed" }
        val item = agenda.findByAssemblyIdOrderByOrdinal(assemblyId).singleOrNull { it.id == itemId }
            ?: throw NoSuchElementException("no item $itemId on the agenda of assembly $assemblyId")
        check(item.templateRef != null) { "only an item the agenda template put there is taken off" }
        agenda.delete(item)
        noticeContentChanged(assembly)
        return rows.opened(item)
    }

    /**
     * Moves the meeting. The notice stated the date, the hour and the place, so a posted notice is void
     * and the assembly is a draft again; the new time must still leave room for a notice. Moved to another legal
     * day, every item is bound again to the law in force on that day (PM-SYS-002): its majority, and the quorum rows the
     * assembly will be weighed on, each binding stored with its basis; the earlier one stays. A day on which an item has
     * no majority in force, or loses what it was drafted with (absentee voting, a named respondent), refuses the move.
     */
    // Rule: PM-GA-004
    // Rule: PM-GA-006
    // Rule: PM-SYS-002
    // Rule: PM-GA-012
    @Transactional
    fun reschedule(entranceId: UUID, assemblyId: UUID, scheduledAt: Instant, place: String): Assembly {
        require(place.isNotBlank()) { "the place of the assembly is required" }
        val assembly = assemblies.lock(assemblyId, entranceId) ?: throw NoSuchElementException("no assembly $assemblyId in entrance $entranceId")
        check(assembly.status in AGENDA_OPEN) { "an assembly that is ${assembly.status} cannot be moved" }
        if (scheduledAt == assembly.scheduledAt && place.trim() == assembly.place) return assembly     // nothing moved: the notice stands
        requireNoticeStillPossible(scheduledAt, assembly.urgent)
        val day = toSofiaDate(scheduledAt)
        if (day != toSofiaDate(assembly.scheduledAt)) {
            // every item is checked before anything is written: a move refused for one item rebinds none
            val rebound = agenda.findByAssemblyIdOrderByOrdinal(assemblyId).map { it to rebind(it, day) }
            val at = clock.instant()
            rebound.forEach { (item, majority) ->
                if (majority.id != item.majorityRuleId) agenda.save(item.copy(majorityRuleId = majority.id))
                aggregates.insert(binding(item, majority, day, BindingCause.MOVED, at))
            }
        }
        val moved = assembly.copy(scheduledAt = scheduledAt, place = place.trim())
        noticeContentChanged(moved)
        return assemblies.findById(assemblyId).orElseThrow()
    }

    /** The majority in force for [item]'s type on [day], refused (strictly) where the item could not be drafted so on that day. */
    // Rule: PM-SYS-002
    // Rule: PM-VOTE-003
    private fun rebind(item: AgendaItem, day: LegalDate): MajorityRule {
        // TODO(legal): PM-VOTE-010 — each type's row in zues.law is the recommended answer of 2026-12-24, not confirmed by counsel
        val majority = try {
            majorities.on(item.itemType, day)
        } catch (e: MajorityNotInForce) {
            throw MajorityPending("item ${item.ordinal} (${item.itemType}) has no majority in force on $day, so the assembly is not moved there (PM-SYS-002): ${e.message}")
        }
        require(majority.excludesRespondent == (item.respondentPartyId != null)) {
            "item ${item.ordinal} (${item.itemType}) is decided on $day by ${majority.id}, which ${if (majority.excludesRespondent) "names" else "names no"} person concerned: the assembly is not moved there (PM-SYS-002)"
        }
        // TODO(legal): PM-GA-017 — only чл. 17 ал. 2 т. 3–6: the recommended answer of 2026-12-24, not confirmed by counsel
        require(!item.absenteeEligible || absenteeVotingOn(majority.itemType, day) != null) {
            "item ${item.ordinal} (${item.itemType}) is open to absent owners, which the law in force on $day does not allow: the assembly is not moved there (PM-GA-017, PM-SYS-002)"
        }
        return majority
    }

    /**
     * What a notice must state has changed. A posted notice no longer says what the assembly is, so the
     * assembly is a draft again; and no posting from before this moment can be its notice. True when a
     * posted notice was voided.
     */
    private fun noticeContentChanged(assembly: Assembly): Boolean {
        assemblies.save(
            assembly.copy(status = AssemblyStatus.DRAFT.name, noticePostedAt = null, noticePostingId = null, noticeContentChangedAt = clock.instant()),
        )
        return assembly.status == AssemblyStatus.NOTICED.name
    }

    /** Scheduling a meeting that a notice posted this instant would already be too late for, or an ordinary one on a holiday, is blocked. */
    // Rule: PM-GA-004
    private fun requireNoticeStillPossible(scheduledAt: Instant, urgent: Boolean) {
        val now = clock.instant()
        require(noticeInTime(now, scheduledAt, urgent)) { tooSoon(now, urgent) }
        holidayBar(scheduledAt, urgent)?.let { throw IllegalArgumentException(it) }
    }

    /** An entrance's assemblies, the one meeting latest first — read as one is (PM-GA-002). */
    // Rule: PM-GA-002
    @Transactional(readOnly = true)
    fun list(entranceId: UUID): List<Assembly> = assemblies.findByEntranceIdOrderByScheduledAtDescIdAsc(entranceId)

    @Transactional(readOnly = true)
    fun read(entranceId: UUID, assemblyId: UUID): Pair<Assembly, List<AgendaItem>> {
        val assembly = assemblies.findById(assemblyId).filter { it.entranceId == entranceId }
            .orElseThrow { NoSuchElementException("no assembly $assemblyId in entrance $entranceId") }
        return assembly to agenda.findByAssemblyIdOrderByOrdinal(assemblyId).map(rows::opened)
    }
}
