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

/** An entrance's violation register. Who is asking is the request's token, never a parameter. */
@RestController
@RequestMapping("/api/maintenance/entrances/{entranceId}/violations")
class ViolationController(private val violations: Violations, private val who: WhoIsAsking) {

    // Rule: PM-MNT-011
    @GetMapping
    fun list(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<Violation> = violations.violations(who.of(signedIn), entranceId)

    // Rule: PM-MNT-011
    @PostMapping
    fun record(@PathVariable entranceId: UUID, @RequestBody violation: RecordViolation, signedIn: JwtAuthenticationToken?): Violation =
        violations.record(who.of(signedIn), entranceId, violation)

    // Rule: PM-MNT-011
    @PostMapping("/{violationId}/steps")
    fun step(@PathVariable entranceId: UUID, @PathVariable violationId: UUID, @RequestBody step: RecordViolationStep, signedIn: JwtAuthenticationToken?): Violation =
        violations.step(who.of(signedIn), entranceId, violationId, step)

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
