package zues.app.registry

import java.time.LocalDate
import java.util.UUID

/**
 * The Book of the Condominium (домова книга, чл. 7 ЗУЕС) — PM-BOOK-001/002. It is a **read** over
 * the registry's own record: units, titles, household and non-use, assembled on demand, never a
 * second copy of any of them (one fact, one home). Party identity numbers never appear — names
 * only, as a resident may read them (PM-BOOK-011); the whole book resolves **as of** a date, never
 * today (PM-ORG-011).
 */

/**
 * A party recorded against a unit — the party's own id (the platform's key, not an identity number) beside the
 * name, the role (OWN | USR) and the share; never an identity number (PM-BOOK-011).
 */
data class BookParty(val partyId: UUID, val name: String, val role: String, val share: String)

/**
 * A household member in residence on the book's date (PM-BOOK-002 "household members"): the member's own id, the party
 * behind them and its name where one is tied — null where the member was entered with none — the child-under-six flag
 * and the stay. The name only, never an identity number (PM-BOOK-011).
 */
data class BookMember(
    val memberId: UUID,
    val partyId: UUID?,
    val name: String?,
    val childUnder6: Boolean,
    val from: LocalDate,
    val to: LocalDate?,
)

/**
 * Rights the owner and the user of the unit agreed (PM-BOOK-002 "agreed owner–user rights"), as entered and not since
 * corrected: the day agreed, the two parties by name — never an identity number (PM-BOOK-011) — the terms, the document.
 */
data class BookOwnerUserRights(
    val entryId: UUID,
    val agreedOn: LocalDate,
    val ownerPartyId: UUID,
    val ownerName: String?,
    val userPartyId: UUID,
    val userName: String?,
    val terms: String,
    val documentRef: String?,
)

/**
 * A temporary occupant of the unit (PM-BOOK-002 "temporary occupants"), as entered and not since corrected: the display
 * name and the stay's first and last day — never an identity number or an address (PM-BOOK-011). The name is null once
 * the retention has anonymised the entry (PM-BOOK-010): the unit and the days still show.
 */
data class BookTemporaryOccupant(val entryId: UUID, val displayName: String?, val from: LocalDate, val to: LocalDate)

/** A closed span of declared non-use (PM-BOOK-002 "periods of non-use"). */
data class BookNonUse(val from: LocalDate, val to: LocalDate)

/**
 * One unit's line in the book (PM-BOOK-002). [complete] is the rule's acceptance: a unit missing
 * ideal parts or an owner name cannot be marked book-complete. Built area is recorded when a survey
 * has it and is null otherwise — its absence does not, by itself, make a unit incomplete. [household] is who lives
 * there on the book's date; [householdCount] is its size.
 */
data class BookUnitEntry(
    val unitId: UUID,
    val designation: String,
    val builtAreaM2: String?,
    val idealParts: String,
    val parties: List<BookParty>,
    val householdCount: Int,
    val household: List<BookMember>,
    val nonUse: List<BookNonUse>,
    val complete: Boolean,
    val ownerUserRights: List<BookOwnerUserRights> = emptyList(),
    val temporaryOccupants: List<BookTemporaryOccupant> = emptyList(),
)

/**
 * The book for one entrance as of [asOf] (PM-BOOK-001 — the electronic book is the system of
 * record; this is its read/export). [complete] is true only when the entrance has units and every
 * one of them is book-complete.
 */
data class CondominiumBook(
    val entranceId: UUID,
    val asOf: LocalDate,
    val units: List<BookUnitEntry>,
    val complete: Boolean,
)

/**
 * PM-BOOK-002 completeness, pure so it is proved without a database: a unit is book-complete only
 * with ideal parts recorded and at least one owner named.
 */
object BookCompleteness {
    fun complete(idealParts: String?, ownerNames: List<String>): Boolean =
        !idealParts.isNullOrBlank() && ownerNames.isNotEmpty()
}
