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
 * A firm's staff assignments in an entrance (ADR-002 amendment 2026-12-22; PM-PMC-007): recorded and ended by the
 * deployment's administrator from the firm's written assignment, read by the entrance's manager, board and controller.
 * Anybody else is a 403 naming the rule. An assignment grants nothing by itself: PMC_STAFF is derived from it and the
 * firm's mandate on the day asked, and carries no action yet.
 */
@RestController
@RequestMapping("/api/identity/entrances/{entranceId}/staff-assignments")
class StaffAssignmentController(private val administration: StaffAssignmentAdministration, private val who: WhoAsks) {

    @GetMapping
    fun read(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<StaffAssignment> =
        done(administration.read(who.of(signedIn), entranceId))

    @PostMapping
    fun record(@PathVariable entranceId: UUID, @RequestBody request: RecordStaffAssignment, signedIn: JwtAuthenticationToken?): StaffAssignmentRecorded =
        done(administration.record(who.of(signedIn), entranceId, request))

    @PostMapping("/{assignmentId}/end")
    fun end(@PathVariable entranceId: UUID, @PathVariable assignmentId: UUID, @RequestBody request: EndStaffAssignment, signedIn: JwtAuthenticationToken?): StaffAssignmentEnded =
        done(administration.end(who.of(signedIn), entranceId, assignmentId, request))

    private fun <T> done(answer: MandateAnswer<T>): T = when (answer) {
        is MandateAnswer.Done -> answer.value
        is MandateAnswer.Refused -> throw StaffAssignmentForbidden(answer.ruleId)
    }

    @ExceptionHandler(StaffAssignmentForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: StaffAssignmentForbidden): Map<String, String> =
        mapOf("error" to "a staff assignment is recorded by the deployment's administrator and read by the entrance's manager, board and controller", "rule" to e.ruleId)

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    @ExceptionHandler(StaffAssignmentAlreadyEnded::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onEnded(e: StaffAssignmentAlreadyEnded): Map<String, String> = mapOf("error" to (e.message ?: "already ended"))

    // Rule: PM-PMC-014
    @ExceptionHandler(NotInThisDeployment::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onNotInThisDeployment(e: NotInThisDeployment): Map<String, String> = mapOf("error" to (e.message ?: "not in this deployment"), "rule" to "PM-PMC-014")

    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}

/** The policy refused this caller; the entry of a signed-in refusal is already written. */
class StaffAssignmentForbidden(val ruleId: String) : RuntimeException("refused by $ruleId")
