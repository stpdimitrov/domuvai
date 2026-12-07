package zues.app.identity_org

import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * Refusals to serve on an entrance's board, beside its mandates (PM-GOV-009): recorded by the deployment's
 * administrator, as a mandate is, only on a statutory ground; read by whoever reads the mandates. Anybody else is a 403.
 */
@RestController
@RequestMapping("/api/identity/entrances/{entranceId}/mandates/refusals")
class RefusalController(private val refusals: RefusalToServe, private val who: WhoAsks) {

    // Rule: PM-GOV-009
    @PostMapping
    fun record(@PathVariable entranceId: UUID, @RequestBody request: RecordRefusal, signedIn: JwtAuthenticationToken?): BoardServiceRefusal =
        when (val answer = refusals.record(who.of(signedIn), entranceId, request)) {
            is MandateAnswer.Done -> answer.value
            is MandateAnswer.Refused -> throw MandateAdministrationForbidden(answer.ruleId)
        }

    // Rule: PM-GOV-009
    @GetMapping
    fun read(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<BoardServiceRefusal> =
        when (val answer = refusals.read(who.of(signedIn), entranceId)) {
            is MandateAnswer.Done -> answer.value
            is MandateAnswer.Refused -> throw MandatesReadForbidden(answer.ruleId)
        }

    /** No ground, or one that is not the statute's → 400 naming the rule; nothing is stored. */
    // Rule: PM-GOV-009
    @ExceptionHandler(RefusalGroundUnlawful::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onGround(e: RefusalGroundUnlawful): Map<String, String> = mapOf("error" to (e.message ?: "no statutory ground"), "rule" to "PM-GOV-009")

    @ExceptionHandler(MandateAdministrationForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: MandateAdministrationForbidden): Map<String, String> = mapOf("error" to "a refusal to serve is recorded by the deployment's administrator", "rule" to e.ruleId)

    @ExceptionHandler(MandatesReadForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onReadForbidden(e: MandatesReadForbidden): Map<String, String> =
        mapOf("error" to "an entrance's refusals to serve are read by whoever reads its mandates", "rule" to e.ruleId)

    /** No such entrance → 404, said only to the administrator. */
    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** Something the refusal lacks, a party nobody registered, a day yet to come → 400. */
    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}
