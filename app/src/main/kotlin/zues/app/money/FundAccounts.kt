package zues.app.money

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.PlaintextToSeal
import java.util.UUID

/** The name a fund account is held in is personal data (PM-SEC-005, PM-SEC-010; ADR-017 §2.3), whoever the holder is. */
internal val HOLDER_NAME = PersonalField("money.fund_account.holder_name")

/**
 * The one home of the fund-account rows: the holder's name is written only sealed under the key of the account's own
 * entrance and opened for a read (Rule: PM-SEC-010). Nothing looks an account up by the name, so it has no blind index.
 */
interface FundAccountRepository {
    fun insert(account: FundAccountRow): FundAccountRow
    fun findByEntranceId(entranceId: UUID): List<FundAccountRow>
    fun existsByIban(iban: String): Boolean
    fun existsByEntranceIdAndPurpose(entranceId: UUID, purpose: String): Boolean
}

@Component
class JdbcFundAccountRepository(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : FundAccountRepository {
    // Rule: PM-SEC-010 — the holder's name sealed under the account's entrance's key
    override fun insert(account: FundAccountRow): FundAccountRow {
        jdbc.update(
            """INSERT INTO money.fund_account (id, entrance_id, iban, purpose, holder_name_sealed, holder_kind, holder_party, mandate_id)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?)""",
            account.id, account.entranceId, account.iban, account.purpose,
            cipher.seal(account.entranceId, HOLDER_NAME, account.holderName), account.holderKind, account.holderParty, account.mandateId,
        )
        return account
    }

    // Rule: PM-SEC-010 — opened under the row's own entrance; a row not yet sealed is read as it stands
    override fun findByEntranceId(entranceId: UUID): List<FundAccountRow> = jdbc.query(
        """SELECT id, entrance_id, iban, purpose, holder_name, holder_name_sealed, holder_kind, holder_party, mandate_id
             FROM money.fund_account WHERE entrance_id = ?""",
        RowMapper { rs, _ ->
            val of = rs.getObject(2, UUID::class.java)
            val sealed = rs.getBytes(6)
            FundAccountRow(
                rs.getObject(1, UUID::class.java), of, rs.getString(3), rs.getString(4),
                sealed?.let { cipher.open(of, HOLDER_NAME, it) } ?: rs.getString(5),
                rs.getString(7), rs.getObject(8, UUID::class.java), rs.getObject(9, UUID::class.java),
            )
        },
        entranceId,
    )

    override fun existsByIban(iban: String): Boolean =
        jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM money.fund_account WHERE iban = ?)", Boolean::class.java, iban)!!

    override fun existsByEntranceIdAndPurpose(entranceId: UUID, purpose: String): Boolean = jdbc.queryForObject(
        "SELECT EXISTS (SELECT 1 FROM money.fund_account WHERE entrance_id = ? AND purpose = ?)", Boolean::class.java, entranceId, purpose,
    )!!
}

/**
 * The holders' names written in plaintext before the field cipher (PM-SEC-010, ADR-017 §2.3), sealed in place by the
 * one-off `DOMUVAI_SEAL_EXISTING=1` command: each under the key of the account's own entrance, opened again to prove it,
 * and the plaintext emptied. A second run finds no row to seal.
 */
@Component
class FundHolderToSeal(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : PlaintextToSeal {
    override val what = "money.fund_account (holder_name)"

    private class Plain(val id: UUID, val entranceId: UUID, val holderName: String)

    // Rule: PM-SEC-010
    @Transactional
    override fun sealExisting(): Int {
        val plain = jdbc.query(
            "SELECT id, entrance_id, holder_name FROM money.fund_account WHERE holder_name IS NOT NULL ORDER BY id FOR UPDATE",
            RowMapper { rs, _ -> Plain(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getString(3)) },
        )
        plain.forEach { row ->
            val sealed = cipher.seal(row.entranceId, HOLDER_NAME, row.holderName)
            check(cipher.open(row.entranceId, HOLDER_NAME, sealed) == row.holderName) {
                "the sealed holder of fund account ${row.id} does not open to what was sealed; nothing is emptied"
            }
            val updated = jdbc.update(
                """UPDATE money.fund_account SET holder_name = NULL, holder_name_sealed = ?
                    WHERE id = ? AND entrance_id = ? AND holder_name_sealed IS NULL""",
                sealed, row.id, row.entranceId,
            )
            // a row nothing was changed for stops the command, and the transaction rolls every row back
            check(updated == 1) { "the holder of fund account ${row.id} was not sealed: the table let no change through; nothing is sealed" }
        }
        return plain.size
    }
}
