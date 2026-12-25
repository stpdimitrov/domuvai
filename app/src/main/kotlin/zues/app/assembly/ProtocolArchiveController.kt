package zues.app.assembly

import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.WhoAsks
import java.util.UUID

/** Where the protocol's paper original is kept from now on, and who keeps it; both required (PM-DOC-007). */
data class RecordProtocolArchive(val location: String? = null, val custodian: String? = null)

/** The archive location of a sitting's protocol: recorded, and read with its history and whether it is missing. */
@RestController
@RequestMapping("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/protocol-archive")
class ProtocolArchiveController(private val archive: ProtocolArchiveService, private val who: WhoAsks) {

    // Rule: PM-GA-022
    // Rule: PM-DOC-007
    // Rule: PM-SEC-001
    // Rule: PM-SYS-014
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun record(
        @PathVariable entranceId: UUID, @PathVariable assemblyId: UUID, @RequestBody request: RecordProtocolArchive,
        @RequestHeader("Idempotency-Key") idempotencyKey: String, signedIn: JwtAuthenticationToken?,
    ): ProtocolArchiveEntry = archive.record(who.of(signedIn), entranceId, assemblyId, idempotencyKey, request.location, request.custodian)

    // Rule: PM-GA-022
    // Rule: PM-DOC-007
    // Rule: PM-SEC-002
    @GetMapping
    fun read(@PathVariable entranceId: UUID, @PathVariable assemblyId: UUID, signedIn: JwtAuthenticationToken?): ProtocolArchiveView =
        archive.read(who.of(signedIn), entranceId, assemblyId)

    @ExceptionHandler(ActRefused::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onRefused(e: ActRefused): Map<String, String> = mapOf("error" to (e.message ?: "not allowed"), "rule" to e.ruleId)

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** No sitting opened, or the key was used for another request. */
    @ExceptionHandler(IllegalStateException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: IllegalStateException): Map<String, String> = mapOf("error" to (e.message ?: "conflict"))

    @ExceptionHandler(BlankIdempotencyKey::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onBlankKey(e: BlankIdempotencyKey): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))

    @ExceptionHandler(ArchiveNotNamed::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onNotNamed(e: ArchiveNotNamed): Map<String, String> = mapOf("error" to (e.message ?: "not named"), "rule" to "PM-DOC-007")
}
