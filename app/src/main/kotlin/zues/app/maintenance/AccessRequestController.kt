package zues.app.maintenance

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
import zues.app.policy.WhoIsAsking
import java.util.UUID

/** An entrance's requests to owners for access to their unit. Who is asking is the request's token, never a parameter. */
@RestController
@RequestMapping("/api/maintenance/entrances/{entranceId}/access-requests")
class AccessRequestController(private val requests: AccessRequests, private val who: WhoIsAsking) {

    // Rule: PM-MNT-004
    @GetMapping
    fun list(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<AccessRequest> = requests.requests(who.of(signedIn), entranceId)

    // Rule: PM-MNT-004
    @PostMapping
    fun request(@PathVariable entranceId: UUID, @RequestBody request: RequestAccess, signedIn: JwtAuthenticationToken?): AccessRequest =
        requests.request(who.of(signedIn), entranceId, request)

    // Rule: PM-MNT-004
    @PostMapping("/{requestId}/answer")
    fun answer(@PathVariable entranceId: UUID, @PathVariable requestId: UUID, @RequestBody answer: RecordAccessAnswer, signedIn: JwtAuthenticationToken?): AccessRequest =
        requests.answer(who.of(signedIn), entranceId, requestId, answer)

    // Rule: PM-MNT-004
    @PostMapping("/{requestId}/escalation")
    fun escalate(@PathVariable entranceId: UUID, @PathVariable requestId: UUID, @RequestBody escalation: RecordEscalation, signedIn: JwtAuthenticationToken?): AccessRequest =
        requests.escalate(who.of(signedIn), entranceId, requestId, escalation)

    // Rule: PM-MNT-004
    @PostMapping("/{requestId}/mayor-request")
    fun requestMayor(@PathVariable entranceId: UUID, @PathVariable requestId: UUID, @RequestBody request: RequestMayorOrder, signedIn: JwtAuthenticationToken?): AccessRequest =
        requests.requestMayor(who.of(signedIn), entranceId, requestId, request)

    // Rule: PM-MNT-004
    @PostMapping("/{requestId}/mayor-order")
    fun recordMayorOrder(@PathVariable entranceId: UUID, @PathVariable requestId: UUID, @RequestBody order: RecordMayorOrder, signedIn: JwtAuthenticationToken?): AccessRequest =
        requests.recordMayorOrder(who.of(signedIn), entranceId, requestId, order)

    @ExceptionHandler(WorkOrderForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: WorkOrderForbidden): Map<String, String> = mapOf("error" to "recorded by the entrance's manager and board, read by them and its controller", "rule" to e.ruleId)

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}
