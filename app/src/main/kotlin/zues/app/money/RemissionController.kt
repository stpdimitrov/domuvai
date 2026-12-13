package zues.app.money

import org.springframework.dao.DuplicateKeyException
import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.WhoAsks
import java.time.format.DateTimeParseException
import java.util.UUID

/**
 * Records a remission the general assembly decided (Rule: PM-DEBT-010) — by whoever records a payment: the manager and
 * the board, who keep the entrance's accounts (Rule: PM-SEC-001, KEEP_ACCOUNTS). The sign-in's party is stored as who
 * recorded it. The `Idempotency-Key` makes a retry safe, as for a payment.
 */
@RestController
@RequestMapping("/api/money/entrances/{entranceId}/remissions")
class RemissionController(private val remissions: RemissionService, private val access: MoneyAccess, private val who: WhoAsks) {

    // Rule: PM-DEBT-010
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun record(
        @PathVariable entranceId: UUID,
        @RequestHeader("Idempotency-Key") idempotencyKey: String,
        @RequestBody request: RecordRemissionRequest,
        signedIn: JwtAuthenticationToken?,
    ): RemissionView {
        val asking = who.of(signedIn)
        val keeper = access.keeper(entranceId, asking)
        return remissions.record(entranceId, idempotencyKey, request, keeper, access.actor(asking))
    }

    /**
     * A non-positive amount, a malformed or future date, no passed GA decision of the entrance cited, or one whose
     * remission mark is missing or does not name the unit → 400.
     */
    @ExceptionHandler(IllegalArgumentException::class, DateTimeParseException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: RuntimeException): Map<String, String> = mapOf("error" to (e.message ?: "invalid remission"))

    /** A unit that is not in the entrance → 404. */
    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** More than the unit owes, past the ceiling its decision voted, or an Idempotency-Key already used for a different remission → 409. */
    @ExceptionHandler(RemissionExceedsDebt::class, RemissionOverCeiling::class, IdempotencyKeyReused::class, DuplicateKeyException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: RuntimeException): Map<String, String> =
        mapOf("error" to (if (e is DuplicateKeyException) "Idempotency-Key was already used for a different remission" else e.message ?: "conflict"))
}
