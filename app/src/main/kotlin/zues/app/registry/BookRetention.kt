package zues.app.registry

import com.fasterxml.jackson.databind.node.ObjectNode
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.FieldCipher
import zues.app.identity_org.MandateStanding
import zues.app.identity_org.StaffStanding
import zues.kernel.toSofiaDate
import zues.law.numberOn
import java.sql.Timestamp
import java.time.Clock
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/** What one retention pass anonymised, per field group (Rule: PM-BOOK-010). */
data class RetentionApplied(
    val on: LocalDate,
    val householdUnlinked: Int,
    val animalPassportsCleared: Int,
    val temporaryOccupantsAnonymised: Int = 0,
    val contactsCleared: Int = 0,
    /** Parties whose contacts are kept: a resident link this pass can date them by is not held. */
    val contactsKeptNoDatableLink: Int = 0,
)

/**
 * The book's field groups a retention pass anonymises, each with the `:law` constant its window is read from
 * (Rule: PM-BOOK-010, "retention configurable per field group"). A temporary stay and a former resident's contacts read
 * the household window: their basis is a stay too, and no row of their own can be added — the law-row gate (PM-LAW-006)
 * ships a new row only with a ДВ source, and the owner's 3-month default rests on the GDPR, which has none.
 */
enum class RetentionGroup(val window: String) {
    HOUSEHOLD("BOOK_RETENTION_HOUSEHOLD_MONTHS"),
    ANIMAL("BOOK_RETENTION_ANIMAL_MONTHS"),
    TEMPORARY_OCCUPANT("BOOK_RETENTION_HOUSEHOLD_MONTHS"),
    CONTACT("BOOK_RETENTION_HOUSEHOLD_MONTHS"),
}

/** A temporary stay whose name is still held: its last day, and the Sofia day the book got it. */
data class NamedStay(val id: UUID, val stayTo: LocalDate, val enteredOn: LocalDate)

/**
 * The book keeps personal data only while its legal basis lasts, then anonymises it, with a window
 * per field group (Rule: PM-BOOK-010). For a resident or an animal the basis is the stay, so the
 * window runs from the day it ended (PM-BOOK-008) — or from the day that was recorded, if later, so a
 * backdated move-out cannot bring it forward — read from `:law` as of the day of the pass.
 * Anonymising removes the identifier and keeps the facts a charge was computed from — unit, dates,
 * the child-under-six flag, the species — so a past charge still reproduces (PM-FEE-014).
 *
 * A temporary occupant's name goes once the window has passed since the stay's last day (or since it was entered, if
 * later). A party's contacts go once it holds nothing in the entrance but household links, every one past the window:
 * no title, no agreed owner–user right, no mandate and no firm's staff assignment, standing or ended.
 *
 * Unlinking a household row takes away what dated the party's contacts, so the pass records the party and the day that
 * stay ended, and a later pass dates them from it too. Parties with contacts and neither a household link nor such a
 * record — unlinked before the record was kept, or never a resident — are only counted: no end day is guessed.
 *
 * Former owners and users are not anonymised here: a claim for charges they owe outlives their
 * title, and for how long is counsel's to say, not a default. Nor is a former officer, whose mandate's end the published
 * API does not give, nor the person record itself — other modules refer to it. Each pass records, per field group, how
 * many records it anonymised, and nothing else (PM-SEC-004).
 */
@Service
class BookRetentionService(
    private val aggregates: JdbcAggregateTemplate,
    private val household: HouseholdMemberRepository,
    private val animals: AnimalRepository,
    private val store: BookRetentionStore,
    private val mandates: MandateStanding,
    private val staff: StaffStanding,
    private val clock: Clock,
) {
    // Rule: PM-BOOK-010
    // Rule: PM-SEC-004
    @Transactional
    fun anonymiseDue(entranceId: UUID, on: LocalDate): RetentionApplied {
        if (!aggregates.existsById(entranceId, Entrance::class.java)) throw NoSuchElementException("no entrance $entranceId")
        // TODO(legal): PM-BOOK-010 — every window is the owner's 3-month default; counsel confirms no statute needs longer.
        val months = RetentionGroup.entries.associateWith { windowMonths(it, on) }
        val residents = household.findByEntranceId(entranceId)
        // the contacts are counted on the links as they stand: the household links are removed below
        val former = formerResidentsContacts(entranceId, residents, months.getValue(RetentionGroup.CONTACT), on)
        val contactsCleared = former.due.count { store.clearContacts(entranceId, it, on) }
        val unlinked = residents
            .filter { it.partyId != null && past(it.validTo, it.endRecordedOn, months.getValue(RetentionGroup.HOUSEHOLD), on) }
            .onEach {
                store.recordLinkEnd(entranceId, it.partyId!!, lastDay(it.validTo!!, it.endRecordedOn), on)
                aggregates.update(it.copy(partyId = null))
            }
        val cleared = animals.findByEntranceId(entranceId)
            .filter { it.vetPassportNo != null && past(it.validTo, it.endRecordedOn, months.getValue(RetentionGroup.ANIMAL), on) }
            .onEach { animals.update(it.copy(vetPassportNo = null)) }
        val stays = store.namedStays(entranceId)
            .filter { past(it.stayTo, it.enteredOn, months.getValue(RetentionGroup.TEMPORARY_OCCUPANT), on) }
            .count { store.anonymiseStay(it.id, on) }
        val applied = RetentionApplied(on, unlinked.size, cleared.size, stays, contactsCleared, former.undatable)
        val at = clock.instant().truncatedTo(ChronoUnit.MICROS)
        mapOf(
            RetentionGroup.HOUSEHOLD to applied.householdUnlinked, RetentionGroup.ANIMAL to applied.animalPassportsCleared,
            RetentionGroup.TEMPORARY_OCCUPANT to stays, RetentionGroup.CONTACT to contactsCleared,
        ).forEach { (group, count) -> store.recordPass(entranceId, on, group, count, Timestamp.from(at)) }
        return applied
    }

    /** A field group's window in months, from `:law` as of [on]. */
    protected fun windowMonths(group: RetentionGroup, on: LocalDate): Long = numberOn(group.window, on.toString()).toLong()

    /** The parties whose contacts are due, and how many hold contacts that nothing here can date. */
    private class FormerResidents(val due: Set<UUID>, val undatable: Int)

    /**
     * A party is due when it holds contacts, is linked to the entrance only as a resident — no title, no agreed
     * owner–user right, no mandate, no staff assignment, running or ended — and every stay of theirs, on a household
     * link or recorded when one was removed, is past [months].
     */
    // Rule: PM-BOOK-010
    private fun formerResidentsContacts(entranceId: UUID, residents: List<HouseholdMember>, months: Long, on: LocalDate): FormerResidents {
        val holding = store.contactHolders(entranceId)
        if (holding.isEmpty()) return FormerResidents(emptySet(), 0)
        val heldOtherwise = store.titledParties(entranceId) + mandates.partiesNamed(entranceId).keys + staff.personsAssigned(entranceId)
        val linked = residents.filter { it.partyId != null }.groupBy { it.partyId!! }
        val removed = store.linkEnds(entranceId)
        val residentsOnly = holding - heldOtherwise
        val due = residentsOnly.filter { party ->
            val rows = linked[party].orEmpty()
            val ends = removed[party].orEmpty()
            (rows.isNotEmpty() || ends.isNotEmpty()) &&
                rows.all { past(it.validTo, it.endRecordedOn, months, on) } && ends.all { past(it, null, months, on) }
        }.toSet()
        return FormerResidents(due, residentsOnly.count { it !in linked && it !in removed })
    }

    /**
     * Past a window of [months] on [on], counted from the later of the day the stay ended and the
     * day that was recorded. A current stay never is.
     */
    private fun past(ended: LocalDate?, recorded: LocalDate?, months: Long, on: LocalDate): Boolean =
        ended != null && !on.isBefore(lastDay(ended, recorded).plusMonths(months))

    /** The day a window is counted from: the later of the day the stay ended and the day that was recorded. */
    private fun lastDay(ended: LocalDate, recorded: LocalDate?): LocalDate = maxOf(ended, recorded ?: ended)
}

/**
 * The SQL of the retention's two append-only groups and its record (Rule: PM-BOOK-010, PM-SEC-004). Each table's trigger
 * lets through only the retention's own change: every identifying column NULL and the day stamped, once.
 */
@Component
class BookRetentionStore(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) {

    // Rule: PM-BOOK-010
    fun namedStays(entranceId: UUID): List<NamedStay> = jdbc.query(
        """SELECT id, stay_to, entered_at FROM registry.temporary_occupant
             WHERE entrance_id = ? AND anonymised_on IS NULL AND (display_name IS NOT NULL OR display_name_sealed IS NOT NULL)""",
        { rs, _ ->
            NamedStay(rs.getObject(1, UUID::class.java), rs.getObject(2, LocalDate::class.java), LocalDate.parse(toSofiaDate(rs.getTimestamp(3).toInstant())))
        },
        entranceId,
    )

    // Rule: PM-BOOK-010 — the name goes; unit, days and who entered it stay
    fun anonymiseStay(id: UUID, on: LocalDate): Boolean = jdbc.update(
        "UPDATE registry.temporary_occupant SET display_name = NULL, display_name_sealed = NULL, anonymised_on = ? WHERE id = ? AND anonymised_on IS NULL",
        on, id,
    ) == 1

    // Rule: PM-BOOK-010
    /** Keeps the day a removed household link ended, so the party's contacts can still be dated. */
    fun recordLinkEnd(entranceId: UUID, partyId: UUID, endedOn: LocalDate, on: LocalDate) {
        jdbc.update(
            "INSERT INTO registry.party_link_end (id, entrance_id, party_id, ended_on, recorded_on) VALUES (?, ?, ?, ?, ?)",
            UUID.randomUUID(), entranceId, partyId, endedOn, on,
        )
    }

    // Rule: PM-BOOK-010
    /** Per party, the recorded ends of its household links that a pass removed. */
    fun linkEnds(entranceId: UUID): Map<UUID, List<LocalDate>> = jdbc.query(
        "SELECT party_id, ended_on FROM registry.party_link_end WHERE entrance_id = ?",
        { rs, _ -> rs.getObject(1, UUID::class.java) to rs.getObject(2, LocalDate::class.java) },
        entranceId,
    ).groupBy({ it.first }, { it.second })

    // Rule: PM-BOOK-010
    /** The entrance's parties holding a contact: in their current document or in an entry not yet anonymised. */
    fun contactHolders(entranceId: UUID): Set<UUID> = jdbc.queryForList(
        """SELECT id FROM registry.party WHERE entrance_id = ? AND (contact IS NOT NULL OR contact_sealed IS NOT NULL)
           UNION
           SELECT party_id FROM registry.party_contact_entry WHERE entrance_id = ? AND anonymised_on IS NULL
             AND (phone IS NOT NULL OR email IS NOT NULL OR phone_sealed IS NOT NULL OR email_sealed IS NOT NULL)""",
        UUID::class.java, entranceId, entranceId,
    ).toSet()

    // Rule: PM-BOOK-010
    /** The entrance's parties that hold or held a title or an agreed owner–user right: never anonymised here. */
    fun titledParties(entranceId: UUID): Set<UUID> = jdbc.queryForList(
        """SELECT party_id FROM registry.title WHERE entrance_id = ?
           UNION SELECT owner_party_id FROM registry.owner_user_rights WHERE entrance_id = ?
           UNION SELECT user_party_id FROM registry.owner_user_rights WHERE entrance_id = ?""",
        UUID::class.java, entranceId, entranceId, entranceId,
    ).filterNotNull().toSet()

    /** Clears a party's phone and e-mail from its entries and its current document; true if anything was held. */
    // Rule: PM-BOOK-010
    // Rule: PM-SEC-010 — what else the document holds is sealed again under the party's entrance
    fun clearContacts(entranceId: UUID, partyId: UUID, on: LocalDate): Boolean {
        val entries = jdbc.update(
            """UPDATE registry.party_contact_entry SET phone = NULL, email = NULL, phone_sealed = NULL, email_sealed = NULL, anonymised_on = ?
                 WHERE entrance_id = ? AND party_id = ? AND anonymised_on IS NULL""",
            on, entranceId, partyId,
        )
        val current = jdbc.query(
            "SELECT contact::text, contact_sealed FROM registry.party WHERE id = ? AND entrance_id = ? AND (contact IS NOT NULL OR contact_sealed IS NOT NULL) FOR UPDATE",
            { rs, _ -> currentContact(cipher, entranceId, rs.getString(1), rs.getBytes(2)) }, partyId, entranceId,
        ).singleOrNull() ?: return entries > 0
        val document = DOCUMENTS.readTree(current) as? ObjectNode ?: return entries > 0
        if (!document.has("phone") && !document.has("email")) return entries > 0
        document.remove(listOf("phone", "email"))
        storeContactDocument(jdbc, cipher, entranceId, partyId, document)
        return true
    }

    // Rule: PM-SEC-004 — counts only, no personal data
    fun recordPass(entranceId: UUID, on: LocalDate, group: RetentionGroup, anonymised: Int, at: Timestamp) {
        jdbc.update(
            "INSERT INTO registry.book_retention_pass (id, entrance_id, applied_on, field_group, anonymised, at) VALUES (?, ?, ?, ?, ?, ?)",
            UUID.randomUUID(), entranceId, on, group.name, anonymised, at,
        )
    }
}
