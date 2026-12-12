package zues.app.assembly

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
import zues.app.identity_org.WhoAsks
import java.util.UUID

/**
 * The execution of a passed expulsion (PM-DEBT-005): the written warning, then the court filing with it attached —
 * recorded by whoever runs the decision's assembly, read by anyone holding a role in the entrance.
 */
@RestController
@RequestMapping("/api/assembly/entrances/{entranceId}/decisions/{decisionId}/expulsion")
class ExpulsionController(private val expulsions: Expulsions, private val who: WhoAsks) {

    // Rule: PM-DEBT-005
    // Rule: PM-SEC-001
    @GetMapping
    fun read(@PathVariable entranceId: UUID, @PathVariable decisionId: UUID, signedIn: JwtAuthenticationToken?): ExpulsionView =
        expulsions.of(who.of(signedIn), entranceId, decisionId)

    // Rule: PM-DEBT-005
    // Rule: PM-SEC-001
    // Rule: PM-SYS-014
    @PostMapping("/warning")
    @ResponseStatus(HttpStatus.CREATED)
    fun warn(
        @PathVariable entranceId: UUID, @PathVariable decisionId: UUID, @RequestBody request: RecordExpulsionWarning,
        @RequestHeader("Idempotency-Key") idempotencyKey: String, signedIn: JwtAuthenticationToken?,
    ): ExpulsionWarningView = expulsions.warn(who.of(signedIn), entranceId, decisionId, idempotencyKey, request)

    // Rule: PM-DEBT-005
    // Rule: PM-SEC-001
    // Rule: PM-SYS-014
    @PostMapping("/filing")
    @ResponseStatus(HttpStatus.CREATED)
    fun file(
        @PathVariable entranceId: UUID, @PathVariable decisionId: UUID, @RequestBody request: RecordExpulsionFiling,
        @RequestHeader("Idempotency-Key") idempotencyKey: String, signedIn: JwtAuthenticationToken?,
    ): ExpulsionFilingView = expulsions.file(who.of(signedIn), entranceId, decisionId, idempotencyKey, request)

    @ExceptionHandler(ActRefused::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onRefused(e: ActRefused): Map<String, String> = mapOf("error" to (e.message ?: "not allowed"), "rule" to e.ruleId)

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** Not a passed expulsion, a filing before the warning, an act recorded twice or dated after today (PM-DEBT-005). */
    @ExceptionHandler(ExpulsionOutOfOrder::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onOutOfOrder(e: ExpulsionOutOfOrder): Map<String, String> = mapOf("error" to (e.message ?: "conflict"), "rule" to "PM-DEBT-005")

    /** A key reused for another request (PM-SYS-014). */
    @ExceptionHandler(IdempotencyKeyReused::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onReused(e: IdempotencyKeyReused): Map<String, String> = mapOf("error" to (e.message ?: "conflict"))

    /** A blank Idempotency-Key, a warning with no stored document, a filing with no court or case reference → 400. */
    @ExceptionHandler(BlankIdempotencyKey::class, ExpulsionStepIncomplete::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}
