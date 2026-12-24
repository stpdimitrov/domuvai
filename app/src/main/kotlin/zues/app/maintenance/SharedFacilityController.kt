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

/** The facilities an entrance holds as custodian or shares in (ADR-004). Who is asking is the request's token, never a parameter. */
@RestController
@RequestMapping("/api/maintenance/entrances/{entranceId}/shared-facilities")
class SharedFacilityController(private val facilities: SharedFacilityService, private val who: WhoIsAsking) {

    // Rule: PM-ORG-010
    @GetMapping
    fun list(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): SharedFacilities = facilities.facilities(who.of(signedIn), entranceId)

    // Rule: PM-MNT-010, PM-ORG-010
    @PostMapping
    fun record(@PathVariable entranceId: UUID, @RequestBody facility: RecordSharedFacility, signedIn: JwtAuthenticationToken?): SharedFacility =
        facilities.record(who.of(signedIn), entranceId, facility)

    // Rule: PM-ORG-010
    @PostMapping("/{facilityId}/agreements")
    fun agree(@PathVariable entranceId: UUID, @PathVariable facilityId: UUID, @RequestBody agreement: RecordShareAgreement, signedIn: JwtAuthenticationToken?): SharedFacility =
        facilities.agree(who.of(signedIn), entranceId, facilityId, agreement)

    @ExceptionHandler(WorkOrderForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: WorkOrderForbidden): Map<String, String> = mapOf("error" to "recorded by the custodian entrance's manager and board, read by them and its controller", "rule" to e.ruleId)

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}
