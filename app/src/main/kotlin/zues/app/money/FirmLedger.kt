package zues.app.money

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import zues.app.EntranceScope
import zues.app.identity_org.Deployment
import zues.app.identity_org.DeploymentFeature
import zues.app.identity_org.FirmInForce
import zues.app.policy.Asking
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.time.Clock
import java.time.LocalDate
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
 * bills. [vat] is always null — no VAT rate or tax treatment is applied: an accountant must confirm it first.
 */
data class FirmInvoiceView(
    val invoiceId: UUID,
    val firmId: UUID,
    val number: Long,
    val entranceId: UUID,
    val billedTo: BilledTo,
    val period: String,
    val description: String,
    val amountMinor: Long,
    val currency: String,
    val issuedOn: String,
    val vat: String? = null,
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
 */
// TODO(legal): PM-PMC-009 — the amount is as entered; no VAT rate or tax treatment (ЗДДС) is applied until an accountant confirms one.
@Service
class FirmLedger(
    private val jdbc: JdbcClient,
    private val firms: FirmInForce,
    private val deployment: Deployment,
    transactions: PlatformTransactionManager,
    private val clock: Clock,
) {
    private val tx = TransactionTemplate(transactions)

    // Rule: PM-PMC-009
    // Rule: PM-PMC-014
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
                        p.description != request.description || p.amountMinor != request.amountMinor
                    ) throw IdempotencyKeyReused("Idempotency-Key $idempotencyKey was used for a different invoice")
                    return@execute p
                }
                val mandate = firms.of(request.entranceId, today)?.takeIf { it.firmId == firmId }
                    ?: throw NotTheFirmsEntrance("firm $firmId holds no mandate in force in entrance ${request.entranceId} on $today: it invoices only an entrance it manages (PM-PMC-009)")
                val next = jdbc.sql("SELECT COALESCE(max(seq), 0) + 1 FROM money.firm_invoice WHERE firm_party_id = ?").param(firmId).query(Long::class.java).single()
                val id = UUID.randomUUID()
                val basis = BasisJson.canonical(
                    sortedMapOf(
                        "rule" to "PM-PMC-009", "firmId" to firmId.toString(), "series" to next, "mandateId" to mandate.mandateId.toString(),
                        "entranceId" to request.entranceId.toString(), "billedTo" to request.billedTo.name, "period" to request.period,
                        "description" to request.description, "amountMinor" to request.amountMinor, "issuedOn" to today.toString(),
                        "vat" to "not applied: an accountant must confirm (TODO(legal): PM-PMC-009)",
                    ),
                )
                jdbc.sql(
                    "INSERT INTO money.firm_invoice (id, firm_party_id, seq, billed_entrance_id, billed_to, mandate_id, period, description, amount_minor, " +
                        "issued_on, basis, basis_hash, law_version, engine_version, idempotency_key, by_issuer, by_subject) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS json), ?, ?, ?, ?, ?, ?)",
                ).params(
                    id, firmId, next, request.entranceId, request.billedTo.name, mandate.mandateId, request.period, request.description, request.amountMinor,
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

    private fun view(rs: java.sql.ResultSet, @Suppress("UNUSED_PARAMETER") n: Int) = FirmInvoiceView(
        rs.getObject("id", UUID::class.java), rs.getObject("firm_party_id", UUID::class.java), rs.getLong("seq"),
        rs.getObject("billed_entrance_id", UUID::class.java), BilledTo.valueOf(rs.getString("billed_to")), rs.getString("period"),
        rs.getString("description"), rs.getLong("amount_minor"), rs.getString("currency"), rs.getObject("issued_on", LocalDate::class.java).toString(),
    )

    companion object {
        const val RECEIVABLE = "FIRM_RECEIVABLE"
        const val REVENUE = "FIRM_MANAGEMENT_FEE_REVENUE"
        private val PERIOD = Regex("^[0-9]{4}-(0[1-9]|1[0-2])$")
        private const val SELECT =
            "SELECT id, firm_party_id, seq, billed_entrance_id, billed_to, period, description, amount_minor, currency, issued_on FROM money.firm_invoice"
    }
}
