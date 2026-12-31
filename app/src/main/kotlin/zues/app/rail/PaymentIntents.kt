package zues.app.rail

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import org.springframework.context.ApplicationEventPublisher
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.UnitEntrance
import zues.app.money.FundAccountService
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.util.UUID

/** An intent was handed to the provider (docs/events/PaymentInitiated.schema.json). Amount in integer euro cents. */
data class PaymentInitiated(
    val entranceId: UUID,
    val intentId: UUID,
    val unitId: UUID,
    val amountMinor: Long,
    val currency: String,
    val destinationIbanLast4: String,
    val initiatedAt: Instant,
)

/** What initiating returns: the stored intent, with the destination's last four characters only. */
data class IntentInitiated(val intentId: UUID, val entranceId: UUID, val unitId: UUID, val amountMinor: Long, val destinationIbanLast4: String, val provider: String, val basisHash: String)

/**
 * Initiates a payment from a unit into its entrance's fund account (ADR-007). The destination is read through `money`'s
 * published [FundAccountService] — never its tables — and resolved, never taken from the caller. The intent is stored
 * append-only under row-level security, with its basis, and only then handed to the [RailProvider], which is the sandbox until
 * counsel answers. No endpoint calls this in RAIL-1, so no credential to it exists for anyone, the agent included.
 */
@Service
class PaymentIntents(
    private val fundAccounts: FundAccountService,
    private val units: UnitEntrance,
    private val provider: RailProvider,
    private val jdbc: JdbcTemplate,
    private val events: ApplicationEventPublisher,
    private val clock: Clock,
) {
    // Rule: PM-FUND-004, PM-FUND-005, PM-PMC-008, PM-FEE-016
    @Transactional
    fun initiate(entranceId: UUID, unitId: UUID, amountMinor: Long): IntentInitiated {
        val destination = Destination.resolve(entranceId, fundAccounts.list(entranceId))
        val intent = PaymentIntent.of(unitId, amountMinor, destination, units)
        val at = clock.instant()
        val basis = canonical(basisOf(intent))
        val hash = sha256(basis)
        jdbc.update(
            """INSERT INTO rail.payment_intent (id, entrance_id, unit_id, amount_minor, currency, fund_account_id, destination_iban_last4,
                 provider, initiated_at, basis, basis_hash, law_version, engine_version)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::json, ?, ?, ?)""",
            intent.id, intent.entranceId, intent.unitId, intent.amountMinor, intent.currency, destination.fundAccountId, destination.ibanLast4,
            provider.name, Timestamp.from(at), basis, hash, CATALOGUE_VERSION, ENGINE_VERSION,
        )
        provider.initiate(intent)   // recorded first, then handed on: nothing reaches a provider unrecorded
        events.publishEvent(PaymentInitiated(intent.entranceId, intent.id, intent.unitId, intent.amountMinor, intent.currency, destination.ibanLast4, at))
        return IntentInitiated(intent.id, intent.entranceId, intent.unitId, intent.amountMinor, destination.ibanLast4, provider.name, hash)
    }

    companion object {
        private val mapper = ObjectMapper().configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)

        /** What the intent was decided on: no name and no full IBAN — those stay in `money`. */
        fun basisOf(intent: PaymentIntent): Map<String, Any?> = mapOf(
            "rules" to listOf("PM-FUND-004", "PM-FUND-005", "PM-PMC-008", "PM-FEE-016"),
            "adr" to "ADR-007",
            "entranceId" to intent.entranceId.toString(),
            "unitId" to intent.unitId.toString(),
            "amountMinor" to intent.amountMinor,
            "currency" to intent.currency,
            "fundAccountId" to intent.destination.fundAccountId.toString(),
            "holderKind" to intent.destination.holderKind,
            "mandateId" to intent.destination.mandateId?.toString(),
        )

        fun canonical(basis: Map<String, Any?>): String = mapper.writeValueAsString(basis)

        fun sha256(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
