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
 * The firm's service tier under its mandate and the entrance's breach report (PM-PMC-012): the tier recorded by the
 * deployment's administrator, read by whoever reads the mandates; the report read by whoever reads the work orders.
 */
@RestController
@RequestMapping("/api/identity/entrances/{entranceId}")
class ServiceLevelController(private val levels: ServiceLevels, private val who: WhoAsks) {

    @GetMapping("/mandates/service-tiers")
    fun tiers(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<ServiceTier> = done(levels.tiers(who.of(signedIn), entranceId))

    @PostMapping("/mandates/{mandateId}/service-tiers")
    fun record(@PathVariable entranceId: UUID, @PathVariable mandateId: UUID, @RequestBody request: RecordServiceTier, signedIn: JwtAuthenticationToken?): ServiceTier =
        done(levels.record(who.of(signedIn), entranceId, mandateId, request))

    @GetMapping("/service-breaches")
    fun breaches(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): ServiceBreachReport = done(levels.breaches(who.of(signedIn), entranceId))

    private fun <T> done(answer: MandateAnswer<T>): T = when (answer) {
        is MandateAnswer.Done -> answer.value
        is MandateAnswer.Refused -> throw ServiceLevelsForbidden(answer.ruleId)
    }

    @ExceptionHandler(ServiceLevelsForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: ServiceLevelsForbidden): Map<String, String> =
        mapOf("error" to "a firm's service tier is recorded by the deployment's administrator; its breaches are read by whoever reads the work orders", "rule" to e.ruleId)

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    @ExceptionHandler(MandateOutOfOrder::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onOutOfOrder(e: MandateOutOfOrder): Map<String, String> = mapOf("error" to (e.message ?: "out of order"))

    // Rule: PM-PMC-014
    @ExceptionHandler(NotInThisDeployment::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onNotInThisDeployment(e: NotInThisDeployment): Map<String, String> = mapOf("error" to (e.message ?: "not in this deployment"), "rule" to "PM-PMC-014")

    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}

class ServiceLevelsForbidden(val ruleId: String) : RuntimeException("refused by $ruleId")
