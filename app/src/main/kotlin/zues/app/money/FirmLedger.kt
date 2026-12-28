package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import zues.app.EntranceKeyGone
import zues.app.EntranceScope
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.PlaintextToSeal
import zues.app.identity_org.Deployment
import zues.app.identity_org.DeploymentFeature
import zues.app.identity_org.FirmInForce
import zues.app.policy.Asking
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.time.Clock
import java.time.LocalDate
import java.util.Base64
import java.util.UUID

/** Whom the firm's management fee is invoiced to (Rule: PM-PMC-009): the condominium, or its association. */
enum class BilledTo { CONDOMINIUM, ASSOCIATION }

/** A management-fee invoice to issue: the entrance invoiced, to whom, for which month, what for, and how much. */
data class IssueFirmInvoiceRequest(
    val entranceId: UUID,
    val billedTo: BilledTo,
    val period: String,
    val description: String,
    val amountMinor: Long,
)

/**
 * An invoice of the firm's own series (Rule: PM-PMC-009): its number in the firm's series, gapless from 1, and what it
 * bills. [description] is null, and [descriptionWithheld] true, only where the billed entrance's key is gone
 * (PM-SEC-010): the number, amount and date stand. [vat] is always null — no VAT rate or tax treatment is applied: an accountant must confirm it first.
 */
data class FirmInvoiceView(
    val invoiceId: UUID,
    val firmId: UUID,
    val number: Long,
    val entranceId: UUID,
    val billedTo: BilledTo,
    val period: String,
    val description: String?,
    val amountMinor: Long,
    val currency: String,
    val issuedOn: String,
    val vat: String? = null,
    val descriptionWithheld: Boolean = false,
)

/** The entrance invoiced is not managed by the firm on the day of issue → 409: a firm invoices only an entrance it manages. */
class NotTheFirmsEntrance(message: String) : RuntimeException(message)

/**
 * The firm's own revenue ledger (Rule: PM-PMC-009) — distinct from every entrance's fund, in PROFESSIONAL deployments
 * only (PM-PMC-014). A management-fee invoice takes the next number of the firm's own series and posts one balanced
 * journal in the firm's ledger — debit FIRM_RECEIVABLE, credit FIRM_MANAGEMENT_FEE_REVENUE — and nothing to any
 * entrance's journal: no transfer joins the two (PM-PMC-008), and payment is not built (ADR-007). Its rows are the
 * firm's, not an entrance's: read and written only in a named SYSTEM scope, after the policy has allowed the asker on
 * the deployment ([MoneyAccess.firmLedger]); an entrance's scope reads none of them.
 *
 * An invoice's description is free text that may name a person (PM-SEC-010, ADR-017 §2.3): it is stored only sealed
 * under the billed entrance's key, in its column and in the row's hashed basis (`descriptionSealed`), and opened for a read.
 */
// TODO(legal): PM-PMC-009 — the amount is as entered; no VAT rate or tax treatment (ЗДДС) is applied until an accountant confirms one.
@Service
class FirmLedger(
    private val jdbc: JdbcClient,
    private val firms: FirmInForce,
    private val deployment: Deployment,
    private val cipher: FieldCipher,
    transactions: PlatformTransactionManager,
    private val clock: Clock,
) {
    private val tx = TransactionTemplate(transactions)

    // Rule: PM-PMC-009
    // Rule: PM-PMC-014
    // Rule: PM-SEC-010
    fun issue(firmId: UUID, idempotencyKey: String, request: IssueFirmInvoiceRequest, by: Asking?): FirmInvoiceView {
        deployment.require(DeploymentFeature.PROFESSIONAL_MANAGER, "the firm's own ledger and its invoices")
        require(idempotencyKey.isNotBlank()) { "an Idempotency-Key is required" }
        require(request.amountMinor > 0) { "an invoice is for a positive amount" }
        require(request.description.isNotBlank()) { "an invoice states what it is for" }
        require(PERIOD.matches(request.period)) { "the period is a month, yyyy-MM" }
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        return EntranceScope.within(EntranceScope.System("the firm's own ledger, firm $firmId (PM-PMC-009)")) {
            tx.execute {
                // One issue at a time per firm: the series takes its next number under this lock, and the table refuses a gap.
                jdbc.sql("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?, 0))").param("firm-invoice:$firmId").query().singleValue()
                prior(firmId, idempotencyKey)?.let { p ->
                    if (p.entranceId != request.entranceId || p.billedTo != request.billedTo || p.period != request.period ||
                        (!p.descriptionWithheld && p.description != request.description) || p.amountMinor != request.amountMinor
                    ) throw IdempotencyKeyReused("Idempotency-Key $idempotencyKey was used for a different invoice")
                    return@execute p
                }
                val mandate = firms.of(request.entranceId, today)?.takeIf { it.firmId == firmId }
                    ?: throw NotTheFirmsEntrance("firm $firmId holds no mandate in force in entrance ${request.entranceId} on $today: it invoices only an entrance it manages (PM-PMC-009)")
                val next = jdbc.sql("SELECT COALESCE(max(seq), 0) + 1 FROM money.firm_invoice WHERE firm_party_id = ?").param(firmId).query(Long::class.java).single()
                val id = UUID.randomUUID()
                val sealed = cipher.seal(request.entranceId, FIRM_DESCRIPTION, request.description)
                val basis = BasisJson.canonical(
                    sortedMapOf(
                        "rule" to "PM-PMC-009", "firmId" to firmId.toString(), "series" to next, "mandateId" to mandate.mandateId.toString(),
                        "entranceId" to request.entranceId.toString(), "billedTo" to request.billedTo.name, "period" to request.period,
                        "descriptionSealed" to Base64.getEncoder().encodeToString(sealed), "amountMinor" to request.amountMinor, "issuedOn" to today.toString(),
                        "vat" to "not applied: an accountant must confirm (TODO(legal): PM-PMC-009)",
                    ),
                )
                jdbc.sql(
                    "INSERT INTO money.firm_invoice (id, firm_party_id, seq, billed_entrance_id, billed_to, mandate_id, period, description_sealed, amount_minor, " +
                        "issued_on, basis, basis_hash, law_version, engine_version, idempotency_key, by_issuer, by_subject) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS json), ?, ?, ?, ?, ?, ?)",
                ).params(
                    id, firmId, next, request.entranceId, request.billedTo.name, mandate.mandateId, request.period, sealed, request.amountMinor,
                    today, basis, BasisJson.hash(basis), CATALOGUE_VERSION, ENGINE_VERSION, idempotencyKey, by?.login?.issuer, by?.login?.subject,
                ).update()
                for ((account, amount) in listOf(RECEIVABLE to request.amountMinor, REVENUE to -request.amountMinor)) {
                    jdbc.sql("INSERT INTO money.firm_posting (id, firm_party_id, journal_id, account, amount_minor, value_date) VALUES (?, ?, ?, ?, ?, ?)")
                        .params(UUID.randomUUID(), firmId, id, account, amount, today).update()
                }
                FirmInvoiceView(id, firmId, next, request.entranceId, request.billedTo, request.period, request.description, request.amountMinor, "EUR", today.toString())
            }!!
        }
    }

    /** The firm's series, in order of its numbers (Rule: PM-PMC-009). Empty in a self-managed deployment, which has no firm. */
    // Rule: PM-PMC-009
    fun series(firmId: UUID): List<FirmInvoiceView> {
        if (!deployment.has(DeploymentFeature.PROFESSIONAL_MANAGER)) return emptyList()
        return EntranceScope.within(EntranceScope.System("the firm's own ledger, firm $firmId (PM-PMC-009)")) {
            jdbc.sql("$SELECT WHERE firm_party_id = ? ORDER BY seq").param(firmId).query(::view).list()
        }
    }

    private fun prior(firmId: UUID, key: String): FirmInvoiceView? =
        jdbc.sql("$SELECT WHERE firm_party_id = ? AND idempotency_key = ?").params(firmId, key).query(::view).optional().orElse(null)

    // Rule: PM-PMC-009 — one entrance's shredded key never takes the rest of the firm's series with it
    // Rule: PM-SEC-010 — a row written before the cipher is read as it stands until the one-off command seals it
    private fun view(rs: java.sql.ResultSet, @Suppress("UNUSED_PARAMETER") n: Int): FirmInvoiceView {
        val entrance = rs.getObject("billed_entrance_id", UUID::class.java)
        var withheld = false
        // only a key that is gone withholds the words; a changed or misplaced value still fails the read
        val description = rs.getBytes("description_sealed")?.let {
            try { cipher.open(entrance, FIRM_DESCRIPTION, it) } catch (e: EntranceKeyGone) { withheld = true; null }
        } ?: rs.getString("description")
        return FirmInvoiceView(
            rs.getObject("id", UUID::class.java), rs.getObject("firm_party_id", UUID::class.java), rs.getLong("seq"),
            entrance, BilledTo.valueOf(rs.getString("billed_to")), rs.getString("period"),
            description, rs.getLong("amount_minor"), rs.getString("currency"), rs.getObject("issued_on", LocalDate::class.java).toString(),
            descriptionWithheld = withheld,
        )
    }

    companion object {
        const val RECEIVABLE = "FIRM_RECEIVABLE"
        const val REVENUE = "FIRM_MANAGEMENT_FEE_REVENUE"
        private val PERIOD = Regex("^[0-9]{4}-(0[1-9]|1[0-2])$")
        private const val SELECT =
            "SELECT id, firm_party_id, seq, billed_entrance_id, billed_to, period, description, description_sealed, amount_minor, currency, issued_on FROM money.firm_invoice"
    }
}

/** What a management-fee invoice is for: free text that may name a person (PM-SEC-005, PM-SEC-010; ADR-017 §2.3). */
internal val FIRM_DESCRIPTION = PersonalField("money.firm_invoice.description")

/**
 * The descriptions of the firm's invoices written in plaintext before the field cipher (PM-SEC-010, ADR-017 §2.3),
 * sealed in place by the one-off `DOMUVAI_SEAL_EXISTING=1` command, each under the billed entrance's key. The row's
 * basis carries the description too: it is re-stored with the value sealed (`descriptionSealed`) only where its
 * `basis_hash` can still be verified — opening the value and putting it back under `description` gives, canonically, the
 * text that was hashed. `basis_hash` is not rewritten. A basis that cannot be verified so is left as written, its row
 * recorded in the append-only `money.plaintext_left_log`. A second run finds nothing.
 */
@Component
class FirmDescriptionsToSeal(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : PlaintextToSeal {
    override val what = "money.firm_invoice"

    private val mapper = ObjectMapper()

    private class Plain(val id: UUID, val entranceId: UUID, val description: String, val basis: String, val basisHash: String)

    // Rule: PM-SEC-010
    @Transactional
    override fun sealExisting(): Int {
        val plain = jdbc.query(
            "SELECT id, billed_entrance_id, description, basis::text, basis_hash FROM money.firm_invoice WHERE description IS NOT NULL ORDER BY id",
            RowMapper { rs, _ -> Plain(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getString(3), rs.getString(4), rs.getString(5)) },
        )
        plain.forEach(::seal)
        return plain.size
    }

    // Rule: PM-SEC-010
    private fun seal(row: Plain) {
        val sealed = cipher.seal(row.entranceId, FIRM_DESCRIPTION, row.description)
        check(cipher.open(row.entranceId, FIRM_DESCRIPTION, sealed) == row.description) {
            "the sealed ${FIRM_DESCRIPTION.qualified} of row ${row.id} does not open to what was sealed; nothing is emptied"
        }
        val basis = resealed(row, sealed)
        val updated = jdbc.update(
            "UPDATE money.firm_invoice SET description = NULL, description_sealed = ?, basis = CAST(? AS json) " +
                "WHERE id = ? AND billed_entrance_id = ? AND description_sealed IS NULL",
            sealed, basis ?: row.basis, row.id, row.entranceId,
        )
        // a row nothing was changed for stops the command, and the transaction rolls every row back
        check(updated == 1) { "the ${FIRM_DESCRIPTION.qualified} of row ${row.id} was not sealed: the table let no change through; nothing is sealed" }
        if (basis == null) {
            jdbc.update(
                "INSERT INTO money.plaintext_left_log (id, billed_entrance_id, what, row_id) VALUES (?, ?, 'money.firm_invoice.basis', ?)",
                UUID.randomUUID(), row.entranceId, row.id,
            )
        }
    }

    /** [row]'s basis with its description sealed, or null where its hash could not be verified from that. */
    // Rule: PM-SEC-010
    private fun resealed(row: Plain, sealed: ByteArray): String? {
        val written = fields(row.basis)
        if (written["description"] != row.description || BasisJson.hash(row.basis) != row.basisHash) return null
        val stored = BasisJson.canonical((written - "description" + ("descriptionSealed" to Base64.getEncoder().encodeToString(sealed))).toSortedMap())
        val back = fields(stored)
        val opened = cipher.open(row.entranceId, FIRM_DESCRIPTION, Base64.getDecoder().decode(back["descriptionSealed"] as String))
        val hashed = BasisJson.canonical((back - "descriptionSealed" + ("description" to opened)).toSortedMap())
        return stored.takeIf { BasisJson.hash(hashed) == row.basisHash }
    }

    private fun fields(json: String): Map<String, Any?> =
        mapper.readValue(json, LinkedHashMap::class.java).entries.associate { (k, v) -> k as String to v }
}
