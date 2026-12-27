package zues.app.agent

import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.policy.WhoIsAsking
import java.time.LocalDate
import java.util.UUID

/** The mode to record for the entrance, from today in Sofia, and why. */
data class SetProcessingMode(val mode: ProcessingMode? = null, val reason: String? = null)

/** The model provider's agreement to record (PM-AI-013); the document hash is the SHA-256 of the signed agreement. */
data class ProviderAgreementRequest(
    val provider: String? = null,
    val locality: Locality? = null,
    val agreementRef: String? = null,
    val documentHash: String? = null,
    val validFrom: LocalDate? = null,
    val validTo: LocalDate? = null,
)

/**
 * The entrance's processing mode over HTTP (PM-AI-013, ADR-016 §2.9), recorded and read through the matrix by the sign-in,
 * never the body; and the deployment's record of its model providers' processing agreements, the administrator's. The
 * scope is the path's: an entrance's for the mode, none for the agreements. Both modes.
 */
@RestController
class ProcessingModeController(private val modes: ProcessingModes, private val providers: ProviderAgreements, private val who: WhoIsAsking) {

    // Rule: PM-AI-013, PM-SEC-006
    @PostMapping("/api/agent/entrances/{entranceId}/processing-mode")
    @ResponseStatus(HttpStatus.CREATED)
    fun record(@PathVariable entranceId: UUID, @RequestBody body: SetProcessingMode, signedIn: JwtAuthenticationToken?): ProcessingModeRecorded {
        val mode = requireNotNull(body.mode) { "the mode is named: ${ProcessingMode.entries.joinToString()}" }
        val reason = body.reason?.trim()?.takeIf { it.isNotEmpty() && it.length <= 500 } ?: throw IllegalArgumentException("a reason of at most 500 characters is given")
        return modes.record(who.of(signedIn), entranceId, mode, reason)
    }

    // Rule: PM-AI-013, PM-SEC-004
    @GetMapping("/api/agent/entrances/{entranceId}/processing-mode")
    fun read(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): ProcessingModeView = modes.view(who.of(signedIn), entranceId)

    // Rule: PM-AI-013
    @PostMapping("/api/agent/provider-agreements")
    @ResponseStatus(HttpStatus.CREATED)
    fun recordAgreement(@RequestBody body: ProviderAgreementRequest, signedIn: JwtAuthenticationToken?): ProviderAgreement =
        providers.record(
            who.of(signedIn),
            RecordProviderAgreement(
                requireNotNull(body.provider) { "the provider is named" }, requireNotNull(body.locality) { "the locality is EXTERNAL_EU or LOCAL" },
                requireNotNull(body.agreementRef) { "the agreement's reference is given" }, requireNotNull(body.documentHash) { "the document hash is given" },
                requireNotNull(body.validFrom) { "the agreement's first day is given" }, body.validTo,
            ),
        )

    // Rule: PM-AI-013
    @GetMapping("/api/agent/provider-agreements")
    fun agreements(signedIn: JwtAuthenticationToken?): List<ProviderAgreement> = providers.history(who.of(signedIn))

    @ExceptionHandler(ProcessingModeRefused::class)
    fun onModeRefused(e: ProcessingModeRefused): ResponseEntity<Map<String, String>> =
        ResponseEntity.status(if (e.notAllowed) HttpStatus.FORBIDDEN else HttpStatus.CONFLICT).body(mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId))

    // Static statuses, so the generated contract documents both (the e2e check validates the 403 against it).
    @ExceptionHandler(ProviderAgreementForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onAgreementForbidden(e: ProviderAgreementForbidden): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId)

    @ExceptionHandler(ProviderAgreementRefused::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onAgreementRefused(e: ProviderAgreementRefused): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId)

    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}
