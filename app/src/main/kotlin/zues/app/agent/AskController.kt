package zues.app.agent

import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.policy.WhoIsAsking
import java.util.UUID

/** A question to the entrance's assistant, and the unit it is about if it names one — read only as the asker may read it. */
data class AskRequest(val question: String? = null, val unitId: UUID? = null)

/**
 * What the person is told, and what it rests on (PM-AI-005). [grounded] means only that records were read and are cited —
 * with the model off the question is not interpreted, and the answer says so; false is the not-in-records sentence.
 */
data class AgentAnswer(
    val answer: String,
    val grounded: Boolean,
    val sourceIds: List<UUID>,
    val ruleIds: List<String>,
    /** The agent.interaction row this answer is kept as: what [AgentDisclosure.escalation] hands on. */
    val interactionId: UUID,
    val disclosure: AgentDisclosure,
)

/**
 * What every answer says of itself (PM-AI-011 ⚠): it comes from an automated assistant, and here is the route to the
 * entrance's human manager. Machine-readable, so a client shows it however counsel settles the form.
 */
data class AgentDisclosure(val automated: Boolean, val text: String, val escalation: EscalationRoute)

/** The request that hands this interaction to the manager: POST [path] with [interactionId]. */
data class EscalationRoute(val method: String, val path: String, val interactionId: UUID)

/**
 * The disclosure's one wording. TODO(legal): PM-AI-011 — the rule's source (EU AI Act art. 50) and the form the disclosure
 * must take are unconfirmed (ADR-016 §7.2); this is the strictest reading: on every answer, never only the first.
 */
const val AGENT_DISCLOSURE: String =
    "Отговаря автоматизиран асистент, не човек. Можете да предадете въпроса на управителя на етажната собственост."

/** What every answer, and every refusal or failure kept as an interaction, says of itself (PM-AI-011). */
// Rule: PM-AI-011
fun disclosure(entranceId: UUID, interactionId: UUID): AgentDisclosure =
    AgentDisclosure(true, AGENT_DISCLOSURE, EscalationRoute("POST", "/api/agent/entrances/$entranceId/escalations", interactionId))

/** The answer the person is given, disclosing the assistant and the route to the manager on every one (PM-AI-011). */
// Rule: PM-AI-011
fun disclosed(entranceId: UUID, kept: Kept, answer: String, grounding: Grounding?): AgentAnswer =
    AgentAnswer(
        answer, grounding != null, grounding?.sourceIds.orEmpty(), grounding?.ruleIds.orEmpty(), kept.interactionId,
        disclosure(entranceId, kept.interactionId),
    )

/**
 * The agent's one HTTP entry (ADR-016 §2.6): a grounded answer from the entrance's own records, AUTONOMOUS. The person
 * it acts for is the sign-in's issuer and subject, and the party the api's record ties them to — never the body
 * (PM-AI-006). Every call runs through the dispatcher, so every call is kept in agent.interaction (PM-AI-007).
 */
@RestController
@RequestMapping("/api/agent/entrances/{entranceId}")
class AskController(private val dispatcher: CapabilityDispatcher, private val who: WhoIsAsking) {

    // Rule: PM-AI-005, PM-AI-006, PM-AI-007, PM-AI-011
    @PostMapping("/ask")
    fun ask(@PathVariable entranceId: UUID, @RequestBody body: AskRequest, signedIn: JwtAuthenticationToken?): AgentAnswer {
        val question = body.question?.trim().orEmpty()
        require(question.isNotEmpty()) { "a question is asked in words" }
        val asking = who.of(signedIn)
        val login = asking.login ?: throw AgentRefused("PM-AI-006", "the agent acts only on behalf of a signed-in person")
        val request = CapabilityRequest(
            Capability.ANSWER_GROUNDED_QUESTION, entranceId, RequestingSubject(login.issuer, login.subject), question,
            party = asking.party, about = body.unitId,
        )
        val kept = try { dispatcher.kept(request) } catch (e: DispatchFailed) { throw AgentFailed(disclosure(entranceId, e.interactionId), e) }
        return when (val dispatched = kept.dispatched) {
            is Dispatched.Done -> disclosed(entranceId, kept, dispatched.output.text, dispatched.output.grounding)
            is Dispatched.Refused -> dispatched.answer?.let { disclosed(entranceId, kept, it, null) }
                ?: throw AgentRefused(dispatched.rules.last(), dispatched.reason, disclosure(entranceId, kept.interactionId))
        }
    }

    /** Refused for this person → 403, naming the rule; the refusal is already in agent.interaction, and is disclosed as an answer is. */
    // Rule: PM-AI-011
    @ExceptionHandler(AgentRefused::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onRefused(e: AgentRefused): Map<String, Any> =
        mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId) +
            (e.disclosure?.let { mapOf("interactionId" to it.escalation.interactionId, "disclosure" to it) } ?: emptyMap())

    /** Failed, and kept as an interaction → 500, with the disclosure and the route to the manager (PM-AI-011). */
    // Rule: PM-AI-011
    @ExceptionHandler(AgentFailed::class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    fun onFailed(e: AgentFailed): Map<String, Any> =
        mapOf("error" to "the assistant failed", "interactionId" to e.disclosure.escalation.interactionId, "disclosure" to e.disclosure)

    /** No question → 400. */
    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}

/** The dispatcher refused the call for this person. */
class AgentRefused(val ruleId: String, message: String, val disclosure: AgentDisclosure? = null) : RuntimeException(message)

/** The dispatch failed after its failure was kept. */
class AgentFailed(val disclosure: AgentDisclosure, cause: Throwable) : RuntimeException(cause.message, cause)
