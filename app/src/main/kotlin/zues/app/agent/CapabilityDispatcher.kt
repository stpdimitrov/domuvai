package zues.app.agent

import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import zues.app.EntranceScope
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import zues.app.agent.internal.Atomically
import zues.app.agent.internal.DemotionSettings
import zues.app.agent.internal.Guarded
import zues.app.agent.internal.Interaction
import zues.app.agent.internal.Minimiser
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
    private val demotion: DemotionSettings,
    private val guard: OutputGuard = OutputGuard(),
    private val modes: ProcessingModesInForce = ProcessingModesInForce { _, _ -> ProcessingMode.OFF },
    private val providers: ProviderAgreementsInForce = ProviderAgreementsInForce { emptyList() },
) {

    @Autowired
    constructor(
        handlers: ObjectProvider<CapabilityHandler>, classes: CapabilityClassesInForce, clock: Clock, proposals: ProposalWriter,
        catalogue: RuleCatalogue, interactions: InteractionWriter, port: ObjectProvider<ModelPort>, transactions: PlatformTransactionManager,
        demotion: DemotionSettings, modes: ProcessingModesInForce, providers: ProviderAgreementsInForce,
    ) : this(
        handlers.orderedStream().toList(), classes, clock, proposals, catalogue, interactions, port.getIfAvailable { OffModel },
        TransactionTemplate(transactions).let { tx -> Atomically { work -> tx.execute { work() }!! } }, demotion, modes = modes, providers = providers,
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
     * back past a demotion: the registry's class, unless the entrance recorded a stricter one. While the demotion
     * threshold and window are unset, nothing runs AUTONOMOUS: it is HUMAN_RELEASE (ADR-016 §7.1).
     */
    // Rule: PM-AI-003, PM-AI-014
    fun classInForce(entranceId: UUID, capability: Capability): CapabilityClass {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        val recorded = classes.recorded(entranceId, capability, today)
        val cls = if (recorded != null && recorded.atLeastAsStrictAs(capability.cls)) recorded else capability.cls
        return if (cls == CapabilityClass.AUTONOMOUS && !demotion.isSet) CapabilityClass.HUMAN_RELEASE else cls
    }

    /**
     * One dispatch's evidence as it happens: what the handler retrieved, sent and was sent back, what it produced, the
     * guard's finding. The model is reached only as the entrance's [mode] admits, and only with the prompt minimised.
     */
    private class Trace(private val port: ModelPort, private val mode: ProcessingMode, private val covered: () -> Boolean) : AgentCall {
        var retrieved: List<UUID> = emptyList()
        var prompt: String? = null
        var reply: String? = null
        var output: Output? = null
        var verdict = Verdict.NOT_RUN

        override fun retrieved(sourceIds: Collection<UUID>) { retrieved = (retrieved + sourceIds).distinct().sorted() }

        /** The reads the owning modules refused this person on the way, kept beside whatever reason the dispatch ends with. */
        val withheld = mutableListOf<String>()
        override fun withheld(ruleId: String, what: String) { withheld += "withheld by $ruleId: $what" }

        private val named = mutableListOf<String>()
        override fun personal(values: Collection<String>) { check(prompt == null) { "named before the call" }; named += values }

        private var minimiser: Minimiser? = null
        /** A call the mode refused: the adapter's locality is not the one the entrance's mode admits. */
        var refused: String? = null
        var called = false

        // Rule: PM-AI-013 — OFF calls no port; any other mode only an adapter of the locality it admits; a mismatch calls
        // none and is kept. What a port is sent is minimised; its reply is re-filled here, before the handler reads it.
        override fun complete(prompt: String): String? {
            check(this.prompt == null) { "one model call per interaction" }
            val m = Minimiser(named).also { minimiser = it }
            this.prompt = m.minimise(prompt)
            val admitted = mode.admits() ?: return null
            if (port === OffModel) return null   // no adapter at all: nothing to refuse, nothing is sent
            if (port.locality != admitted) {
                refused = "processing mode $mode admits only a ${admitted.name.lowercase()} model, not ${port.identity.provider} (${port.locality ?: "unmarked"})"
                return null
            }
            // Rule: PM-AI-013 — an external adapter only under its own provider's processing agreement in force today:
            // a lapsed or missing one is a refusal, never a call
            if (admitted == Locality.EXTERNAL_EU && !covered()) {
                refused = "no processing agreement with ${port.identity.provider} is in force today"
                return null
            }
            called = true
            return port.complete(this.prompt!!).also { reply = it }?.let(m::refill)
        }

        // Rule: PM-AI-013 — the log keeps no personal value the minimiser knows: question, reply, output, reason and answer as tokens
        fun kept(request: CapabilityRequest, cls: CapabilityClass, identity: ModelIdentity, reason: String?, released: String?, proposalId: UUID?): Interaction {
            val m = minimiser ?: Minimiser(named)
            val shown = output.takeIf { verdict != Verdict.NOT_RUN }?.let {
                when (it) { is Output.Answer -> it.copy(text = m.minimise(it.text)); is Output.Proposal -> it.copy(text = m.minimise(it.text)) }
            }
            val question = request.input.takeIf { it.isNotBlank() }?.let(m::minimise)
            val masked = released?.let(m::minimise)
            return Interaction(
                request, cls, prompt, reply?.let(m::minimise), retrieved, if (prompt != null && !called) OffModel.identity else identity,
                shown, verdict, (listOfNotNull(reason, refused) + withheld).joinToString("; ").ifEmpty { null }?.let(m::minimise), masked, proposalId,
                question = question, tokenMapHash = m.mapHash(),
            )
        }
    }

    // Rule: PM-AI-007 — every dispatch is evidence, whatever came of it: kept in the transaction that stores its proposal,
    // so no proposal stands without its interaction; a failure, and a call out of its one entrance, each in one of its own
    fun dispatch(request: CapabilityRequest): Dispatched = try { kept(request).dispatched } catch (e: DispatchFailed) { throw e.cause }

    /** [dispatch], with the id of the agent.interaction row it was kept as — what its asker may escalate (PM-AI-011). */
    // Rule: PM-AI-007, PM-AI-011
    fun kept(request: CapabilityRequest): Kept {
        val cls = classInForce(request.entranceId, request.capability)
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        val trace = Trace(port, modes.inForce(request.entranceId, today)) {
            providers.inForce(today).any { it.locality == Locality.EXTERNAL_EU && it.provider == port.identity.provider }
        }
        val scope = EntranceScope.current()
        if (scope !is EntranceScope.Entrances || scope.ids != setOf(request.entranceId)) {
            // refused before any handler ran (PM-AI-006): a row with no content, which the policy admits in any scope
            return decide(request, cls, trace).let { Kept(it, interactions.writeApart(evidence(request, cls, trace, it))) }
        }
        var id: UUID? = null
        return try {
            atomically.run { decide(request, cls, trace).also { id = interactions.write(evidence(request, cls, trace, it)) } }.let { Kept(it, id!!) }
        } catch (e: RuntimeException) {
            val failed = runCatching { interactions.writeApart(trace.kept(request, cls, port.identity, "failed: ${e.javaClass.name}", null, null)) }
            failed.exceptionOrNull()?.let(e::addSuppressed)
            throw failed.getOrNull()?.let { DispatchFailed(it, e) } ?: e
        }
    }

    private fun evidence(request: CapabilityRequest, cls: CapabilityClass, trace: Trace, dispatched: Dispatched): Interaction =
        when (dispatched) {
            is Dispatched.Done -> trace.kept(request, cls, port.identity, null, dispatched.output.text, dispatched.proposalId)
            is Dispatched.Refused -> trace.kept(request, cls, port.identity, dispatched.reason, dispatched.answer, null)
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
        // Rule: PM-AI-006 — a read the owning module refuses this person is refused here too, and kept as evidence;
        // Rule: PM-AI-005 — nothing to say (the model off included): "that is not in this building's records"
        val output = try { handler.handle(request, trace) } catch (e: ReadRefused) {
            return Dispatched.Refused(cls, listOf("PM-AI-006", e.ruleId).distinct(), "refused the asking person by ${e.ruleId}: ${e.what}")
        }
        // Rule: PM-AI-013 — a call the entrance's mode refused ends the dispatch, whatever the handler made without it
        if (trace.refused != null) return Dispatched.Refused(cls, listOf("PM-AI-013"), "refused by the processing mode", NOT_IN_RECORDS)
        output ?: return Dispatched.Refused(cls, listOf("PM-AI-005"), "no output: that is not in this building's records", NOT_IN_RECORDS)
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
        // a record is cited only if a read returned it to this person in this dispatch — never one the handler names unread
        val unread = released.grounding.sourceIds.filterNot(trace.retrieved::contains)
        if (unread.isNotEmpty()) {
            return Dispatched.Refused(cls, listOf("PM-AI-005"), "cites records no read returned to the asking person: $unread", NOT_IN_RECORDS)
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
