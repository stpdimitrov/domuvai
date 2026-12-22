package zues.app.policy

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
 * Data subjects' requests (PM-SEC-007) and personal-data breaches (PM-SEC-008) of an entrance, each on its clock. Who is
 * asking is the request's token, never a parameter; nothing is sent to the subject or the supervisory authority.
 */
@RestController
@RequestMapping("/api/policy/entrances/{entranceId}")
class PersonalDataController(private val clocks: PersonalDataClocks, private val who: WhoIsAsking) {

    // Rule: PM-SEC-007
    @GetMapping("/subject-requests")
    fun requests(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<SubjectRequest> = done(clocks.requests(who.of(signedIn), entranceId))

    // Rule: PM-SEC-007
    @PostMapping("/subject-requests")
    fun recordRequest(@PathVariable entranceId: UUID, @RequestBody request: RecordSubjectRequest, signedIn: JwtAuthenticationToken?): SubjectRequest =
        done(clocks.recordRequest(who.of(signedIn), entranceId, request))

    // Rule: PM-SEC-007
    @PostMapping("/subject-requests/{requestId}/answer")
    fun answerRequest(@PathVariable entranceId: UUID, @PathVariable requestId: UUID, @RequestBody answer: AnswerSubjectRequest, signedIn: JwtAuthenticationToken?): SubjectRequest =
        done(clocks.answerRequest(who.of(signedIn), entranceId, requestId, answer))

    // Rule: PM-SEC-008
    @GetMapping("/breaches")
    fun breaches(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<BreachIncident> = done(clocks.breaches(who.of(signedIn), entranceId))

    // Rule: PM-SEC-008
    @PostMapping("/breaches")
    fun recordBreach(@PathVariable entranceId: UUID, @RequestBody breach: RecordBreach, signedIn: JwtAuthenticationToken?): BreachIncident =
        done(clocks.recordBreach(who.of(signedIn), entranceId, breach))

    // Rule: PM-SEC-008
    @PostMapping("/breaches/{incidentId}/report")
    fun reportBreach(@PathVariable entranceId: UUID, @PathVariable incidentId: UUID, @RequestBody report: ReportBreach, signedIn: JwtAuthenticationToken?): BreachIncident =
        done(clocks.reportBreach(who.of(signedIn), entranceId, incidentId, report))

    private fun <T> done(answer: PrivacyAnswer<T>): T = when (answer) {
        is PrivacyAnswer.Done -> answer.value
        is PrivacyAnswer.Refused -> throw PersonalDataForbidden(answer.ruleId)
    }

    /** The policy refused this caller → 403, naming the rule. Nobody signed in is refused the same way. */
    @ExceptionHandler(PersonalDataForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: PersonalDataForbidden): Map<String, String> = mapOf("error" to "kept and read by the entrance's manager and board, read by its controller", "rule" to e.ruleId)

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** A request answered, or a breach reported, a second time → 409. */
    @ExceptionHandler(IllegalStateException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onTwice(e: IllegalStateException): Map<String, String> = mapOf("error" to (e.message ?: "conflict"))

    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}

class PersonalDataForbidden(val ruleId: String) : RuntimeException("refused by $ruleId")
