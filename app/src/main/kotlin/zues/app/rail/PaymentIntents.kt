package zues.app.rail

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import org.springframework.context.ApplicationEventPublisher
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.UnitEntrance
import zues.app.money.FundAccountService
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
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

/** An intent, and whether this request recorded it or found it recorded under its key; the api answers 201 either way. */
data class Initiated(val intent: IntentInitiated, val created: Boolean)

/** The policy refused: the rule that decided it is named. Nothing is stored and nothing is initiated. */
class PaymentForbidden(val ruleId: String) : RuntimeException("not permitted to initiate a payment for this unit ($ruleId)")

/** The key was already used in this entrance for a different intent. */
class IdempotencyKeyReused : RuntimeException("Idempotency-Key was already used for a different payment intent")

/** What initiating returns: the stored intent, with the destination's last four characters only. */
data class IntentInitiated(val intentId: UUID, val entranceId: UUID, val unitId: UUID, val amountMinor: Long, val destinationIbanLast4: String, val provider: String, val basisHash: String)

/**
 * Initiates a payment from a unit into its entrance's fund account (ADR-007). The destination is read through `money`'s
 * published [FundAccountService] — never its tables — and resolved, never taken from the caller. The intent is stored
 * append-only under row-level security, with its basis, and only then handed to the [RailProvider], which is the sandbox until
 * counsel answers. Who may initiate is decided before, by [PaymentIntentAccess]. A retry under the same key returns the
 * intent already recorded and initiates nothing.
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
    /** The intent itself, for the login [PaymentIntentAccess] allowed — reached only through it from the api. */
    @Transactional
    fun initiate(entranceId: UUID, unitId: UUID, amountMinor: Long, idempotencyKey: String, by: Login): Initiated {
        require(idempotencyKey.isNotBlank()) { "Idempotency-Key must not be blank" }
        replayed(entranceId, unitId, amountMinor, idempotencyKey, by)?.let { return Initiated(it, created = false) }
        val destination = Destination.resolve(entranceId, fundAccounts.list(entranceId))
        val intent = PaymentIntent.of(unitId, amountMinor, destination, units)
        val at = clock.instant()
        val basis = canonical(basisOf(intent))
        val hash = sha256(basis)
        jdbc.update(
            """INSERT INTO rail.payment_intent (id, entrance_id, unit_id, amount_minor, currency, fund_account_id, destination_iban_last4,
                 provider, initiated_at, basis, basis_hash, law_version, engine_version, initiated_by_issuer, initiated_by_subject, idempotency_key)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::json, ?, ?, ?, ?, ?, ?)""",
            intent.id, intent.entranceId, intent.unitId, intent.amountMinor, intent.currency, destination.fundAccountId, destination.ibanLast4,
            provider.name, Timestamp.from(at), basis, hash, CATALOGUE_VERSION, ENGINE_VERSION, by.issuer, by.subject, idempotencyKey,
        )
        provider.initiate(intent)   // recorded first, then handed on: nothing reaches a provider unrecorded
        events.publishEvent(PaymentInitiated(intent.entranceId, intent.id, intent.unitId, intent.amountMinor, intent.currency, destination.ibanLast4, at))
        return Initiated(IntentInitiated(intent.id, intent.entranceId, intent.unitId, intent.amountMinor, destination.ibanLast4, provider.name, hash), created = true)
    }

    // Rule: PM-SEC-002
    /**
     * The intent already recorded under [key] in the entrance, when it is this one: the same unit, amount and the same login
     * that initiated it. Anything else under the key — another person of the unit included — is [IdempotencyKeyReused],
     * never someone else's intent. Null when nothing is recorded under it. Its own transaction, so it also answers after a
     * concurrent insert under the key lost the race and rolled back.
     */
    @Transactional(readOnly = true)
    fun replayed(entranceId: UUID, unitId: UUID, amountMinor: Long, key: String, by: Login): IntentInitiated? {
        val kept = already(entranceId, key) ?: return null
        if (kept.second != by || kept.first.unitId != unitId || kept.first.amountMinor != amountMinor) throw IdempotencyKeyReused()
        return kept.first
    }

    private fun already(entranceId: UUID, key: String): Pair<IntentInitiated, Login>? = jdbc.query(
        """SELECT id, entrance_id, unit_id, amount_minor, destination_iban_last4, provider, basis_hash, initiated_by_issuer, initiated_by_subject
             FROM rail.payment_intent WHERE entrance_id = ? AND idempotency_key = ?""",
        { rs, _ ->
            IntentInitiated(
                rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getObject(3, UUID::class.java),
                rs.getLong(4), rs.getString(5), rs.getString(6), rs.getString(7),
            ) to Login(rs.getString(8), rs.getString(9))
        },
        entranceId, key,
    ).singleOrNull()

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

/**
 * Who may initiate a payment of a unit — the policy's (Action.INITIATE_PAYMENT): an owner, user or occupant of the unit, for
 * it alone; no line for any office, a firm's staff or the agent (PM-AI-008). Decided as at today in Sofia before anything is
 * said of the unit: a unit not in the entrance is decided on the entrance alone, where nobody may, so the asker learns
 * nothing of it. A sign-in is needed: the intent records who asked.
 */
@Component
class PaymentIntentAccess(private val policy: Policy, private val units: UnitEntrance, private val clock: Clock) {
    // Rule: PM-SEC-001, PM-SEC-002, PM-PMC-007
    fun payer(entranceId: UUID, unitId: UUID, who: Asking): Login {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        val resource = if (units.entranceOf(unitId) == entranceId) Resource.OfUnit(entranceId, unitId) else Resource.OfEntrance(entranceId)
        val decision = policy.decide(who, Action.INITIATE_PAYMENT, resource, today)
        val login = who.login
        if (!decision.allowed || login == null) throw PaymentForbidden(decision.ruleId)
        return login
    }
}
