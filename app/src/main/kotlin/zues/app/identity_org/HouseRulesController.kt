package zues.app.identity_org

import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate
import java.util.UUID

/**
 * An entrance's internal rules (правилник за вътрешния ред), kept in versions (PM-GOV-017): recorded by the
 * deployment's administrator from the protocol that adopted them, read by the entrance's owners, users, manager, board
 * and controller and by the administrator (PM-SEC-001). Who is asking is the request's token, never a parameter.
 */
@RestController
@RequestMapping("/api/identity/entrances/{entranceId}/internal-rules")
class HouseRulesController(private val administration: HouseRulesAdministration, private val reading: HouseRulesReading, private val who: WhoAsks) {

    /** Every version, the first one first — or, with [on], the one in force that day alone (404 when there is none). */
    // Rule: PM-GOV-017
    // Rule: PM-SEC-001
    @GetMapping
    fun read(@PathVariable entranceId: UUID, @RequestParam(required = false) on: String?, signedIn: JwtAuthenticationToken?): List<HouseRulesVersion> =
        when (val answer = reading.read(who.of(signedIn), entranceId, on?.let(::aDay))) {
            is MandateAnswer.Done -> answer.value
            is MandateAnswer.Refused -> throw HouseRulesForbidden(READERS_ONLY, answer.ruleId)
        }

    /** Whether the internal rules are missing on [on], today in Sofia unless asked: an answer either way, never a 404 for a missing version. */
    // Rule: PM-GOV-016
    // Rule: PM-SEC-001
    @GetMapping("/standing")
    fun standing(@PathVariable entranceId: UUID, @RequestParam(required = false) on: String?, signedIn: JwtAuthenticationToken?): HouseRulesStanding =
        when (val answer = reading.standing(who.of(signedIn), entranceId, on?.let(::aDay))) {
            is MandateAnswer.Done -> answer.value
            is MandateAnswer.Refused -> throw HouseRulesForbidden(READERS_ONLY, answer.ruleId)
        }

    private fun aDay(text: String): LocalDate =
        runCatching { LocalDate.parse(text) }.getOrNull()?.takeIf { it.year in 1900..2999 } ?: throw IllegalArgumentException("on must be an ISO date (YYYY-MM-DD)")

    /** The refusal leaves the service as an answer, so its entry is kept; it becomes a 403 only here. */
    // Rule: PM-GOV-017
    // Rule: PM-SEC-001
    @PostMapping
    fun record(@PathVariable entranceId: UUID, @RequestBody request: RecordHouseRules, signedIn: JwtAuthenticationToken?): HouseRulesVersion =
        when (val answer = administration.record(who.of(signedIn), entranceId, request)) {
            is MandateAnswer.Done -> answer.value
            is MandateAnswer.Refused -> throw HouseRulesForbidden("a version of the internal rules is recorded by the deployment's administrator", answer.ruleId)
        }

    /** The policy refused this caller → 403, naming the rule. Nobody signed in is refused the same way. */
    @ExceptionHandler(HouseRulesForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: HouseRulesForbidden): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId)

    /** No such entrance, or no version in force on the day asked → 404 — said only to whoever may ask. */
    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** A version in force from no later a day than the last one's → 409. */
    @ExceptionHandler(HouseRulesOutOfOrder::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onOutOfOrder(e: HouseRulesOutOfOrder): Map<String, String> = mapOf("error" to (e.message ?: "out of order"), "rule" to "PM-GOV-017")

    /** A version in force before the protocol adopted it → 400, naming the rule. */
    @ExceptionHandler(HouseRulesBeforeAdoption::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onBeforeAdoption(e: HouseRulesBeforeAdoption): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to "PM-GOV-017")

    /** Something the version lacks, a day that is not one → 400. */
    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}

private const val READERS_ONLY = "an entrance's internal rules are read by its owners, users, manager, board and controller and by the deployment's administrator"

/** The policy refused this caller; the entry of a refused record, if they are signed in, is already written. */
class HouseRulesForbidden(message: String, val ruleId: String) : RuntimeException(message)
