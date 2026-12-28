package zues.app.registry

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.PlaintextToSeal
import java.sql.Timestamp

/**
 * An entry of the book recording rights the owner and the user of a unit agreed between them (PM-BOOK-002 "agreed
 * owner–user rights"; the owner's answer on #437 Q2, 2026-12-05): the day agreed, the owner and the user — parties of
 * the unit's own entrance — the agreed terms as a short text, and an optional reference to a document. No split of
 * charges: who is billed is a fee rule. Append-only (PM-SEC-004): an entry is never edited; a correction is a new entry
 * that names the one it [corrects], and the corrected one leaves the book. [enteredBy] and [enteredAt] say who entered it
 * and when — null [enteredBy] with sign-in off.
 */
data class OwnerUserRights(
    val id: UUID,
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

/** The agreed terms are free text about two persons (PM-SEC-005, PM-SEC-010; ADR-017 §2.3). */
internal val OWNER_USER_TERMS = PersonalField("registry.owner_user_rights.terms")

/** The reference names a notarial deed's number, which names the notary (PM-SEC-005, PM-SEC-010; ADR-017 §2.3). */
internal val OWNER_USER_DOCUMENT_REF = PersonalField("registry.owner_user_rights.document_ref")

/** An entry is written once, its terms and document reference sealed, and read with them opened; never saved over or deleted. */
interface OwnerUserRightsRepository {
    fun insert(entry: OwnerUserRights): OwnerUserRights
    fun findByEntranceId(entranceId: UUID): List<OwnerUserRights>
    fun findByUnitId(unitId: UUID): List<OwnerUserRights>
}

@Component
class JdbcOwnerUserRights(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : OwnerUserRightsRepository {
    // Rule: PM-BOOK-002
    // Rule: PM-SEC-010 — the terms and the document reference sealed under the entry's entrance's key
    override fun insert(entry: OwnerUserRights): OwnerUserRights {
        jdbc.update(
            """INSERT INTO registry.owner_user_rights (id, entrance_id, unit_id, owner_party_id, user_party_id, agreed_on, terms_sealed,
                   document_ref_sealed, corrects, entered_by, entered_at)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            entry.id, entry.entranceId, entry.unitId, entry.ownerPartyId, entry.userPartyId, entry.agreedOn,
            cipher.seal(entry.entranceId, OWNER_USER_TERMS, entry.terms),
            entry.documentRef?.let { cipher.seal(entry.entranceId, OWNER_USER_DOCUMENT_REF, it) }, entry.corrects, entry.enteredBy,
            Timestamp.from(entry.enteredAt),
        )
        return entry
    }

    override fun findByEntranceId(entranceId: UUID) = read("entrance_id", entranceId)

    override fun findByUnitId(unitId: UUID) = read("unit_id", unitId)

    // Rule: PM-SEC-010 — opened under the row's own entrance; a row not yet sealed is read as it stands
    private fun read(column: String, id: UUID): List<OwnerUserRights> = jdbc.query(
        """SELECT id, entrance_id, unit_id, owner_party_id, user_party_id, agreed_on, terms, terms_sealed, document_ref, corrects,
                  entered_by, entered_at, document_ref_sealed
             FROM registry.owner_user_rights WHERE $column = ?""",
        { rs, _ ->
            val of = rs.getObject(2, UUID::class.java)
            OwnerUserRights(
                rs.getObject(1, UUID::class.java), of, rs.getObject(3, UUID::class.java), rs.getObject(4, UUID::class.java),
                rs.getObject(5, UUID::class.java), rs.getObject(6, LocalDate::class.java),
                rs.getBytes(8)?.let { cipher.open(of, OWNER_USER_TERMS, it) } ?: rs.getString(7),
                rs.getBytes(13)?.let { cipher.open(of, OWNER_USER_DOCUMENT_REF, it) } ?: rs.getString(9), rs.getObject(10, UUID::class.java), rs.getObject(11, UUID::class.java),
                rs.getTimestamp(12).toInstant(),
            )
        },
        id,
    )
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
        return rights.insert(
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

/**
 * The agreed owner–user terms written in plaintext before the field cipher (PM-SEC-010, ADR-017 §2.3), sealed in place by the one-off
 * `DOMUVAI_SEAL_EXISTING=1` command — the one change the table's trigger lets through, once, in the SYSTEM scope.
 */
@Component
class RightsTermsToSeal(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : PlaintextToSeal {
    override val what = "registry.owner_user_rights (terms)"

    private class Plain(val id: UUID, val entranceId: UUID, val value: String)

    // Rule: PM-SEC-010
    @Transactional
    override fun sealExisting(): Int = jdbc.query(
        "SELECT id, entrance_id, terms FROM registry.owner_user_rights WHERE terms IS NOT NULL ORDER BY entered_at, id FOR UPDATE",
        { rs, _ -> Plain(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getString(3)) },
    ).sumOf { row ->
        val updated = jdbc.update(
            "UPDATE registry.owner_user_rights SET terms = NULL, terms_sealed = ? WHERE id = ? AND terms_sealed IS NULL",
            sealedAndOpened(cipher, row.entranceId, OWNER_USER_TERMS, row.value), row.id,
        )
        // a row nothing was changed for stops the command, and the transaction rolls every row back
        check(updated == 1) { "the registry.owner_user_rights row ${row.id} was not sealed: the table let no change through; nothing is sealed" }
        updated
    }
}

/**
 * The document references written in plaintext before the field cipher (PM-SEC-010, ADR-017 §2.3), sealed in place by the
 * one-off `DOMUVAI_SEAL_EXISTING=1` command, as [RightsTermsToSeal] seals the terms of the same rows.
 */
@Component
class RightsDocumentRefsToSeal(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : PlaintextToSeal {
    override val what = "registry.owner_user_rights (document_ref)"

    private class Plain(val id: UUID, val entranceId: UUID, val value: String)

    // Rule: PM-SEC-010
    @Transactional
    override fun sealExisting(): Int = jdbc.query(
        "SELECT id, entrance_id, document_ref FROM registry.owner_user_rights WHERE document_ref IS NOT NULL ORDER BY entered_at, id FOR UPDATE",
        { rs, _ -> Plain(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getString(3)) },
    ).sumOf { row ->
        val updated = jdbc.update(
            "UPDATE registry.owner_user_rights SET document_ref = NULL, document_ref_sealed = ? WHERE id = ? AND document_ref_sealed IS NULL",
            sealedAndOpened(cipher, row.entranceId, OWNER_USER_DOCUMENT_REF, row.value), row.id,
        )
        // a row nothing was changed for stops the command, and the transaction rolls every row back
        check(updated == 1) { "the registry.owner_user_rights row ${row.id} was not sealed: the table let no change through; nothing is sealed" }
        updated
    }
}
