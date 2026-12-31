package zues.app.rail

import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.core.JsonToken
import com.fasterxml.jackson.databind.DeserializationContext
import com.fasterxml.jackson.databind.JsonDeserializer
import com.fasterxml.jackson.databind.annotation.JsonDeserialize
import org.springframework.dao.DuplicateKeyException
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.MissingRequestHeaderException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import zues.app.policy.WhoIsAsking
import java.util.UUID

/** Integer euro cents only: a JSON number with a fraction or exponent is refused, never rounded (Rule: PM-FEE-016). */
class WholeCents : JsonDeserializer<Long>() {
    // Rule: PM-FEE-016
    override fun deserialize(p: JsonParser, ctxt: DeserializationContext): Long {
        if (p.currentToken != JsonToken.VALUE_NUMBER_INT) throw IllegalArgumentException("amountMinor is a whole number of euro cents (PM-FEE-016)")
        return p.longValue
    }
}

/** What a payer asks: an amount in integer euro cents. The destination is never asked — it is the entrance's fund account. */
data class InitiatePaymentRequest(@JsonDeserialize(using = WholeCents::class) val amountMinor: Long)

/**
 * A payment from one's own unit into the entrance's fund account, through the sandbox rail (ADR-007: no live provider until
 * counsel answers). The scope is the path's entrance (Rule: PM-PMC-007); who may is the policy's (Rule: PM-SEC-001, PM-SEC-002).
 * `Idempotency-Key` makes a retry safe: the same key returns the intent already recorded.
 */
@RestController
@RequestMapping("/api/rail/entrances/{entranceId}/units/{unitId}/payment-intents")
class PaymentIntentController(private val intents: PaymentIntents, private val access: PaymentIntentAccess, private val who: WhoIsAsking) {

    // Rule: PM-SEC-001, PM-SEC-002, PM-PMC-007, PM-FEE-016
    /** 201 when this request recorded the intent; 200 when its key already holds this very intent, of this asker. */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)   // the published status of a create; a replay answers 200 (REPLAYED in tools/build_openapi.py)
    fun initiate(
        @PathVariable entranceId: UUID,
        @PathVariable unitId: UUID,
        @RequestHeader("Idempotency-Key") idempotencyKey: String,
        @RequestBody request: InitiatePaymentRequest,
        signedIn: JwtAuthenticationToken?,
    ): ResponseEntity<IntentInitiated> {
        val payer = access.payer(entranceId, unitId, who.of(signedIn))
        val done = try {
            intents.initiate(entranceId, unitId, request.amountMinor, idempotencyKey, payer)
        } catch (e: DuplicateKeyException) {
            // a concurrent request with the key won the race: answer with its intent when it is this one, else 409
            Initiated(intents.replayed(entranceId, unitId, request.amountMinor, idempotencyKey, payer) ?: throw e, created = false)
        }
        return ResponseEntity.status(if (done.created) HttpStatus.CREATED else HttpStatus.OK).body(done.intent)
    }

    /** A fractional, missing or non-positive amount, a missing or blank key, a malformed id → 400; nothing is stored. */
    @ExceptionHandler(
        IllegalArgumentException::class, IntentRefused::class, HttpMessageNotReadableException::class,
        MissingRequestHeaderException::class, MethodArgumentTypeMismatchException::class,
    )
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: Exception): Map<String, String> = mapOf("error" to (e.message ?: "invalid payment intent"))

    /** Refused by the policy — a unit not one's own, or not in this entrance, answers the same (PM-SEC-002). */
    @ExceptionHandler(PaymentForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: PaymentForbidden): Map<String, String> = mapOf("error" to "not permitted", "rule" to e.ruleId)

    /** The key was already used for a different intent — found, or lost in a concurrent race. */
    @ExceptionHandler(IdempotencyKeyReused::class, DuplicateKeyException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onReused(e: RuntimeException): Map<String, String> = mapOf("error" to "Idempotency-Key was already used for a different payment intent")
}
