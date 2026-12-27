package zues.app.agent

import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import zues.app.EntranceScope
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import zues.app.agent.internal.Atomically
import zues.app.agent.internal.Guarded
import zues.app.agent.internal.Interaction
import zues.app.agent.internal.InteractionWriter
import zues.app.agent.internal.OutputGuard
import zues.app.agent.internal.ProposalWriter
import zues.app.agent.internal.RuleCatalogue
import zues.app.agent.internal.Verdict
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/**
 * The one dispatcher every capability runs through (ADR-016 §2.3). It takes the class in force for the entrance on the
 * request's legal day — the registry's, or a stricter one recorded in agent.capability_class_log, never a looser one —
 * and refuses: PROHIBITED always; from HUMAN_RELEASE anything but a proposal. It will not start beside a handler of a
 * PROHIBITED capability, nor beside two handlers of one. A proposal is stored here and nowhere else (agent.proposal), so
 * what the dispatcher refuses writes nothing. Every output passes the guard before it leaves (ADR-016 §2.5), and every
 * dispatch in the asking person's one entrance is logged in agent.interaction, refused and blocked ones too (§2.7).
 */
@Service
class CapabilityDispatcher(
    handlers: List<CapabilityHandler>,
    private val classes: CapabilityClassesInForce,
    private val clock: Clock,
    private val proposals: ProposalWriter,
    private val catalogue: RuleCatalogue,
    private val interactions: InteractionWriter,
    private val port: ModelPort,
    private val atomically: Atomically,
    private val guard: OutputGuard = OutputGuard(),
) {

    @Autowired
    constructor(
        handlers: ObjectProvider<CapabilityHandler>, classes: CapabilityClassesInForce, clock: Clock, proposals: ProposalWriter,
        catalogue: RuleCatalogue, interactions: InteractionWriter, port: ObjectProvider<ModelPort>, transactions: PlatformTransactionManager,
    ) : this(
        handlers.orderedStream().toList(), classes, clock, proposals, catalogue, interactions, port.getIfAvailable { OffModel },
        TransactionTemplate(transactions).let { tx -> Atomically { work -> tx.execute { work() }!! } },
    )

    private val handlers: Map<Capability, CapabilityHandler>

    init {
        // Rule: PM-AI-003 — a PROHIBITED entry has no handler (ADR-009 §2.1: absence first)
        val prohibited = handlers.filter { it.capability.cls == CapabilityClass.PROHIBITED }.map { it.capability }
        check(prohibited.isEmpty()) { "a PROHIBITED capability has no handler: $prohibited" }
        val twice = handlers.groupBy { it.capability }.filterValues { it.size > 1 }.keys
        check(twice.isEmpty()) { "one handler per capability: $twice" }
        this.handlers = handlers.associateBy { it.capability }
    }

    /**
     * The class in force today in Sofia — the dispatcher's own clock, never a day the caller names, so no call can step
     * back past a demotion: the registry's class, unless the entrance recorded a stricter one.
     */
    // Rule: PM-AI-003
    fun classInForce(entranceId: UUID, capability: Capability): CapabilityClass {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        val recorded = classes.recorded(entranceId, capability, today)
        return if (recorded != null && recorded.atLeastAsStrictAs(capability.cls)) recorded else capability.cls
    }

    /** One dispatch's evidence as it happens: the prompt the handler sent, what it produced, and the guard's finding. */
    private class Trace(private val port: ModelPort) : Model {
        var prompt: String? = null
        var output: Output? = null
        var verdict = Verdict.NOT_RUN

        override fun complete(prompt: String): String? {
            check(this.prompt == null) { "one model call per interaction" }
            this.prompt = prompt
            return port.complete(prompt)
        }
    }

    // Rule: PM-AI-007 — every dispatch in the asking person's one entrance is evidence, whatever came of it: kept in the
    // transaction that stores its proposal, so no proposal stands without its interaction; a failure is kept too
    fun dispatch(request: CapabilityRequest): Dispatched {
        val cls = classInForce(request.entranceId, request.capability)
        val trace = Trace(port)
        val scope = EntranceScope.current()
        // out of that one scope there is no entrance to keep it under: the refusal is the only trace (PM-AI-006)
        if (scope !is EntranceScope.Entrances || scope.ids != setOf(request.entranceId)) return decide(request, cls, trace)
        return try {
            atomically.run { decide(request, cls, trace).also { interactions.write(evidence(request, cls, trace, it)) } }
        } catch (e: RuntimeException) {
            val output = trace.output.takeIf { trace.verdict != Verdict.NOT_RUN }
            runCatching {
                interactions.write(Interaction(request, cls, trace.prompt, port.identity, output, trace.verdict, "failed: ${e.javaClass.name}", null, null))
            }.exceptionOrNull()?.let(e::addSuppressed)
            throw e
        }
    }

    private fun evidence(request: CapabilityRequest, cls: CapabilityClass, trace: Trace, dispatched: Dispatched): Interaction {
        val (reason, released, proposalId) = when (dispatched) {
            is Dispatched.Done -> Triple(null, dispatched.output.text, dispatched.proposalId)
            is Dispatched.Refused -> Triple(dispatched.reason, dispatched.answer, null)
        }
        return Interaction(request, cls, trace.prompt, port.identity, trace.output, trace.verdict, reason, released, proposalId)
    }

    // Rule: PM-AI-003, PM-AI-001, PM-AI-002, PM-AI-004, PM-AI-005, PM-AI-006, PM-AI-008, PM-AI-009, PM-AI-012, PM-LAW-009
    private fun decide(request: CapabilityRequest, cls: CapabilityClass, trace: Trace): Dispatched {
        val rules = request.capability.rules
        if (cls == CapabilityClass.PROHIBITED) return Dispatched.Refused(cls, rules, "prohibited: the agent never does this")
        val handler = handlers[request.capability] ?: return Dispatched.Refused(cls, rules, "not built")
        // Rule: PM-AI-006 — it runs as the asking person, in a scope of that one entrance: never a system's, never a firm's,
        // so neither its reads nor a proposal it writes are anyone else's. The scope is read here, never made (AgentBoundaryTest).
        val scope = EntranceScope.current()
        if (scope !is EntranceScope.Entrances || scope.ids != setOf(request.entranceId)) {
            return Dispatched.Refused(cls, listOf("PM-AI-006"), "the agent runs only in the asking person's one entrance")
        }
        // Rule: PM-AI-005 — nothing to say (the model off included): "that is not in this building's records"
        val output = handler.handle(request, trace)
            ?: return Dispatched.Refused(cls, listOf("PM-AI-005"), "no output: that is not in this building's records", NOT_IN_RECORDS)
        trace.output = output
        // Rule: PM-AI-004, PM-AI-009 — a numeral no slot, record figure or citation accounts for blocks it, a date the model
        // typed included: the person gets the not-in-records answer. Slots are filled for today in Sofia (PM-SYS-002).
        val guarded = guard.guard(output, toSofiaDate(clock.instant()))
        trace.verdict = if (guarded is Guarded.Passed) Verdict.PASSED else Verdict.BLOCKED
        if (guarded is Guarded.Blocked) return Dispatched.Refused(cls, listOf("PM-AI-004"), "blocked: ${guarded.reason}", NOT_IN_RECORDS)
        val released = when (output) {
            is Output.Answer -> output.copy(text = (guarded as Guarded.Passed).text)
            is Output.Proposal -> output.copy(text = (guarded as Guarded.Passed).text)
        }
        // Rule: PM-AI-005 — no grounding, no output — an answer or a draft: "that is not in this building's records", never a
        // reconstruction; and a rule is cited only if the catalogue in force has it
        if (released.grounding.isEmpty()) {
            return Dispatched.Refused(cls, listOf("PM-AI-005"), "no grounding: that is not in this building's records", NOT_IN_RECORDS)
        }
        val unknown = released.grounding.ruleIds.filterNot(catalogue::has)
        if (unknown.isNotEmpty()) return Dispatched.Refused(cls, listOf("PM-AI-005"), "cites rules the catalogue in force does not have: $unknown")
        // Rule: PM-AI-002 — under HUMAN_RELEASE the output is a proposal a named human releases, never the act itself
        if (cls == CapabilityClass.HUMAN_RELEASE && released !is Output.Proposal) {
            return Dispatched.Refused(cls, listOf("PM-AI-002") + rules, "human release: only a proposal, never an answer that is an act")
        }
        if (released !is Output.Proposal) return Dispatched.Done(cls, released)
        return Dispatched.Done(cls, released, proposals.write(request, released))
    }
}
