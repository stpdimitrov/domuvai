package zues.app.agent

import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/**
 * The one dispatcher every capability runs through (ADR-016 §2.3). It takes the class in force for the entrance on the
 * request's legal day — the registry's, or a stricter one recorded in agent.capability_class_log, never a looser one —
 * and refuses: PROHIBITED always; from HUMAN_RELEASE anything but a proposal. It will not start beside a handler of a
 * PROHIBITED capability, nor beside two handlers of one.
 */
@Service
class CapabilityDispatcher(handlers: List<CapabilityHandler>, private val classes: CapabilityClassesInForce, private val clock: Clock) {

    @Autowired
    constructor(handlers: ObjectProvider<CapabilityHandler>, classes: CapabilityClassesInForce, clock: Clock) : this(handlers.orderedStream().toList(), classes, clock)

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

    // Rule: PM-AI-003, PM-AI-001, PM-AI-002, PM-AI-008, PM-AI-009, PM-AI-012, PM-LAW-009
    fun dispatch(request: CapabilityRequest): Dispatched {
        val cls = classInForce(request.entranceId, request.capability)
        val rules = request.capability.rules
        if (cls == CapabilityClass.PROHIBITED) return Dispatched.Refused(cls, rules, "prohibited: the agent never does this")
        val handler = handlers[request.capability] ?: return Dispatched.Refused(cls, rules, "not built")
        val output = handler.handle(request)
        // Rule: PM-AI-002 — under HUMAN_RELEASE the output is a proposal a named human releases, never the act itself
        if (cls == CapabilityClass.HUMAN_RELEASE && output !is Output.Proposal) {
            return Dispatched.Refused(cls, listOf("PM-AI-002") + rules, "human release: only a proposal, never an answer that is an act")
        }
        return Dispatched.Done(cls, output)
    }
}
