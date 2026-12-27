package zues.app.money

import org.springframework.dao.DuplicateKeyException
import org.springframework.http.HttpStatus
import org.springframework.http.converter.HttpMessageNotReadableException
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
import java.time.format.DateTimeParseException
import java.util.UUID

/**
 * Staged dunning (Rule: PM-DEBT-009): a step is recorded by whoever keeps the entrance's accounts — the manager and the
 * board (Rule: PM-SEC-001, KEEP_ACCOUNTS), the sign-in's party stored as who recorded it; a unit's escalation history —
 * another person's debt — is read as the entrance's arrears are: by the manager, the board and the controller. The
 * чл. 410 step is the claim itself, so it is never a firm's staff's (PM-PMC-017).
 */
@RestController
@RequestMapping("/api/money/entrances/{entranceId}")
class DunningController(private val dunning: DunningService, private val access: MoneyAccess, private val who: WhoAsks) {

    // Rule: PM-DEBT-009
    @PostMapping("/dunning-steps")
    @ResponseStatus(HttpStatus.CREATED)
    fun record(
        @PathVariable entranceId: UUID,
        @RequestHeader("Idempotency-Key") idempotencyKey: String,
        @RequestBody request: RecordDunningStepRequest,
        signedIn: JwtAuthenticationToken?,
    ): DunningStepView {
        val asking = who.of(signedIn)
        val keeper = access.keeper(entranceId, asking)
        if (request.step == DunningStage.ART_410) access.claimant(entranceId, asking)     // Rule: PM-PMC-017
        return dunning.record(entranceId, idempotencyKey, request, keeper)
    }

    // Rule: PM-DEBT-009
    @GetMapping("/units/{unitId}/dunning-steps")
    fun history(@PathVariable entranceId: UUID, @PathVariable unitId: UUID, signedIn: JwtAuthenticationToken?): List<DunningStepView> {
        access.entranceArrears(entranceId, who.of(signedIn))
        return dunning.history(entranceId, unitId)
    }

    /** A malformed or future date, an unknown stage, or evidence missing or not of this entrance → 400. */
    @ExceptionHandler(IllegalArgumentException::class, DateTimeParseException::class, HttpMessageNotReadableException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: Exception): Map<String, String> = mapOf("error" to (e.message ?: "invalid dunning step"))

    /** A unit that is not in the entrance → 404. */
    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** A step before its predecessor, nothing owed on its day, or an Idempotency-Key already used for a different step → 409. */
    @ExceptionHandler(DunningOutOfOrder::class, IdempotencyKeyReused::class, DuplicateKeyException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: RuntimeException): Map<String, String> =
        mapOf("error" to (if (e is DuplicateKeyException) "Idempotency-Key was already used for a different dunning step" else e.message ?: "conflict"))
}
