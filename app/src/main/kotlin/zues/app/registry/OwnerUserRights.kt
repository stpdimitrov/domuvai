package zues.app.registry

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * An entry of the book recording rights the owner and the user of a unit agreed between them (PM-BOOK-002 "agreed
 * owner–user rights"; the owner's answer on #437 Q2, 2026-12-05): the day agreed, the owner and the user — parties of
 * the unit's own entrance — the agreed terms as a short text, and an optional reference to a document. No split of
 * charges: who is billed is a fee rule. Append-only (PM-SEC-004): an entry is never edited; a correction is a new entry
 * that names the one it [corrects], and the corrected one leaves the book. [enteredBy] and [enteredAt] say who entered it
 * and when — null [enteredBy] with sign-in off.
 */
@Table("owner_user_rights")
data class OwnerUserRights(
    @Id val id: UUID,
    val entranceId: UUID,
    val unitId: UUID,
    val ownerPartyId: UUID,
    val userPartyId: UUID,
    val agreedOn: LocalDate,
    val terms: String,
    /** Opaque: a notarial deed's number, an evidence id. Nothing is read behind it — evidence has no upload over HTTP yet. */
    val documentRef: String?,
    val corrects: UUID?,
    val enteredBy: UUID?,
    val enteredAt: Instant,
)

interface OwnerUserRightsRepository : ListCrudRepository<OwnerUserRights, UUID> {
    fun findByEntranceId(entranceId: UUID): List<OwnerUserRights>
    fun findByUnitId(unitId: UUID): List<OwnerUserRights>
}

/** What the manager or the board enters, from the agreement shown to them. [corrects] names the entry it replaces. */
data class RecordOwnerUserRights(
    val ownerPartyId: UUID?,
    val userPartyId: UUID?,
    val agreedOn: LocalDate?,
    val terms: String?,
    val documentRef: String? = null,
    val corrects: UUID? = null,
)

/** The longest terms and document reference kept — a bound on a short text, no legal number. */
const val OWNER_USER_RIGHTS_TEXT_MAX = 500

/** The book's entries of agreed owner–user rights (PM-BOOK-002): entered once each, never changed. */
@Service
class OwnerUserRightsEntries(
    private val units: PropertyUnitRepository,
    private val parties: PartyRepository,
    private val rights: OwnerUserRightsRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val clock: Clock,
) {
    /** Everything is checked before anything is stored; a refusal is an [IllegalArgumentException] naming the rule. */
    // Rule: PM-BOOK-002
    // Rule: PM-BOOK-011
    // Rule: PM-SEC-004
    @Transactional
    fun record(entranceId: UUID, unitId: UUID, entry: RecordOwnerUserRights, enteredBy: UUID?): UUID {
        // one answer whether the unit is missing or in another entrance: a manager here learns nothing of other entrances
        units.findById(unitId).orElse(null)?.takeIf { it.entranceId == entranceId }
            ?: throw NoSuchElementException("no unit $unitId in entrance $entranceId")
        val owner = requireNotNull(entry.ownerPartyId) { "PM-BOOK-002: the entry names the owner" }
        val user = requireNotNull(entry.userPartyId) { "PM-BOOK-002: the entry names the user" }
        require(owner != user) { "PM-BOOK-002: the owner and the user are two parties" }
        val agreedOn = requireNotNull(entry.agreedOn) { "PM-BOOK-002: the entry is dated the day agreed" }
        val terms = entry.terms?.trim().orEmpty()
        require(terms.isNotEmpty() && terms.length <= OWNER_USER_RIGHTS_TEXT_MAX) { "PM-BOOK-002: the agreed terms are a text of 1 to $OWNER_USER_RIGHTS_TEXT_MAX characters" }
        val documentRef = entry.documentRef?.trim()?.ifEmpty { null }
        require(documentRef == null || documentRef.length <= OWNER_USER_RIGHTS_TEXT_MAX) { "PM-BOOK-002: a document reference is at most $OWNER_USER_RIGHTS_TEXT_MAX characters" }
        // Rule: PM-ORG-001 — a party of another entrance (ADR-005) is answered as one unknown, so an id from elsewhere tells nothing
        val named = listOf(owner, user)
        val known = parties.findAllById(named).filter { it.entranceId == entranceId }.map { it.id }.toSet()
        require(known.containsAll(named)) { "PM-ORG-001: no party ${(named - known).joinToString()}" }
        entry.corrects?.let { earlier ->
            val ofUnit = rights.findByUnitId(unitId)
            require(ofUnit.any { it.id == earlier && it.entranceId == entranceId }) { "PM-BOOK-002: no entry $earlier of unit $unitId to correct" }
            // two corrections of one entry would leave the book two answers; the table's unique key refuses a concurrent second
            require(ofUnit.none { it.corrects == earlier }) { "PM-BOOK-002: entry $earlier is already corrected" }
        }
        return aggregates.insert(
            OwnerUserRights(
                id = UUID.randomUUID(),
                entranceId = entranceId,
                unitId = unitId,
                ownerPartyId = owner,
                userPartyId = user,
                agreedOn = agreedOn,
                terms = terms,
                documentRef = documentRef,
                corrects = entry.corrects,
                enteredBy = enteredBy,
                enteredAt = clock.instant().truncatedTo(ChronoUnit.MICROS),
            ),
        ).id
    }
}

/** Which entries the book shows on a day, pure so it is proved without a database. */
object OwnerUserRightsInForce {
    /** Those agreed on or before [on] that no entry of that day or earlier corrects: a later correction does not rewrite what stood on [on]. */
    // Rule: PM-BOOK-002
    fun on(entries: List<OwnerUserRights>, on: LocalDate): List<OwnerUserRights> {
        val corrected = entries.filter { it.agreedOn <= on }.mapNotNull { it.corrects }.toSet()
        return entries.filter { it.agreedOn <= on && it.id !in corrected }.sortedWith(compareBy({ it.agreedOn }, { it.enteredAt }))
    }
}
