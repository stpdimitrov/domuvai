package zues.app.registry

import org.springframework.data.annotation.Id
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.data.repository.Repository
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * A declaration for entry in the Book of the Condominium (Rule: PM-BOOK-003), on the template in
 * force when it was filed (Rule: PM-BOOK-004). [filedOn] is the system's date, never the caller's —
 * the filing date decides timeliness.
 */
@Table("book_declaration")
data class BookDeclaration(
    @Id val id: UUID,
    val entranceId: UUID,
    val unitId: UUID,
    val partyId: UUID,
    val kind: String,              // DeclarationKind
    val filedOn: LocalDate,
    val templateVersion: String,
    /** Rule: PM-BOOK-003 — who filed it: the declarant, or the manager recording it (PM-BOOK-005). Null with sign-in switched off. */
    val filedBy: UUID? = null,
    /** Rule: PM-BOOK-009 — filed by a resident online, it awaits the manager's approval; said once, when filed, never changed. */
    val awaitsApproval: Boolean = false,
)

/**
 * The manager's or the board's answer to a declaration awaiting approval (Rule: PM-BOOK-009): approved or rejected, with
 * a reason, by whom and when — a row of its own, written once and never changed or deleted (Rule: PM-SEC-004).
 */
@Table("book_declaration_decision")
data class BookDeclarationDecision(
    @Id val id: UUID,
    val entranceId: UUID,
    val declarationId: UUID,
    val outcome: String,           // DeclarationOutcome
    val reason: String,
    val decidedOn: LocalDate,
    val decidedAt: Instant,
    val decidedBy: UUID,
)

/** What the manager or the board answered a pending declaration. */
enum class DeclarationOutcome { APPROVED, REJECTED }

/**
 * Where a declaration stands: ENTERED as filed by the manager or the board (or before approval existed), PENDING the
 * manager's answer, or APPROVED / REJECTED by it. Only ENTERED and APPROVED count as filed (PM-BOOK-003).
 */
enum class DeclarationState { ENTERED, PENDING, APPROVED, REJECTED }

/** Reads only: a decision is written once, through the aggregate template, and never saved over or deleted. */
interface BookDeclarationDecisionRepository : Repository<BookDeclarationDecision, UUID> {
    fun findByEntranceId(entranceId: UUID): List<BookDeclarationDecision>
}

/** Why a declaration is filed: title or use newly acquired, or a change of the declared data. */
enum class DeclarationKind { ACQUISITION, CHANGE }

interface BookDeclarationRepository : ListCrudRepository<BookDeclaration, UUID> {
    fun findByEntranceId(entranceId: UUID): List<BookDeclaration>
}
