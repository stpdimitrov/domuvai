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
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.WhoAsks
import java.util.UUID

/**
 * The entrance's catalogue of common parts over HTTP (PM-ORG-008): entered by the manager or the board, read by anyone
 * holding a role in the entrance, as the sign-in says who is asking; anybody else is a 403.
 */
@RestController
@RequestMapping("/api/registry/entrances/{entranceId}/common-parts")
class CommonPartsController(private val parts: CommonParts, private val who: WhoAsks) {

    // Rule: PM-ORG-008
    @GetMapping
    fun catalogue(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<CommonPart> =
        parts.catalogue(entranceId, who.of(signedIn))

    // Rule: PM-ORG-008
    @GetMapping("/history")
    fun history(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<CommonPartEntry> =
        parts.history(entranceId, who.of(signedIn))

    // Rule: PM-ORG-008
    @PostMapping("/seed")
    @ResponseStatus(HttpStatus.CREATED)
    fun seed(@PathVariable entranceId: UUID, @RequestBody request: SeedCommonParts, signedIn: JwtAuthenticationToken?): List<CommonPart> =
        parts.seed(entranceId, request, who.of(signedIn))

    // Rule: PM-ORG-008
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun add(@PathVariable entranceId: UUID, @RequestBody request: RecordCommonPart, signedIn: JwtAuthenticationToken?): CommonPart =
        parts.add(entranceId, request, who.of(signedIn))

    // Rule: PM-ORG-008
    @PostMapping("/{partId}/entries")
    @ResponseStatus(HttpStatus.CREATED)
    fun correct(
        @PathVariable entranceId: UUID,
        @PathVariable partId: UUID,
        @RequestBody request: RecordCommonPart,
        signedIn: JwtAuthenticationToken?,
    ): CommonPartEntry = parts.correct(entranceId, partId, request, who.of(signedIn))

    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: RuntimeException): Map<String, String> = mapOf("error" to (e.message ?: "invalid request"))

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** A seed into a catalogue with entries, or a correction racing another of the same entry. */
    @ExceptionHandler(CatalogueSeeded::class, DataIntegrityViolationException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: RuntimeException): Map<String, String> =
        mapOf("error" to ((e as? CatalogueSeeded)?.message ?: "PM-ORG-008: the part's entry in force has changed; read it again"))
}
