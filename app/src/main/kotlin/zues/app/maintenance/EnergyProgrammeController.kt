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

/** An entrance's energy-efficiency renovation programmes. Who is asking is the request's token, never a parameter. */
@RestController
@RequestMapping("/api/maintenance/entrances/{entranceId}/energy-programmes")
class EnergyProgrammeController(private val programmes: EnergyProgrammes, private val who: WhoIsAsking) {

    // Rule: PM-MNT-012
    @GetMapping
    fun list(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<EnergyProgramme> = programmes.programmes(who.of(signedIn), entranceId)

    // Rule: PM-MNT-012
    @PostMapping
    fun open(@PathVariable entranceId: UUID, @RequestBody application: OpenProgramme, signedIn: JwtAuthenticationToken?): EnergyProgramme =
        programmes.open(who.of(signedIn), entranceId, application)

    // Rule: PM-MNT-012
    @PostMapping("/{programmeId}/stages")
    fun advance(@PathVariable entranceId: UUID, @PathVariable programmeId: UUID, @RequestBody stage: RecordProgrammeStage, signedIn: JwtAuthenticationToken?): EnergyProgramme =
        programmes.advance(who.of(signedIn), entranceId, programmeId, stage)

    @ExceptionHandler(NoAssociation::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onNoAssociation(e: NoAssociation): Map<String, String> = mapOf("error" to (e.message ?: "no owners' association"), "rule" to e.ruleId)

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
