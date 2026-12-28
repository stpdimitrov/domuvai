package zues.app.registry

import org.springframework.data.annotation.Id
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.PlaintextToSeal
import java.sql.Timestamp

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
data class BookDeclarationDecision(
    val id: UUID,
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

/** The reason of an answer is free text about the declarant (PM-SEC-005, PM-SEC-010; ADR-017 §2.3). */
internal val DECISION_REASON = PersonalField("registry.book_declaration_decision.reason")

/** A decision is written once, its reason sealed, and read with it opened; never saved over or deleted. */
interface BookDeclarationDecisionRepository {
    fun insert(decision: BookDeclarationDecision): BookDeclarationDecision
    fun findByEntranceId(entranceId: UUID): List<BookDeclarationDecision>
}

@Component
class JdbcDeclarationDecisions(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : BookDeclarationDecisionRepository {
    // Rule: PM-BOOK-009
    // Rule: PM-SEC-010 — the reason sealed under the decision's entrance's key
    override fun insert(decision: BookDeclarationDecision): BookDeclarationDecision {
        jdbc.update(
            """INSERT INTO registry.book_declaration_decision (id, entrance_id, declaration_id, outcome, reason_sealed, decided_on,
                   decided_at, decided_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?)""",
            decision.id, decision.entranceId, decision.declarationId, decision.outcome,
            cipher.seal(decision.entranceId, DECISION_REASON, decision.reason), decision.decidedOn,
            Timestamp.from(decision.decidedAt), decision.decidedBy,
        )
        return decision
    }

    // Rule: PM-SEC-010 — opened under the row's own entrance; a row not yet sealed is read as it stands
    override fun findByEntranceId(entranceId: UUID): List<BookDeclarationDecision> = jdbc.query(
        """SELECT id, entrance_id, declaration_id, outcome, reason, reason_sealed, decided_on, decided_at, decided_by
             FROM registry.book_declaration_decision WHERE entrance_id = ?""",
        { rs, _ ->
            val of = rs.getObject(2, UUID::class.java)
            BookDeclarationDecision(
                rs.getObject(1, UUID::class.java), of, rs.getObject(3, UUID::class.java), rs.getString(4),
                rs.getBytes(6)?.let { cipher.open(of, DECISION_REASON, it) } ?: rs.getString(5),
                rs.getObject(7, LocalDate::class.java), rs.getTimestamp(8).toInstant(), rs.getObject(9, UUID::class.java),
            )
        },
        entranceId,
    )
}

/** Why a declaration is filed: title or use newly acquired, or a change of the declared data. */
enum class DeclarationKind { ACQUISITION, CHANGE }

interface BookDeclarationRepository : ListCrudRepository<BookDeclaration, UUID> {
    fun findByEntranceId(entranceId: UUID): List<BookDeclaration>
}

/**
 * The reasons of answered declarations written in plaintext before the field cipher (PM-SEC-010, ADR-017 §2.3), sealed in place by the one-off
 * `DOMUVAI_SEAL_EXISTING=1` command — the one change the table's trigger lets through, once, in the SYSTEM scope.
 */
@Component
class DecisionReasonsToSeal(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : PlaintextToSeal {
    override val what = "registry.book_declaration_decision (reason)"

    private class Plain(val id: UUID, val entranceId: UUID, val value: String)

    // Rule: PM-SEC-010
    @Transactional
    override fun sealExisting(): Int = jdbc.query(
        "SELECT id, entrance_id, reason FROM registry.book_declaration_decision WHERE reason IS NOT NULL ORDER BY decided_at, id FOR UPDATE",
        { rs, _ -> Plain(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getString(3)) },
    ).sumOf { row ->
        val updated = jdbc.update(
            "UPDATE registry.book_declaration_decision SET reason = NULL, reason_sealed = ? WHERE id = ? AND reason_sealed IS NULL",
            sealedAndOpened(cipher, row.entranceId, DECISION_REASON, row.value), row.id,
        )
        // a row nothing was changed for stops the command, and the transaction rolls every row back
        check(updated == 1) { "the registry.book_declaration_decision row ${row.id} was not sealed: the table let no change through; nothing is sealed" }
        updated
    }
}
