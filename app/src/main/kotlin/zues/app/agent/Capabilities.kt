package zues.app.agent

import java.time.LocalDate
import java.util.UUID

/**
 * The class of a capability (PM-AI-003, ADR-016 §2.3), from the loosest to the strictest. The order is the point: a
 * class recorded for an entrance may only be at or past the registry's, never before it.
 */
enum class CapabilityClass {
    /** May answer the person asking directly, and only with something that has no legal effect. */
    AUTONOMOUS,
    /** May only produce a proposal, which a named human releases (PM-AI-002); never an answer that is itself an act. */
    HUMAN_RELEASE,
    /** Named so it can be refused; it has no handler and never will (ADR-009 §2.1). */
    PROHIBITED;

    fun atLeastAsStrictAs(other: CapabilityClass): Boolean = ordinal >= other.ordinal
}

/**
 * The capability registry — the enforcement point (Rule: PM-AI-003). The class is a constructor argument, so an entry
 * without one does not compile: that is "adding a capability without a class fails the build". Each entry names the
 * rules it rests on. The classes are ADR-016 §2.3's, which the owner accepted (2026-12-26); nothing that produces a
 * document starts AUTONOMOUS. Versioned product policy, never inferred at runtime (ADR-009 §2).
 */
// Rule: PM-AI-003
enum class Capability(val cls: CapabilityClass, val rules: List<String>) {
    ANSWER_GROUNDED_QUESTION(CapabilityClass.AUTONOMOUS, listOf("PM-AI-005", "PM-AI-006")),
    EXPLAIN_COMPUTED_FIGURE(CapabilityClass.AUTONOMOUS, listOf("PM-AI-004")),
    DISPLAY_TALLY(CapabilityClass.AUTONOMOUS, listOf("PM-AI-012")),   // "It MAY compute and display a tally" — the assembly engine's

    DRAFT_NOTICE(CapabilityClass.HUMAN_RELEASE, listOf("PM-AI-002", "PM-AI-010")),
    DRAFT_MINUTES(CapabilityClass.HUMAN_RELEASE, listOf("PM-AI-002", "PM-AI-010")),
    DRAFT_DEBTOR_LETTER(CapabilityClass.HUMAN_RELEASE, listOf("PM-AI-002")),
    DRAFT_POSTING(CapabilityClass.HUMAN_RELEASE, listOf("PM-AI-008")),   // "It MAY only propose a draft posting for human release"
    DRAFT_TASK_TEXT(CapabilityClass.HUMAN_RELEASE, listOf("PM-AI-009")),   // "The model MAY draft the content of a task"
    DRAFT_RULE_AMENDMENT(CapabilityClass.HUMAN_RELEASE, listOf("PM-LAW-009")),   // the amended text and the migration note

    // Rule: PM-AI-001 — an office is held by a natural person or a registered trader
    HOLD_OFFICE(CapabilityClass.PROHIBITED, listOf("PM-AI-001")),
    // Rule: PM-AI-002, PM-LAW-009 — a release is a named human's act
    RELEASE_APPROVE_OR_PUBLISH(CapabilityClass.PROHIBITED, listOf("PM-AI-002", "PM-LAW-009")),
    // Rule: PM-AI-008 — no financial entry, no money moved, no issued charge altered
    POST_OR_MOVE_MONEY_OR_ALTER_CHARGE(CapabilityClass.PROHIBITED, listOf("PM-AI-008")),
    // Rule: PM-AI-009 — a due date comes from the temporal engine
    COMPUTE_DUE_DATE(CapabilityClass.PROHIBITED, listOf("PM-AI-009")),
    // Rule: PM-AI-012 — no decision, no ballot, no majority, no proxy
    VOTE_DECIDE_OR_HOLD_PROXY(CapabilityClass.PROHIBITED, listOf("PM-AI-012")),
}

/** The person the agent acts for (PM-AI-006): never absent, so a subject-less call cannot be written (ADR-016 §2.2). */
data class RequestingSubject(val issuer: String, val subject: String) {
    init { require(issuer.isNotBlank() && subject.isNotBlank()) { "the agent acts only on behalf of a named person" } }
}

/** One call of a capability: for whom and in which entrance. The day is the dispatcher's: today in Sofia. */
data class CapabilityRequest(val capability: Capability, val entranceId: UUID, val onBehalfOf: RequestingSubject, val input: String)

/** What a handler produced: an answer to the person asking, or a proposal a human must release. */
sealed interface Output {
    val text: String
    data class Answer(override val text: String) : Output
    data class Proposal(override val text: String) : Output
}

/** A capability's implementation. None exists for a PROHIBITED entry: the dispatcher will not start beside one. */
interface CapabilityHandler {
    val capability: Capability
    fun handle(request: CapabilityRequest): Output
}

/** The class recorded for an entrance (agent.capability_class_log), or null when none: then the registry's holds. */
fun interface CapabilityClassesInForce {
    fun recorded(entranceId: UUID, capability: Capability, on: LocalDate): CapabilityClass?
}

/** What the dispatcher returned: the output, or a refusal naming the class and the rule. */
sealed interface Dispatched {
    data class Done(val cls: CapabilityClass, val output: Output) : Dispatched
    data class Refused(val cls: CapabilityClass, val rules: List<String>, val reason: String) : Dispatched
}
