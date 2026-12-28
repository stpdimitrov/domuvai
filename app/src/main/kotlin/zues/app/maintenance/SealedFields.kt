package zues.app.maintenance

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.PlaintextToSeal
import java.security.MessageDigest
import java.sql.ResultSet
import java.util.Base64
import java.util.UUID

/**
 * A personal value of the row as read (PM-SEC-010): the sealed one opened under the row's own entrance, or, in a row
 * written before the cipher, its plaintext. The result set carries both `<column>` and `<column>_sealed`.
 */
// Rule: PM-SEC-010
internal fun ResultSet.personal(cipher: FieldCipher, entranceId: UUID, field: PersonalField): String? {
    val column = field.qualified.substringAfterLast('.')
    return getBytes("${column}_sealed")?.let { cipher.open(entranceId, field, it) } ?: getString(column)
}

/**
 * Maintenance's personal values written in plaintext before the field cipher (PM-SEC-010, ADR-017 §2.3), sealed in place
 * by the one-off `DOMUVAI_SEAL_EXISTING=1` command — the one change each table lets through, once. A second run finds
 * none. A share agreement's basis of before is re-stored with its representatives' names sealed where its basis_hash
 * still verifies, and otherwise left and recorded in `maintenance.plaintext_left_log` (PM-SEC-004). A calendar task
 * raised before this that names its inspector or issuer is compliance's table: the migration recorded its id there.
 */
@Component
class MaintenanceFieldsToSeal(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : PlaintextToSeal {
    private val fields = listOf(
        REPRESENTATIVE_NAME, CONTRACTOR_OF_CONTRACT, INSPECTOR, CONTRACTOR_OF_QUOTE, CONTRACTOR_OF_COMPLETION,
        ORDER_DESCRIPTION, DEFECT_DESCRIPTION, VIOLATION_DESCRIPTION, VIOLATION_NOTE, REFUSAL_REASON, ESCALATION_NOTE, STAGE_NOTE, PASSPORT_ISSUER,
    )

    override val what = "maintenance (share agreement bases, ${fields.joinToString { it.qualified.removePrefix("maintenance.") }})"

    private class Plain(val row: String, val entranceId: UUID, val value: String)

    // Rule: PM-SEC-010
    @Transactional
    override fun sealExisting(): Int = fields.sumOf(::seal) + restoreBases()   // the rows first: a basis takes their bytes

    private class Agreement(val id: UUID, val entranceId: UUID, val basis: String, val hash: String)

    private class Named(val participant: UUID, val sealed: ByteArray, val vote: String)

    // Rule: PM-SEC-010
    private fun restoreBases(): Int = jdbc.query(
        "SELECT id, entrance_id, basis, basis_hash FROM maintenance.share_agreement WHERE basis_kind = 'JOINT_MEETING' AND basis_restored_at IS NULL ORDER BY id FOR UPDATE",
        { rs, _ -> Agreement(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getString(3), rs.getString(4)) },
    ).count(::restore)

    /**
     * [a]'s basis with each representative's name replaced by the row's sealed bytes, as a new one is stored — only if
     * the basis as it stands has the hash on record and each participant's representatives are found in it, so that
     * opening the tokens gives back what was hashed. A basis stored sealed already is left as it is; one that cannot be
     * verified is left and recorded, once.
     */
    // Rule: PM-SEC-010
    private fun restore(a: Agreement): Boolean {
        val seats = jdbc.query(
            "SELECT participant_entrance_id, name_sealed, COALESCE(vote, 'absent') FROM maintenance.joint_meeting_representative WHERE agreement_id = ? ORDER BY seq",
            { rs, _ -> Named(rs.getObject(1, UUID::class.java), rs.getBytes(2), rs.getString(3)) }, a.id,
        ).groupBy { it.participant }
        fun segment(reps: List<Named>, name: (Named) -> String) = reps.joinToString("", " [", "]") { "${name(it)}:${it.vote}" }
        val sealed: (Named) -> String = { "sealed:" + Base64.getEncoder().encodeToString(it.sealed) }
        if (seats.values.all { segment(it, sealed) in a.basis }) return false
        var basis = a.basis
        // a text already holding the token's mark cannot be told from a re-stored one, so the table would refuse it
        val verified = "[sealed:" !in a.basis && sha256(a.basis) == a.hash && seats.all { (participant, reps) ->
            val own = basis.indexOf("$participant ")
            val plain = segment(reps) { cipher.open(a.entranceId, REPRESENTATIVE_NAME, it.sealed) }
            val at = if (own < 0) -1 else basis.indexOf(plain, own)
            if (at >= 0) basis = basis.replaceRange(at, at + plain.length, segment(reps, sealed))
            at >= 0
        }
        // as the table asks: nothing outside the representatives' segments changes
        if (!verified || SEGMENTS.replace(basis, "") != SEGMENTS.replace(a.basis, "")) {
            jdbc.update(
                "INSERT INTO maintenance.plaintext_left_log (id, entrance_id, what, row_id, columns) VALUES (?, ?, 'maintenance.share_agreement', ?, ARRAY['basis']) ON CONFLICT (what, row_id) DO NOTHING",
                UUID.randomUUID(), a.entranceId, a.id,
            )
            return false
        }
        val updated = jdbc.update("UPDATE maintenance.share_agreement SET basis = ?, basis_restored_at = now() WHERE id = ? AND basis_restored_at IS NULL", basis, a.id)
        check(updated == 1) { "a share agreement of entrance ${a.entranceId} was not re-stored: the table let no change through; nothing is sealed" }
        return true
    }

    private val SEGMENTS = Regex(""" \[.*?](?=; |$)""", RegexOption.DOT_MATCHES_ALL)

    private fun sha256(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    /** Every row of [field]'s table still in plaintext, held locked and addressed by its own place in the table. */
    private fun seal(field: PersonalField): Int {
        val table = field.qualified.substringBeforeLast('.')
        val column = field.qualified.substringAfterLast('.')
        val plain = jdbc.query(
            "SELECT ctid::text, entrance_id, $column FROM $table WHERE $column IS NOT NULL ORDER BY 1 FOR UPDATE",
            { rs, _ -> Plain(rs.getString(1), rs.getObject(2, UUID::class.java), rs.getString(3)) },
        )
        plain.forEach {
            // sealed, and opened again before the plaintext is let go: a value that does not round-trip stops the command
            val sealed = cipher.seal(it.entranceId, field, it.value)
            check(cipher.open(it.entranceId, field, sealed) == it.value) { "a sealed ${field.qualified} of entrance ${it.entranceId} does not open to what was sealed; nothing is emptied" }
            val updated = jdbc.update("UPDATE $table SET $column = NULL, ${column}_sealed = ? WHERE ctid = ?::tid AND ${column}_sealed IS NULL", sealed, it.row)
            // a row nothing was changed for stops the command, and the transaction rolls every row back
            check(updated == 1) { "a row of $table of entrance ${it.entranceId} was not sealed: the table let no change through; nothing is sealed" }
        }
        return plain.size
    }
}
