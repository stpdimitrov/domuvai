package zues.app.money

import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.WhoAsks
import java.time.LocalDate
import java.util.UUID

/**
 * A unit's statutory default interest on its arrears up to a day (Rule: PM-DEBT-006) — computed, never posted. Read as
 * the unit's arrears are, by its owner, the manager, the board and the controller (Rule: PM-SEC-002); no new policy line.
 * No `on` asks for the legal today, the Europe/Sofia date (Rule: PM-SYS-004). While the law holds no rate: a 409.
 */
@RestController
@RequestMapping("/api/money")
class DefaultInterestController(private val interest: DefaultInterestService, private val access: MoneyAccess, private val who: WhoAsks) {

    // Rule: PM-DEBT-006, PM-SEC-002
    @GetMapping("/units/{unitId}/default-interest")
    fun forUnit(@PathVariable unitId: UUID, @RequestParam(required = false) on: String?, signedIn: JwtAuthenticationToken?): UnitDefaultInterest {
        access.unitCharges(unitId, who.of(signedIn))
        val day = on?.let { runCatching { LocalDate.parse(it) }.getOrElse { _ -> throw IllegalArgumentException("on must be an ISO date (YYYY-MM-DD): $on") } }
        return interest.forUnit(unitId, day)
    }

    @ExceptionHandler(DefaultInterestAwaitingValue::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onAwaiting(e: DefaultInterestAwaitingValue): Map<String, String> = mapOf("error" to (e.message ?: "awaiting value"), "rule" to "PM-DEBT-006")

    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid request"))
}
