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
import zues.app.identity_org.WhoAsks
import java.time.format.DateTimeParseException
import java.util.UUID

/**
 * Records the income of the common parts and its uses (Rule: PM-FEE-020) — by whoever keeps the entrance's accounts:
 * the manager and the board (Rule: PM-SEC-001, KEEP_ACCOUNTS). The sign-in's party is stored as who recorded it; the
 * `Idempotency-Key` makes a retry safe. They are listed as the fund is read, by the offices and the entrance's owners
 * (READ_FUND): a condominium-level report that names nobody by id.
 */
@RestController
@RequestMapping("/api/money/entrances/{entranceId}/common-income")
class CommonIncomeController(private val service: CommonIncomeService, private val access: MoneyAccess, private val who: WhoAsks) {

    // Rule: PM-FEE-020
    @GetMapping
    fun list(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): CommonIncomeList {
        access.fund(entranceId, who.of(signedIn))                                           // Rule: PM-SEC-001
        return service.list(entranceId)
    }

    // Rule: PM-FEE-020
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun record(
        @PathVariable entranceId: UUID,
        @RequestHeader("Idempotency-Key") idempotencyKey: String,
        @RequestBody request: RecordCommonIncome,
        signedIn: JwtAuthenticationToken?,
    ): CommonIncomeView {
        val asking = who.of(signedIn)
        return service.record(entranceId, idempotencyKey, request, access.keeper(entranceId, asking), access.actor(asking))
    }

    // Rule: PM-FEE-020
    @PostMapping("/uses")
    @ResponseStatus(HttpStatus.CREATED)
    fun use(
        @PathVariable entranceId: UUID,
        @RequestHeader("Idempotency-Key") idempotencyKey: String,
        @RequestBody request: RecordCommonIncomeUse,
        signedIn: JwtAuthenticationToken?,
    ): CommonIncomeView {
        val asking = who.of(signedIn)
        return service.use(entranceId, idempotencyKey, request, access.keeper(entranceId, asking), access.actor(asking))
    }

    /** A non-positive amount, a malformed or future date, an unknown kind or account, no source cited, or no passed GA decision of the entrance → 400. */
    @ExceptionHandler(IllegalArgumentException::class, DateTimeParseException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: RuntimeException): Map<String, String> = mapOf("error" to (e.message ?: "invalid request"))

    /** A use past the income unspent, or an Idempotency-Key already used for a different request → 409. */
    @ExceptionHandler(CommonIncomeExceeded::class, IdempotencyKeyReused::class, DuplicateKeyException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: RuntimeException): Map<String, String> =
        mapOf("error" to (if (e is DuplicateKeyException) "Idempotency-Key was already used for a different request" else e.message ?: "conflict"))
}
