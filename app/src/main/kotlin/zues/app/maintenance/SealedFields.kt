package zues.app.maintenance

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.PlaintextToSeal
import java.sql.ResultSet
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
 * none. Left as they were: a share agreement's basis recorded before this names its representatives (hashed and
 * append-only, PM-SEC-004), and a calendar task raised before this names its inspector or issuer (compliance's table).
 */
@Component
class MaintenanceFieldsToSeal(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : PlaintextToSeal {
    private val fields = listOf(
        REPRESENTATIVE_NAME, CONTRACTOR_OF_CONTRACT, INSPECTOR, CONTRACTOR_OF_QUOTE, CONTRACTOR_OF_COMPLETION,
        DEFECT_DESCRIPTION, VIOLATION_DESCRIPTION, VIOLATION_NOTE, REFUSAL_REASON, ESCALATION_NOTE, STAGE_NOTE, PASSPORT_ISSUER,
    )

    override val what = "maintenance (${fields.joinToString { it.qualified.removePrefix("maintenance.") }})"

    private class Plain(val row: String, val entranceId: UUID, val value: String)

    // Rule: PM-SEC-010
    @Transactional
    override fun sealExisting(): Int = fields.sumOf(::seal)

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
