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
 * Issues a credit or debit note against an issued charge (Rule: PM-FEE-015) — by whoever records a payment: the manager
 * and the board, who keep the entrance's accounts (Rule: PM-SEC-001, KEEP_ACCOUNTS). The sign-in's party is stored as
 * who issued it. The `Idempotency-Key` makes a retry safe, as for a payment.
 */
@RestController
@RequestMapping("/api/money/entrances/{entranceId}/charge-notes")
class ChargeNoteController(private val notes: ChargeNoteService, private val access: MoneyAccess, private val who: WhoAsks) {

    // Rule: PM-FEE-015
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun issue(
        @PathVariable entranceId: UUID,
        @RequestHeader("Idempotency-Key") idempotencyKey: String,
        @RequestBody request: IssueChargeNoteRequest,
        signedIn: JwtAuthenticationToken?,
    ): ChargeNoteView {
        val asking = who.of(signedIn)
        val keeper = access.keeper(entranceId, asking)
        return notes.issue(entranceId, idempotencyKey, request, keeper, access.actor(asking))
    }

    /** A non-positive amount, no reason, a malformed date, or one after today or before the charge → 400. */
    @ExceptionHandler(IllegalArgumentException::class, DateTimeParseException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: RuntimeException): Map<String, String> = mapOf("error" to (e.message ?: "invalid note"))

    /** A charge line that is not the entrance's → 404. */
    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** A debit note on a professional deployment's entrance whose fee sheet has not reproduced (ADR-012 §7). */
    // Rule: PM-FEE-014
    @ExceptionHandler(NotReproducedYet::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onNotReproduced(e: NotReproducedYet): Map<String, String> = mapOf("error" to e.message!!)

    /** A credit note past what stands of the charge, a note on a run not yet issued, or an Idempotency-Key already used for a different note → 409. */
    @ExceptionHandler(CreditNoteExceedsCharge::class, IdempotencyKeyReused::class, DuplicateKeyException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: RuntimeException): Map<String, String> =
        mapOf("error" to (if (e is DuplicateKeyException) "Idempotency-Key was already used for a different note" else e.message ?: "conflict"))
}
