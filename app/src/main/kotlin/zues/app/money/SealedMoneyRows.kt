package zues.app.money

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.PlaintextToSeal
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.LocalDate
import java.util.Optional
import java.util.UUID

/*
 * The one home of money's rows that hold a person's signature or free text a person can be named or described in
 * (PM-SEC-005, PM-SEC-010; ADR-017 §2.3): each such value is written only sealed under the key of the row's own entrance
 * and opened for a read. A row written before the cipher is read as it stands until the one-off command seals it.
 */
internal val SIGNATURE = PersonalField("money.fund_handover_signature.signature")
internal val EMERGENCY_JUSTIFICATION = PersonalField("money.fund_disbursement.emergency_justification")
internal val URGENT_REASON = PersonalField("money.fund_disbursement.urgent_reason")
internal val CANCEL_REASON = PersonalField("money.fund_disbursement.cancel_reason")
internal val NOTE_REASON = PersonalField("money.charge_note.reason")
internal val CORRECTION_REASON = PersonalField("money.monthly_report_correction.reason")

/** The value of [column]: opened from `<column>_sealed`, or as it stands where the row is not sealed yet. */
private fun ResultSet.opened(cipher: FieldCipher, entranceId: UUID, field: PersonalField, column: String): String? =
    getBytes("${column}_sealed")?.let { cipher.open(entranceId, field, it) } ?: getString(column)

private fun ResultSet.uuid(column: String): UUID? = getObject(column, UUID::class.java)
private fun ResultSet.day(column: String): LocalDate? = getObject(column, LocalDate::class.java)

/** `?, ?, …` — one per id. */
private fun marks(n: Int) = List(n) { "?" }.joinToString()

interface FundDisbursementRepository {
    fun insert(row: FundDisbursementRow): FundDisbursementRow
    /** The closing of a signed-off disbursement — paid out or cancelled; what was signed off is not written again. */
    fun update(row: FundDisbursementRow): FundDisbursementRow
    fun findById(id: UUID): Optional<FundDisbursementRow>
    fun findByEntranceId(entranceId: UUID): List<FundDisbursementRow>
    fun findAllById(ids: Iterable<UUID>): List<FundDisbursementRow>
}

@Component
class JdbcFundDisbursements(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : FundDisbursementRepository {
    // Rule: PM-SEC-010
    override fun insert(row: FundDisbursementRow): FundDisbursementRow {
        jdbc.update(
            """INSERT INTO money.fund_disbursement (id, entrance_id, fund_account_id, amount_minor, currency, purpose, decision_id,
                 passport_measure, emergency_justification_sealed, authorised_by, status, committed_on, urgent_reason_sealed)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            row.id, row.entranceId, row.fundAccountId, row.amountMinor, row.currency, row.purpose, row.decisionId, row.passportMeasure,
            row.emergencyJustification?.let { cipher.seal(row.entranceId, EMERGENCY_JUSTIFICATION, it) },
            row.authorisedBy, row.status, row.committedOn,
            row.urgentReason?.let { cipher.seal(row.entranceId, URGENT_REASON, it) },
        )
        return row
    }

    // Rule: PM-SEC-010
    override fun update(row: FundDisbursementRow): FundDisbursementRow {
        val updated = jdbc.update(
            """UPDATE money.fund_disbursement SET status = ?, paid_on = ?, paid_by = ?, cancelled_on = ?, cancelled_by = ?,
                 cancel_reason_sealed = ? WHERE id = ? AND entrance_id = ?""",
            row.status, row.paidOn, row.paidBy, row.cancelledOn, row.cancelledBy,
            row.cancelReason?.let { cipher.seal(row.entranceId, CANCEL_REASON, it) },
            row.id, row.entranceId,
        )
        check(updated == 1) { "disbursement ${row.id} was not closed" }
        return row
    }

    override fun findById(id: UUID): Optional<FundDisbursementRow> = Optional.ofNullable(read("id = ?", id).firstOrNull())

    override fun findByEntranceId(entranceId: UUID): List<FundDisbursementRow> = read("entrance_id = ?", entranceId)

    override fun findAllById(ids: Iterable<UUID>): List<FundDisbursementRow> =
        ids.toList().let { if (it.isEmpty()) emptyList() else read("id IN (${marks(it.size)})", *it.toTypedArray()) }

    // Rule: PM-SEC-010
    private fun read(where: String, vararg args: Any): List<FundDisbursementRow> = jdbc.query(
        "SELECT * FROM money.fund_disbursement WHERE $where",
        RowMapper { rs, _ ->
            val of = rs.uuid("entrance_id")!!
            FundDisbursementRow(
                rs.uuid("id")!!, of, rs.uuid("fund_account_id")!!, rs.getLong("amount_minor"), rs.getString("currency").trim(),
                rs.getString("purpose"), rs.getString("decision_id"), rs.getString("passport_measure"),
                rs.opened(cipher, of, EMERGENCY_JUSTIFICATION, "emergency_justification"), rs.uuid("authorised_by")!!, rs.getString("status"),
                rs.day("committed_on")!!, rs.day("paid_on"), rs.uuid("paid_by"), rs.day("cancelled_on"), rs.uuid("cancelled_by"),
                rs.opened(cipher, of, CANCEL_REASON, "cancel_reason"), rs.opened(cipher, of, URGENT_REASON, "urgent_reason"),
            )
        },
        *args,
    )
}

/** A signature is written once and read; never saved over or deleted. */
interface HandoverSignatureRepository {
    fun insert(row: HandoverSignatureRow): HandoverSignatureRow
    fun findByStatementId(statementId: UUID): List<HandoverSignatureRow>
}

@Component
class JdbcHandoverSignatures(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : HandoverSignatureRepository {
    // Rule: PM-SEC-010 — a signature artefact carries its signer's certificate
    override fun insert(row: HandoverSignatureRow): HandoverSignatureRow {
        jdbc.update(
            """INSERT INTO money.fund_handover_signature (id, statement_id, entrance_id, side, signer_party, signed_hash, provider,
                 signature_sealed, signed_at, recorded_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            row.id, row.statementId, row.entranceId, row.side, row.signerParty, row.signedHash, row.provider,
            cipher.seal(row.entranceId, SIGNATURE, row.signature), Timestamp.from(row.signedAt), Timestamp.from(row.recordedAt),
        )
        return row
    }

    // Rule: PM-SEC-010
    override fun findByStatementId(statementId: UUID): List<HandoverSignatureRow> = jdbc.query(
        "SELECT * FROM money.fund_handover_signature WHERE statement_id = ?",
        RowMapper { rs, _ ->
            val of = rs.uuid("entrance_id")!!
            HandoverSignatureRow(
                rs.uuid("id")!!, rs.uuid("statement_id")!!, of, rs.getString("side"), rs.uuid("signer_party")!!, rs.getString("signed_hash"),
                rs.getString("provider"), rs.opened(cipher, of, SIGNATURE, "signature")!!,
                rs.getTimestamp("signed_at").toInstant(), rs.getTimestamp("recorded_at").toInstant(),
            )
        },
        statementId,
    )
}

interface ChargeNoteRepository {
    fun insert(note: ChargeNoteRow): ChargeNoteRow
    fun findByEntranceIdAndIdempotencyKey(entranceId: UUID, idempotencyKey: String): ChargeNoteRow?
    fun findByChargeLineId(chargeLineId: UUID): List<ChargeNoteRow>
    fun findByUnitId(unitId: UUID): List<ChargeNoteRow>
    fun findAllById(ids: Iterable<UUID>): List<ChargeNoteRow>
}

@Component
class JdbcChargeNotes(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : ChargeNoteRepository {
    // Rule: PM-SEC-010
    override fun insert(note: ChargeNoteRow): ChargeNoteRow {
        jdbc.update(
            """INSERT INTO money.charge_note (id, entrance_id, charge_line_id, unit_id, kind, amount_minor, currency, value_date,
                 reason_sealed, basis, basis_hash, law_version, engine_version, idempotency_key, recorded_by)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS json), ?, ?, ?, ?, ?)""",
            note.id, note.entranceId, note.chargeLineId, note.unitId, note.kind, note.amountMinor, note.currency, note.valueDate,
            cipher.seal(note.entranceId, NOTE_REASON, note.reason), note.basis.json, note.basisHash, note.lawVersion,
            note.engineVersion, note.idempotencyKey, note.recordedBy,
        )
        return note
    }

    override fun findByEntranceIdAndIdempotencyKey(entranceId: UUID, idempotencyKey: String): ChargeNoteRow? =
        read("entrance_id = ? AND idempotency_key = ?", entranceId, idempotencyKey).firstOrNull()

    override fun findByChargeLineId(chargeLineId: UUID): List<ChargeNoteRow> = read("charge_line_id = ?", chargeLineId)

    override fun findByUnitId(unitId: UUID): List<ChargeNoteRow> = read("unit_id = ?", unitId)

    override fun findAllById(ids: Iterable<UUID>): List<ChargeNoteRow> =
        ids.toList().let { if (it.isEmpty()) emptyList() else read("id IN (${marks(it.size)})", *it.toTypedArray()) }

    // Rule: PM-SEC-010
    private fun read(where: String, vararg args: Any): List<ChargeNoteRow> = jdbc.query(
        "SELECT * FROM money.charge_note WHERE $where",
        RowMapper { rs, _ ->
            val of = rs.uuid("entrance_id")!!
            ChargeNoteRow(
                rs.uuid("id")!!, of, rs.uuid("charge_line_id")!!, rs.uuid("unit_id")!!, rs.getString("kind"), rs.getLong("amount_minor"),
                rs.getString("currency").trim(), rs.day("value_date")!!, rs.opened(cipher, of, NOTE_REASON, "reason")!!,
                JsonbValue(rs.getString("basis")), rs.getString("basis_hash"), rs.getString("law_version"), rs.getString("engine_version"),
                rs.getString("idempotency_key"), rs.uuid("recorded_by"),
            )
        },
        *args,
    )
}

interface MonthlyReportCorrectionRepository {
    fun insert(row: MonthlyReportCorrectionRow): MonthlyReportCorrectionRow
    fun findByReportIdOrderBySeq(reportId: UUID): List<MonthlyReportCorrectionRow>
}

@Component
class JdbcMonthlyReportCorrections(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : MonthlyReportCorrectionRepository {
    // Rule: PM-SEC-010 — `issued_at` is the database's own
    override fun insert(row: MonthlyReportCorrectionRow): MonthlyReportCorrectionRow {
        jdbc.update(
            """INSERT INTO money.monthly_report_correction (id, entrance_id, report_id, seq, supersedes_id, month, report, figures_hash,
                 reason_sealed, cited_journals, basis, basis_hash, law_version, engine_version, issued_on, issued_by)
               VALUES (?, ?, ?, ?, ?, ?, CAST(? AS json), ?, ?, CAST(? AS json), CAST(? AS json), ?, ?, ?, ?, ?)""",
            row.id, row.entranceId, row.reportId, row.seq, row.supersedesId, row.month, row.report.json, row.figuresHash,
            cipher.seal(row.entranceId, CORRECTION_REASON, row.reason), row.citedJournals.json, row.basis.json, row.basisHash,
            row.lawVersion, row.engineVersion, row.issuedOn, row.issuedBy,
        )
        return row
    }

    // Rule: PM-SEC-010
    override fun findByReportIdOrderBySeq(reportId: UUID): List<MonthlyReportCorrectionRow> = jdbc.query(
        "SELECT * FROM money.monthly_report_correction WHERE report_id = ? ORDER BY seq",
        RowMapper { rs, _ ->
            val of = rs.uuid("entrance_id")!!
            MonthlyReportCorrectionRow(
                rs.uuid("id")!!, of, rs.uuid("report_id")!!, rs.getInt("seq"), rs.uuid("supersedes_id")!!, rs.getString("month"),
                JsonbValue(rs.getString("report")), rs.getString("figures_hash"), rs.opened(cipher, of, CORRECTION_REASON, "reason")!!,
                JsonbValue(rs.getString("cited_journals")), JsonbValue(rs.getString("basis")), rs.getString("basis_hash"),
                rs.getString("law_version"), rs.getString("engine_version"), rs.day("issued_on")!!, rs.uuid("issued_by"),
                rs.getTimestamp("issued_at").toInstant(),
            )
        },
        reportId,
    )
}

/**
 * The signatures and reasons written in plaintext before the field cipher (PM-SEC-010, ADR-017 §2.3), sealed in place by
 * the one-off `DOMUVAI_SEAL_EXISTING=1` command: each under its own row's entrance, opened again to prove it, the
 * plaintext emptied. A second run finds nothing. No stored `basis` is rewritten: it is hashed as it was written.
 */
@Component
class MoneyFieldsToSeal(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : PlaintextToSeal {
    override val what = "money.fund_handover_signature, fund_disbursement, charge_note, monthly_report_correction"

    private class Plain(val id: UUID, val entranceId: UUID, val value: String)

    // Rule: PM-SEC-010
    @Transactional
    override fun sealExisting(): Int =
        listOf(SIGNATURE, EMERGENCY_JUSTIFICATION, URGENT_REASON, CANCEL_REASON, NOTE_REASON, CORRECTION_REASON).sumOf(::seal)

    // Rule: PM-SEC-010
    private fun seal(field: PersonalField): Int {
        val table = field.qualified.substringBeforeLast('.')
        val column = field.qualified.substringAfterLast('.')
        // no FOR UPDATE: the sealing is one operator's command, and the update below counts what it changed
        val plain = jdbc.query(
            "SELECT id, entrance_id, $column FROM $table WHERE $column IS NOT NULL ORDER BY id",
            RowMapper { rs, _ -> Plain(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getString(3)) },
        )
        plain.forEach { row ->
            val sealed = cipher.seal(row.entranceId, field, row.value)
            check(cipher.open(row.entranceId, field, sealed) == row.value) {
                "the sealed ${field.qualified} of row ${row.id} does not open to what was sealed; nothing is emptied"
            }
            val updated = jdbc.update(
                "UPDATE $table SET $column = NULL, ${column}_sealed = ? WHERE id = ? AND entrance_id = ? AND ${column}_sealed IS NULL",
                sealed, row.id, row.entranceId,
            )
            // a row nothing was changed for stops the command, and the transaction rolls every row back
            check(updated == 1) { "the ${field.qualified} of row ${row.id} was not sealed: the table let no change through; nothing is sealed" }
        }
        return plain.size
    }
}
