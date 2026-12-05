package zues.app.registry

import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.WhoAsks
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/** Where a decision was taken: closed at a sitting, or recorded from a paper protocol. */
enum class DecisionSource { SITTING, PAPER }

/**
 * One GA decision as a new owner is shown it (Rule: PM-ORG-012): what was decided, on what day, where, whether it was
 * adopted and whether it stands. No tally, basis, party or custodian — another person's data (PM-SEC-002).
 */
data class BindingDecision(
    val id: UUID,
    val decidedOn: LocalDate,
    val text: String,
    val source: DecisionSource,
    val adopted: Boolean,
    val inForce: Boolean,
)

/**
 * The GA decisions of an entrance, every one the assembly keeps — the port registry reads them through. Assembly
 * implements it from its own tables; registry never reads them, and cannot import assembly, which depends on registry
 * (ADR-003: a cycle fails the boundary check).
 */
interface BindingDecisions {
    fun of(entranceId: UUID): List<BindingDecision>
}

/** The policy refused the reader → 403 naming the rule. */
class BindingDecisionsForbidden(val ruleId: String) : RuntimeException("an entrance's decisions are read by those who hold a role in it")

@Service
class BindingDecisionsRead(private val decisions: BindingDecisions, private val policy: Policy, private val clock: Clock) {
    /**
     * Every GA decision of the entrance, oldest first, each marked in force or not — what binds whoever holds a unit
     * there now. Roles follow titles (ADR-002), so a new owner reads it from the day their title is in force: that is
     * the surfacing on transfer. Asked of the policy before anything is read, so a refusal tells nothing of what is there.
     */
    // Rule: PM-ORG-012
    // Rule: PM-SEC-001
    fun of(entranceId: UUID, who: Asking): List<BindingDecision> {
        val decision = policy.decide(who, Action.READ_BINDING_DECISIONS, Resource.OfEntrance(entranceId), LocalDate.parse(toSofiaDate(clock.instant())))
        if (!decision.allowed) throw BindingDecisionsForbidden(decision.ruleId)
        return decisions.of(entranceId).sortedWith(compareBy({ it.decidedOn }, { it.id }))
    }
}

@RestController
class BindingDecisionsController(private val read: BindingDecisionsRead, private val who: WhoAsks) {
    /** The entrance's GA decisions, oldest first, in force marked (PM-ORG-012); 403 to anyone holding no role in it. */
    // Rule: PM-ORG-012
    // Rule: PM-SEC-001
    // Rule: PM-SEC-002
    @GetMapping("/api/registry/entrances/{entranceId}/binding-decisions")
    fun list(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<BindingDecision> = read.of(entranceId, who.of(signedIn))

    @ExceptionHandler(BindingDecisionsForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: BindingDecisionsForbidden): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId)
}
