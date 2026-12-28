package zues.app.agent

import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import zues.app.agent.internal.EvidenceReads
import zues.app.policy.WhoIsAsking
import java.util.UUID

/** An interaction's words as the evidence keeps them, opened and each checked against its kept hash (PM-AI-007). */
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
        val text = reads.read(who.of(signedIn), entranceId, interactionId)
            ?: throw InteractionReadRefused(HttpStatus.NOT_FOUND, "PM-AI-007", "no interaction $interactionId in entrance $entranceId")
        return InteractionEvidence(interactionId, text.question, text.prompt, text.reply, text.output, text.released)
    }

    @ExceptionHandler(InteractionReadRefused::class)
    fun onRefused(e: InteractionReadRefused): ResponseEntity<Map<String, String>> =
        ResponseEntity.status(e.status).body(mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId))
}

/** A read of an interaction's evidence refused or not found, naming the rule. */
class InteractionReadRefused(val status: HttpStatus, val ruleId: String, message: String) : RuntimeException(message)
