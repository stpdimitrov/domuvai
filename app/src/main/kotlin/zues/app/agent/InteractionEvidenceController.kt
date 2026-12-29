package zues.app.agent

import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.agent.internal.EvidenceReads
import zues.app.policy.WhoIsAsking
import java.time.Instant
import java.util.UUID

/**
 * An interaction's evidence as the log keeps it (PM-AI-007): its words, opened and each checked against its kept hash,
 * what they were made from, and who released the output.
 */
data class InteractionEvidence(
    val interactionId: UUID,
    /** What the person asked, minimised (PM-AI-013); none for a refusal out of its asker's scope, whose hash alone is kept. */
    val question: String?,
    /** What was sent to the model; none while the model is off. */
    val prompt: String?,
    /** The model's reply exactly as it came. */
    val reply: String?,
    /** What the handler made of it. */
    val output: String?,
    /** What left the module for the person. */
    val released: String?,
    /** The entrance's records retrieved for it, cited or not. */
    val retrieved: List<UUID>,
    val modelProvider: String,
    val modelId: String,
    val modelVersion: String,
    /** The grounding, the JSON text as written, so [basisHash] (its SHA-256) can be checked again. */
    val basis: String,
    val basisHash: String,
    /** The catalogue version in force when it was written. */
    val lawVersion: String,
    val engineVersion: String,
    /** Empty where no human released anything. */
    val releases: List<InteractionEvidenceRelease>,
)

/** Who released the output, when, and the owning module's record of the release (PM-AI-007). */
data class InteractionEvidenceRelease(
    val releaseRef: String, val releasedByIssuer: String, val releasedBySubject: String, val releasedAt: Instant,
    /** The released text's hash as the owning module keeps it, and whether that is keyed under the entrance's key. */
    val contentHash: String,
    /** The text was released other than as drafted. */
    val corrected: Boolean,
    val contentHashKeyed: Boolean,
)

/**
 * The audited read of one interaction's evidence (#1369; ADR-016 §2.7): for whom the policy's matrix lets read it in the
 * path's entrance (ADR-002) — the manager or the board, a recommended reading without legal sign-off — and every attempt
 * kept, who asked for which interaction, how it was decided and when (PM-SEC-004). A refused one shows nothing. Its screen
 * is another slice's.
 */
@RestController
@RequestMapping("/api/agent/entrances/{entranceId}/interactions/{interactionId}/evidence")
class InteractionEvidenceController(private val reads: EvidenceReads, private val who: WhoIsAsking) {

    // Rule: PM-AI-007, PM-SEC-004
    @GetMapping
    fun read(@PathVariable entranceId: UUID, @PathVariable interactionId: UUID, signedIn: JwtAuthenticationToken?): InteractionEvidence {
        val evidence = reads.read(who.of(signedIn), entranceId, interactionId)
            ?: throw InteractionNotFound("no interaction $interactionId in entrance $entranceId")
        val (text, from, releases) = evidence
        return InteractionEvidence(
            interactionId, text.question, text.prompt, text.reply, text.output, text.released,
            from.retrieved, from.modelProvider, from.modelId, from.modelVersion, from.basis, from.basisHash, from.lawVersion, from.engineVersion,
            releases.map {
                InteractionEvidenceRelease(it.releaseRef, it.releasedByIssuer, it.releasedBySubject, it.releasedAt, it.contentHash, it.corrected, it.contentHashKeyed)
            },
        )
    }

    /** A reader the policy refuses. Its status is annotated, so the published contract names the 403. */
    // Rule: PM-AI-007
    @ExceptionHandler(InteractionReadRefused::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onRefused(e: InteractionReadRefused): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId)

    /** An interaction not of this entrance. Its status is annotated, so the published contract names the 404. */
    // Rule: PM-AI-007
    @ExceptionHandler(InteractionNotFound::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: InteractionNotFound): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to "PM-AI-007")
}

/** A read of an interaction's evidence refused, naming the rule. */
class InteractionReadRefused(val ruleId: String, message: String) : RuntimeException(message)

/** No interaction of this id is kept in the path's entrance. */
class InteractionNotFound(message: String) : RuntimeException(message)
