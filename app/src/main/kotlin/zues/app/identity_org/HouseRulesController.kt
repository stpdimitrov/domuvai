package zues.app.identity_org

import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * An entrance's internal rules (правилник за вътрешния ред), kept in versions (PM-GOV-017): recorded by the
 * deployment's administrator from the protocol that adopted them, and by nobody else (PM-SEC-001). Who is asking is the
 * request's token, never a parameter.
 */
@RestController
@RequestMapping("/api/identity/entrances/{entranceId}/internal-rules")
class HouseRulesController(private val administration: HouseRulesAdministration, private val who: WhoAsks) {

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

    /** No such entrance → 404 — said only to the administrator. */
    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** A version in force from no later a day than the last one's → 409. */
    @ExceptionHandler(HouseRulesOutOfOrder::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onOutOfOrder(e: HouseRulesOutOfOrder): Map<String, String> = mapOf("error" to (e.message ?: "out of order"), "rule" to "PM-GOV-017")

    /** Something the version lacks, a day that is not one → 400. */
    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}

/** The policy refused this caller; the entry of a refused record, if they are signed in, is already written. */
class HouseRulesForbidden(message: String, val ruleId: String) : RuntimeException(message)
