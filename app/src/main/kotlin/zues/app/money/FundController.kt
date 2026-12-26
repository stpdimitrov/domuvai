package zues.app.money

import org.springframework.dao.DataIntegrityViolationException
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
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.UUID

/** A disbursement to sign off (PM-FUND-006…008). The signatory is the sign-in's party, never the body's word (#260). */
data class CommitDisbursementRequest(
    val amountMinor: Long,
    val purpose: String,                          // WORKS | PASSPORT_MEASURE | GA_PURPOSE
    val decisionId: String? = null,               // the GA decision — or, instead, for WORKS only,
    val emergencyJustification: String? = null,   // an emergency's written justification (PM-FUND-008)
    val passportMeasure: String? = null,          // required for PASSPORT_MEASURE (PM-FUND-006)
    val urgentReason: String? = null,             // with decisionId: the board's urgent decision under its standing authorisation (PM-VOTE-009)
)

/** A payout the fund's bank made: its value date. Who records it is the sign-in's party (PM-FUND-007). */
data class PayDisbursementRequest(val paidOn: String)

/** A signed-off disbursement withdrawn, and why. Who withdraws it is the sign-in's party (PM-FUND-007). */
data class CancelDisbursementRequest(val reason: String)

/**
 * The repair and renewal fund (Rule: PM-FUND-009): its balance, what is committed and what is
 * available, and the disbursements signed off against it (Rule: PM-FUND-006, PM-FUND-007, PM-FUND-008),
 * each paid out or cancelled once. Every write takes an `Idempotency-Key` (DEVBRIEF §8): the same key with the
 * same request returns the disbursement the first one made or closed, and a key reused for anything else is a 409.
 */
@RestController
@RequestMapping("/api/money/entrances/{entranceId}/fund")
class FundController(private val fund: FundService, private val access: MoneyAccess, private val who: WhoAsks) {

    @GetMapping
    fun view(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): FundView {
        val asking = who.of(signedIn)
        access.fund(entranceId, asking)
        return fund.view(entranceId).let { if (access.seesFundParties(entranceId, asking)) it else it.withoutParties() }
    }

    @PostMapping("/disbursements")
    @ResponseStatus(HttpStatus.CREATED)
    fun commit(
        @PathVariable entranceId: UUID,
        @RequestHeader("Idempotency-Key") idempotencyKey: String,
        @RequestBody request: CommitDisbursementRequest,
        signedIn: JwtAuthenticationToken?,
    ): DisbursementView {
        val signatory = access.keeper(entranceId, who.of(signedIn))
        return fund.commit(
            entranceId, idempotencyKey,
            CommitDisbursement(
                request.amountMinor, request.purpose, signatory,
                request.decisionId, request.emergencyJustification, request.passportMeasure, request.urgentReason,
            ),
        )
    }

    @PostMapping("/disbursements/{disbursementId}/pay")
    fun pay(
        @PathVariable entranceId: UUID, @PathVariable disbursementId: UUID,
        @RequestHeader("Idempotency-Key") idempotencyKey: String,
        @RequestBody request: PayDisbursementRequest,
        signedIn: JwtAuthenticationToken?,
    ): DisbursementView {
        val asking = who.of(signedIn)
        val signatory = access.keeper(entranceId, asking)
        return fund.pay(entranceId, disbursementId, idempotencyKey, PayDisbursement(LocalDate.parse(request.paidOn), signatory), access.actor(asking))
    }

    @PostMapping("/disbursements/{disbursementId}/cancel")
    fun cancel(
        @PathVariable entranceId: UUID, @PathVariable disbursementId: UUID,
        @RequestHeader("Idempotency-Key") idempotencyKey: String,
        @RequestBody request: CancelDisbursementRequest,
        signedIn: JwtAuthenticationToken?,
    ): DisbursementView {
        val signatory = access.keeper(entranceId, who.of(signedIn))
        return fund.cancel(entranceId, disbursementId, idempotencyKey, CancelDisbursement(signatory, request.reason))
    }

    /** An unknown purpose, a missing basis, measure or reason, or a date out of bounds → 400. */
    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid disbursement"))

    @ExceptionHandler(DateTimeParseException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onBadDate(e: DateTimeParseException): Map<String, String> = mapOf("error" to "paidOn must be an ISO date (YYYY-MM-DD)")

    /** No repair and renewal fund account for the entrance, or no such disbursement in it → 404. */
    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /**
     * An emergency the available balance does not cover, a decided one past its decision's ceiling or an urgent one past its
     * standing authorisation's cap, a standing authorisation not in force today, an account holder nobody can sign for,
     * a disbursement already closed, or a keeper's handover still open (PM-GOV-018) → 409.
     */
    @ExceptionHandler(FundShortfall::class, OverCeiling::class, AuthorisationNotInForce::class, FundUnsignable::class, DisbursementClosed::class, HandoverOpen::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: RuntimeException): Map<String, String> = mapOf("error" to (e.message ?: "conflicts with the fund's state"))

    /** A key already used for a different request, or taken by one racing this → 409. */
    @ExceptionHandler(IdempotencyKeyReused::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onKeyReused(e: RuntimeException): Map<String, String> =
        mapOf("error" to "Idempotency-Key was already used for a different request")

    /** Backstop for the table's own checks. */
    @ExceptionHandler(DataIntegrityViolationException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onIntegrity(e: DataIntegrityViolationException): Map<String, String> =
        mapOf("error" to "the disbursement conflicts with the fund's records")
}
