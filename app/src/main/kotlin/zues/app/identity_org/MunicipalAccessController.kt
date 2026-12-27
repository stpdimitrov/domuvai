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
 * The municipality's access to an entrance (PM-SEC-001 — MUN): recorded, ended and listed by the entrance's manager or board.
 * Anybody else is a 403 naming the rule. The record grants nothing by itself: MUN is derived from it on the day asked,
 * and lets its party read the adopted ЗМДТ statement of users (PM-REG-006) and nothing else.
 */
@RestController
@RequestMapping("/api/identity/entrances/{entranceId}/municipal-access")
class MunicipalAccessController(private val administration: MunicipalAccessAdministration, private val who: WhoAsks) {

    // Rule: PM-SEC-001
    @GetMapping
    fun list(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<MunicipalAccessGrant> =
        done(administration.list(who.of(signedIn), entranceId))

    // Rule: PM-SEC-001
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun record(@PathVariable entranceId: UUID, @RequestBody request: RecordMunicipalAccess, signedIn: JwtAuthenticationToken?): MunicipalAccessRecorded =
        done(administration.record(who.of(signedIn), entranceId, request))

    // Rule: PM-SEC-001
    @PostMapping("/{accessId}/end")
    fun end(@PathVariable entranceId: UUID, @PathVariable accessId: UUID, @RequestBody request: EndMunicipalAccess, signedIn: JwtAuthenticationToken?): MunicipalAccessEnded =
        done(administration.end(who.of(signedIn), entranceId, accessId, request))

    private fun <T> done(answer: MandateAnswer<T>): T = when (answer) {
        is MandateAnswer.Done -> answer.value
        is MandateAnswer.Refused -> throw MunicipalAccessForbidden(answer.ruleId)
    }

    @ExceptionHandler(MunicipalAccessForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: MunicipalAccessForbidden): Map<String, String> =
        mapOf("error" to "the municipality's access is recorded and listed by the entrance's manager or board", "rule" to e.ruleId)

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    @ExceptionHandler(MunicipalAccessAlreadyEnded::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onEnded(e: MunicipalAccessAlreadyEnded): Map<String, String> = mapOf("error" to (e.message ?: "already ended"))

    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}

/** The policy refused this caller. */
class MunicipalAccessForbidden(val ruleId: String) : RuntimeException("refused by $ruleId")
