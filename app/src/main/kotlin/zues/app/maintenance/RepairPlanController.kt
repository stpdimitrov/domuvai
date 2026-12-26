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

/** An entrance's plan for repairs, reconstruction and conversion of the common parts, and its amendments. Who is asking is the request's token, never a parameter. */
@RestController
@RequestMapping("/api/maintenance/entrances/{entranceId}/repair-plans")
class RepairPlanController(private val plans: RepairPlans, private val who: WhoIsAsking) {

    // Rule: PM-MNT-015
    @GetMapping
    fun standing(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): RepairPlanStanding = plans.standing(who.of(signedIn), entranceId)

    // Rule: PM-MNT-015
    @PostMapping
    fun adopt(@PathVariable entranceId: UUID, @RequestBody plan: AdoptPlan, signedIn: JwtAuthenticationToken?): RepairPlan =
        plans.adopt(who.of(signedIn), entranceId, plan)

    @ExceptionHandler(WorkOrderForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: WorkOrderForbidden): Map<String, String> = mapOf("error" to "recorded by the entrance's manager and board, read by them and its controller", "rule" to e.ruleId)

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    @ExceptionHandler(IllegalStateException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: IllegalStateException): Map<String, String> = mapOf("error" to (e.message ?: "conflict"), "rule" to "PM-MNT-015")

    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}
