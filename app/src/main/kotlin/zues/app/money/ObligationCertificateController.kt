package zues.app.money

import org.springframework.dao.DuplicateKeyException
import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.WhoAsks
import java.util.UUID

/**
 * Certificates of a unit's outstanding obligations, for use on sale (Rule: PM-DEBT-007): issued by the manager or the
 * board, signed by the sign-in's party, on today's legal date; read as the unit's charges are — its owner, the manager,
 * the board and the controller (PM-SEC-002). Every issue and every read is logged (PM-SEC-004).
 */
@RestController
@RequestMapping("/api/money/entrances/{entranceId}/units/{unitId}/obligation-certificates")
class ObligationCertificateController(
    private val certificates: ObligationCertificateService,
    private val access: MoneyAccess,
    private val who: WhoAsks,
) {
    // Rule: PM-DEBT-007
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun issue(
        @PathVariable entranceId: UUID,
        @PathVariable unitId: UUID,
        @RequestHeader("Idempotency-Key") idempotencyKey: String,
        signedIn: JwtAuthenticationToken?,
    ): ObligationCertificateView {
        val asking = who.of(signedIn)
        val rule = access.certifier(entranceId, asking)
        return certificates.issue(entranceId, unitId, idempotencyKey, asking, rule)
    }

    // Rule: PM-DEBT-007
    @GetMapping
    fun list(@PathVariable entranceId: UUID, @PathVariable unitId: UUID, signedIn: JwtAuthenticationToken?): List<ObligationCertificateView> {
        val asking = who.of(signedIn)
        return certificates.list(entranceId, unitId, asking, access.certificateReader(unitId, asking))
    }

    // Rule: PM-DEBT-007
    @GetMapping("/{certificateId}")
    fun read(
        @PathVariable entranceId: UUID,
        @PathVariable unitId: UUID,
        @PathVariable certificateId: UUID,
        signedIn: JwtAuthenticationToken?,
    ): ObligationCertificateView {
        val asking = who.of(signedIn)
        return certificates.read(entranceId, unitId, certificateId, asking, access.certificateReader(unitId, asking))
    }

    /** A blank Idempotency-Key → 400. */
    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid request"))

    /** A unit not in the entrance, or a certificate not issued for it → 404. */
    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** An Idempotency-Key already used for another unit's certificate → 409. */
    @ExceptionHandler(IdempotencyKeyReused::class, DuplicateKeyException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: RuntimeException): Map<String, String> =
        mapOf("error" to (if (e is DuplicateKeyException) "Idempotency-Key was already used for another certificate" else e.message ?: "conflict"))
}
