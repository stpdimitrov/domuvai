package zues.app.money

import org.springframework.dao.DuplicateKeyException
import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.NotInThisDeployment
import zues.app.identity_org.WhoAsks
import java.util.UUID

/**
 * The firm's own revenue ledger and invoice series (Rule: PM-PMC-009), on the firm's path — never an entrance's, so a
 * request here names no entrance and its scope reads no entrance's rows. Kept by the deployment's administrator; a
 * self-managed deployment has no firm and refuses the issue (PM-PMC-014). The `Idempotency-Key` makes a retry safe.
 */
@RestController
@RequestMapping("/api/money/firms/{firmId}/invoices")
class FirmLedgerController(private val ledger: FirmLedger, private val access: MoneyAccess, private val who: WhoAsks) {

    // Rule: PM-PMC-009
    // Rule: PM-PMC-014
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun issue(
        @PathVariable firmId: UUID,
        @RequestHeader("Idempotency-Key") idempotencyKey: String,
        @RequestBody request: IssueFirmInvoiceRequest,
        signedIn: JwtAuthenticationToken?,
    ): FirmInvoiceView = ledger.issue(firmId, idempotencyKey, request, access.firmLedger(who.of(signedIn)))

    // Rule: PM-PMC-009
    @GetMapping
    fun series(@PathVariable firmId: UUID, signedIn: JwtAuthenticationToken?): List<FirmInvoiceView> {
        access.firmLedger(who.of(signedIn))
        return ledger.series(firmId)
    }

    /** A non-positive amount, no description, a period that is not a month → 400. */
    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid invoice"))

    /** A self-managed deployment has no firm and no invoicing → 409, as for every commercial feature. */
    // Rule: PM-PMC-014
    @ExceptionHandler(NotInThisDeployment::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onNotInThisDeployment(e: NotInThisDeployment): Map<String, String> = mapOf("error" to (e.message ?: "not in this deployment"), "rule" to "PM-PMC-014")

    /** An entrance the firm does not manage that day, or an Idempotency-Key already used for a different invoice → 409. */
    @ExceptionHandler(NotTheFirmsEntrance::class, IdempotencyKeyReused::class, DuplicateKeyException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: RuntimeException): Map<String, String> = mapOf("error" to (e.message ?: "conflict"))
}
