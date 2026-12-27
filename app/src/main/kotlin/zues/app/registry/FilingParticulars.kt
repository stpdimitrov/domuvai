package zues.app.registry

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import zues.app.FieldCipher
import java.time.Instant
import java.util.UUID

/**
 * The building an entrance belongs to, as the registry stores it: its [address], and the identifiers it may carry —
 * the building's cadastral identifier and the entrance's own ЕИСЕС code. An identifier not stored is null,
 * never a default (Rule: PM-REG-003, PM-REG-004).
 */
data class FilingCondominium(
    val condominiumId: UUID,
    val address: String,
    val cadastralId: String?,
    val eisCode: String?,
)

/**
 * The contacts stored for one party, minimised to what a filing names: a phone and an e-mail, each as stored, null when
 * not stored. Nothing else of the party — no name, no identity number (Rule: PM-REG-003, PM-BOOK-011).
 */
data class FilingContacts(val phone: String?, val email: String?)

/**
 * The registry's published reads for the municipal filing (Rule: PM-REG-003): the building's identifier and address,
 * and the contacts of a member of the management body. Another module reads them through this port, never through
 * `registry`'s tables (ADR-003). Who may read them is the caller's decision; this port only reads.
 */
interface FilingParticulars {
    /** The building of [entranceId]; null when the registry knows no such entrance. */
    fun condominium(entranceId: UUID): FilingCondominium?

    /**
     * The contacts of [partyId], registered in [entranceId]; null when the registry knows no such party in that
     * entrance — a party of another entrance is not this one's to read (ADR-005).
     */
    fun contacts(entranceId: UUID, partyId: UUID): FilingContacts?

    /**
     * Every contact entry of [entranceId]'s parties, oldest first: whose contact and when it was entered — not what it
     * says (PM-BOOK-011). What compliance reads to know the filed contacts changed (PM-REG-002).
     */
    fun contactsEntered(entranceId: UUID): List<ContactEntered>
}

/** A contact entered for [partyId] at [enteredAt] (Rule: PM-REG-002): the entry's fact, never its content. */
data class ContactEntered(val partyId: UUID, val enteredAt: Instant)

/** The rows [FilingParticularsAdapter] reads, apart so the reading of them is tried without a database. */
interface FilingRows {
    fun condominium(entranceId: UUID): FilingCondominium?

    /** The party's `contact` document, opened (PM-SEC-010); `{}` when none is stored; null when no such party is registered in the entrance. */
    fun contact(entranceId: UUID, partyId: UUID): String?

    fun contactsEntered(entranceId: UUID): List<ContactEntered>
}

@Component
class JdbcFilingRows(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : FilingRows {
    // Rule: PM-REG-003
    // Rule: PM-REG-004 — the code is the entrance's own, never its building's
    override fun condominium(entranceId: UUID): FilingCondominium? =
        jdbc.query(
            """SELECT c.id, c.address, c.cadastral_id, e.eis_code
                 FROM registry.entrance e JOIN registry.condominium c ON c.id = e.condominium_id
                WHERE e.id = ?""",
            { rs, _ ->
                FilingCondominium(
                    condominiumId = rs.getObject("id", UUID::class.java),
                    address = rs.getString("address"),
                    cadastralId = rs.getString("cadastral_id"),
                    eisCode = rs.getString("eis_code"),
                )
            },
            entranceId,
        ).singleOrNull()

    // Rule: PM-REG-003
    // Rule: PM-SEC-010 — the document is opened through the field cipher, under the party's own entrance
    override fun contact(entranceId: UUID, partyId: UUID): String? =
        jdbc.query(
            "SELECT contact::text, contact_sealed FROM registry.party WHERE id = ? AND entrance_id = ?",
            { rs, _ -> currentContact(cipher, entranceId, rs.getString(1), rs.getBytes(2)) }, partyId, entranceId,
        ).singleOrNull()

    // Rule: PM-REG-002
    override fun contactsEntered(entranceId: UUID): List<ContactEntered> =
        jdbc.query(
            "SELECT party_id, entered_at FROM registry.party_contact_entry WHERE entrance_id = ? ORDER BY entered_at, id",
            { rs, _ -> ContactEntered(rs.getObject("party_id", UUID::class.java), rs.getTimestamp("entered_at").toInstant()) },
            entranceId,
        )
}

@Component
class FilingParticularsAdapter(private val rows: FilingRows, private val json: ObjectMapper) : FilingParticulars {

    // Rule: PM-REG-003
    @Transactional(readOnly = true)
    override fun condominium(entranceId: UUID): FilingCondominium? =
        rows.condominium(entranceId)?.let { it.copy(cadastralId = present(it.cadastralId), eisCode = present(it.eisCode)) }

    // Rule: PM-REG-003
    @Transactional(readOnly = true)
    override fun contacts(entranceId: UUID, partyId: UUID): FilingContacts? {
        val stored = rows.contact(entranceId, partyId) ?: return null
        val document = json.readTree(stored)
        return FilingContacts(phone = text(document, "phone"), email = text(document, "email"))
    }

    // Rule: PM-REG-002
    @Transactional(readOnly = true)
    override fun contactsEntered(entranceId: UUID): List<ContactEntered> = rows.contactsEntered(entranceId)

    /** A key's value when it is stored as text with something in it; anything else is absent, never guessed at. */
    private fun text(document: JsonNode, key: String): String? =
        document.get(key)?.takeIf { it.isTextual }?.asText()?.let(::present)

    private fun present(value: String?): String? = value?.takeIf { it.isNotBlank() }
}
