package zues.app.agent

import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.agent.internal.Escalated
import zues.app.agent.internal.EscalationRow
import zues.app.agent.internal.EscalationStore
import zues.app.policy.WhoIsAsking
import java.time.Instant
import java.util.UUID

/** The interaction to hand to the manager: one of the asker's own, by the id their answer carried. */
data class EscalateRequest(val interactionId: UUID? = null)

/** The escalation, and whether this request wrote it — false when the interaction had already been handed on. */
data class EscalationRecorded(val escalationId: UUID, val interactionId: UUID, val created: Boolean)

/** One open escalation, as the entrance's manager reads it. */
data class Escalation(
    val escalationId: UUID,
    val interactionId: UUID,
    val capability: String,
    /** The asker's own question; the answer they were told is not shown here. */
    val question: String?,
    val escalatedByIssuer: String,
    val escalatedBySubject: String,
    val escalatedAt: Instant,
    /** When a manager or the board first marked it read, or null. */
    val readAt: Instant? = null,
    /** When it was closed, and the reason given; null while it is open. */
    val closedAt: Instant? = null,
    val closeReason: String? = null,
)

/** As the processing mode's reason is capped ([ProcessingModeController]): a column width, not a legal number. */
private const val CLOSE_REASON_MAX = 500

/** The reason an escalation is closed with. */
data class CloseEscalationRequest(val reason: String? = null)

/** A mark on an escalation — read, or closed — and whether this request wrote it: false when one already stood. */
data class EscalationMarked(val escalationId: UUID, val created: Boolean)

/**
 * An interaction was handed to the entrance's manager (PM-AI-011), raised in the same transaction — the outbox — and
 * turned into the entrance's in-app notice by compliance. It carries no question and names no person (PM-SEC-010).
 */
data class InteractionEscalated(val escalationId: UUID, val entranceId: UUID, val escalatedAt: Instant, val engineVersion: String)

/**
 * The route to the human manager (PM-AI-011 ⚠, ADR-016 §2.10). The asker — the sign-in, never the body — hands one of
 * their own interactions on; the entrance's derived manager (BM, or a firm's staff where the checklist delegates it)
 * lists them, and every read is kept (PM-SEC-004). Both through the policy's matrix (ADR-002). The scope is the path's.
 * The manager or board marks one read and closes it with a reason, each added beside it, never changed (PM-SEC-004).
 * TODO(legal): PM-AI-011 — the rule's source and the form are unconfirmed.
 */
@RestController
@RequestMapping("/api/agent/entrances/{entranceId}/escalations")
class EscalationController(private val escalations: EscalationStore, private val who: WhoIsAsking) {

    // Rule: PM-AI-011, PM-AI-006
    @PostMapping
    fun escalate(@PathVariable entranceId: UUID, @RequestBody body: EscalateRequest, signedIn: JwtAuthenticationToken?): ResponseEntity<EscalationRecorded> {
        val interaction = requireNotNull(body.interactionId) { "the interaction to hand on is named" }
        return when (val done = escalations.escalate(who.of(signedIn), entranceId, interaction)) {
            is Escalated.Recorded -> ResponseEntity.status(if (done.created) HttpStatus.CREATED else HttpStatus.OK)
                .body(EscalationRecorded(done.id, interaction, done.created))
            Escalated.Unknown -> throw EscalationRefused(HttpStatus.NOT_FOUND, "PM-AI-011", "no interaction $interaction in entrance $entranceId")
            Escalated.NotTheirs -> throw EscalationRefused(HttpStatus.FORBIDDEN, "PM-AI-006", "only its asker hands an interaction to the manager")
        }
    }

    // Rule: PM-AI-011, PM-SEC-004, PM-PMC-005
    @GetMapping
    fun list(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<Escalation> =
        escalations.read(who.of(signedIn), entranceId).map(::view)

    // Rule: PM-AI-011, PM-SEC-004
    @PostMapping("/{escalationId}/read")
    fun markRead(@PathVariable entranceId: UUID, @PathVariable escalationId: UUID, signedIn: JwtAuthenticationToken?): ResponseEntity<EscalationMarked> =
        marked(escalationId, escalations.markRead(who.of(signedIn), entranceId, escalationId))

    // Rule: PM-AI-011, PM-SEC-004
    @PostMapping("/{escalationId}/close")
    fun close(
        @PathVariable entranceId: UUID, @PathVariable escalationId: UUID, @RequestBody body: CloseEscalationRequest, signedIn: JwtAuthenticationToken?,
    ): ResponseEntity<EscalationMarked> {
        val reason = requireNotNull(body.reason?.trim()?.takeIf { it.isNotEmpty() && it.length <= CLOSE_REASON_MAX }) {
            "a close states its reason, in at most $CLOSE_REASON_MAX characters"
        }
        return marked(escalationId, escalations.close(who.of(signedIn), entranceId, escalationId, reason))
    }

    private fun marked(escalationId: UUID, created: Boolean?): ResponseEntity<EscalationMarked> {
        created ?: throw NoSuchElementException("no escalation $escalationId in this entrance")
        return ResponseEntity.status(if (created) HttpStatus.CREATED else HttpStatus.OK).body(EscalationMarked(escalationId, created))
    }

    private fun view(r: EscalationRow) = Escalation(
        r.id, r.interactionId, r.capability.name, r.question, r.escalatedByIssuer, r.escalatedBySubject, r.escalatedAt, r.readAt, r.closedAt, r.closeReason,
    )

    @ExceptionHandler(EscalationRefused::class)
    fun onRefused(e: EscalationRefused): ResponseEntity<Map<String, String>> =
        ResponseEntity.status(e.status).body(mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId))

    /** An escalation not of this entrance. Its status is annotated, so the published contract names the 404. */
    // Rule: PM-AI-011
    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to "PM-AI-011")

    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}

/** An escalation refused or not found, naming the rule. */
class EscalationRefused(val status: HttpStatus, val ruleId: String, message: String) : RuntimeException(message)
