package zues.app.identity_org

import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate
import java.util.UUID

/**
 * The firm's management contract beside the entrance's mandates (PM-PMC-006): its end date, the cap in force on its
 * first day, any warning, and the note that no automatic renewal is applied. Read by whoever reads the mandates; anybody
 * else is a 403.
 */
@RestController
@RequestMapping("/api/identity/entrances/{entranceId}/mandates")
class FirmContractController(private val contracts: FirmContracts, private val who: WhoAsks) {

    // Rule: PM-PMC-006
    @GetMapping("/firm-contract")
    fun read(@PathVariable entranceId: UUID, @RequestParam(required = false) on: String?, signedIn: JwtAuthenticationToken?): FirmContractStanding =
        when (val answer = contracts.read(who.of(signedIn), entranceId, on?.let(::aDay))) {
            is MandateAnswer.Done -> answer.value
            is MandateAnswer.Refused -> throw MandatesReadForbidden(answer.ruleId)
        }

    private fun aDay(text: String): LocalDate =
        runCatching { LocalDate.parse(text) }.getOrNull()?.takeIf { it.year in 1900..2999 } ?: throw IllegalArgumentException("on must be an ISO date (YYYY-MM-DD)")

    @ExceptionHandler(MandatesReadForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onReadForbidden(e: MandatesReadForbidden): Map<String, String> =
        mapOf("error" to "the firm's contract is read by whoever reads the entrance's mandates", "rule" to e.ruleId)

    /** A day that is not one → 400. */
    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}
