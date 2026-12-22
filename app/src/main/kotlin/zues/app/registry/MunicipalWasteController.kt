package zues.app.registry

import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.WhoAsks
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.UUID

data class AdoptZmdtStatementRequest(val year: Int? = null, val asOf: String? = null, val decisionId: UUID? = null)
data class FileContainerApplicationRequest(val decisionId: UUID? = null, val containers: Int? = null, val submittedOn: String? = null)
data class AcknowledgeContainerApplicationRequest(val reference: String? = null, val acknowledgedOn: String? = null)

/**
 * The ЗМДТ statement of users (PM-REG-006) and the container applications (PM-REG-007) over HTTP: recorded by the
 * manager or the board, read by them and the controller, as the sign-in says who is asking; anybody else is a 403.
 * Dates are ISO days. No GA decision in force named → 400.
 */
@RestController
@RequestMapping("/api/registry/entrances/{entranceId}")
class MunicipalWasteController(private val waste: MunicipalWaste, private val who: WhoAsks) {

    // Rule: PM-REG-006
    @GetMapping("/zmdt-statements/draft")
    fun draft(@PathVariable entranceId: UUID, @RequestParam asOf: String, signedIn: JwtAuthenticationToken?): ZmdtStatementDraft =
        waste.draft(entranceId, LocalDate.parse(asOf), who.of(signedIn))

    // Rule: PM-REG-006
    @PostMapping("/zmdt-statements")
    @ResponseStatus(HttpStatus.CREATED)
    fun adopt(@PathVariable entranceId: UUID, @RequestBody request: AdoptZmdtStatementRequest, signedIn: JwtAuthenticationToken?): ZmdtStatement =
        waste.adopt(entranceId, AdoptZmdtStatement(request.year, request.asOf?.let(LocalDate::parse), request.decisionId), who.of(signedIn))

    // Rule: PM-REG-006
    @GetMapping("/zmdt-statements/{year}")
    fun task(@PathVariable entranceId: UUID, @PathVariable year: Int, signedIn: JwtAuthenticationToken?): ZmdtStatementTask =
        waste.task(entranceId, year, who.of(signedIn))

    // Rule: PM-REG-007
    @PostMapping("/container-applications")
    @ResponseStatus(HttpStatus.CREATED)
    fun file(@PathVariable entranceId: UUID, @RequestBody request: FileContainerApplicationRequest, signedIn: JwtAuthenticationToken?): ContainerApplication =
        waste.file(entranceId, FileContainerApplication(request.decisionId, request.containers, request.submittedOn?.let(LocalDate::parse)), who.of(signedIn))

    // Rule: PM-REG-007
    @PostMapping("/container-applications/{applicationId}/acknowledgement")
    fun acknowledge(
        @PathVariable entranceId: UUID,
        @PathVariable applicationId: UUID,
        @RequestBody request: AcknowledgeContainerApplicationRequest,
        signedIn: JwtAuthenticationToken?,
    ): ContainerApplication = waste.acknowledge(
        entranceId, applicationId, AcknowledgeContainerApplication(request.reference, request.acknowledgedOn?.let(LocalDate::parse)), who.of(signedIn),
    )

    // Rule: PM-REG-007
    @GetMapping("/container-applications")
    fun applications(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<ContainerApplication> =
        waste.applications(entranceId, who.of(signedIn))

    @ExceptionHandler(IllegalArgumentException::class, DateTimeParseException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: RuntimeException): Map<String, String> = mapOf("error" to (e.message ?: "invalid request"))

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** A second acknowledgement, or one racing the first. */
    @ExceptionHandler(ContainerAcknowledged::class, DataIntegrityViolationException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: RuntimeException): Map<String, String> =
        mapOf("error" to ((e as? ContainerAcknowledged)?.message ?: "PM-REG-007: the application is already acknowledged"))
}
