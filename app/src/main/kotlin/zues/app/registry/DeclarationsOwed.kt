package zues.app.registry

import java.time.LocalDate
import java.util.UUID

/** A declaration past its deadline on a day, by ids only — no name, no identity number (Rule: PM-BOOK-011). */
data class OwedDeclaration(
    val unitId: UUID,
    val partyId: UUID,
    val acquiredOn: LocalDate,
    val dueOn: LocalDate,
    /** Rule: PM-BOOK-009 — one of theirs was filed and awaits the manager's answer. */
    val pending: Boolean,
)

/**
 * The registry's published answer for another module about declarations for the book (Rule: PM-BOOK-003): the ones
 * owed on a day, as the console's overdue list reads them, and the day an owed one came to be filed.
 */
interface DeclarationsOwed {
    /** Owners and users whose title is in force on [on], past their deadline with nothing of theirs counted as filed. */
    fun owed(entranceId: UUID, on: LocalDate): List<OwedDeclaration>

    /**
     * The first day, on or before [on], on which a declaration of [partyId] for [unitId] filed since [acquiredOn] counted
     * as filed — its filing day, or the day it was approved (Rule: PM-BOOK-009); null while none does.
     */
    fun filedSince(entranceId: UUID, unitId: UUID, partyId: UUID, acquiredOn: LocalDate, on: LocalDate): LocalDate?
}
