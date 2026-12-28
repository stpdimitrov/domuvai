package zues.app.agent

import java.time.Instant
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

/**
 * One call of a capability: for whom and in which entrance. The day is the dispatcher's: today in Sofia. [party] is the
 * registered party the api's own record ties [onBehalfOf]'s login to — never a value the caller supplies — and [about] a
 * record the question names (a unit), which is only ever read as the asking person may read it (PM-AI-006).
 */
data class CapabilityRequest(
    val capability: Capability,
    val entranceId: UUID,
    val onBehalfOf: RequestingSubject,
    val input: String,
    val party: UUID? = null,
    val about: UUID? = null,
)

/**
 * A read the owning module refused the asking person, by [ruleId] (PM-AI-006): the handler stops, and the dispatcher
 * answers with a refusal that is kept in agent.interaction — the audit entry — even where a manager could read it.
 */
class ReadRefused(val ruleId: String, val what: String) : RuntimeException("refused by $ruleId: $what")

/**
 * What an output cites (PM-AI-005): the entrance's own records by id, and rule ids of the catalogue in force. Empty is
 * allowed to be said, so the dispatcher can refuse it: no grounding, no proposal — never a plausible reconstruction.
 */
data class Grounding(val sourceIds: List<UUID>, val ruleIds: List<String>) {
    init { require(ruleIds.all { RULE_ID.matches(it) }) { "a rule is cited by its id: $ruleIds" } }

    fun isEmpty(): Boolean = sourceIds.isEmpty() && ruleIds.isEmpty()

    /** The basis as stored: sorted, without repeats, so one grounding has one hash. Ids and rule ids need no escaping. */
    fun canonical(): String =
        """{"rules":[${ruleIds.distinct().sorted().joinToString(",") { "\"$it\"" }}],"sources":[${sourceIds.distinct().sorted().joinToString(",") { "\"$it\"" }}]}"""

    private companion object { val RULE_ID = Regex("^PM-[A-Z]+-\\d{3}$") }
}

/**
 * What a handler produced: an answer to the person asking, or a proposal a human must release. A legal value is written
 * as a slot, `{{rule:PM-GA-013:GA_POSTPONE_MINUTES}}` — the rule and its constant's code — never as digits; the guard
 * fills it from zues.law (ADR-016 §2.5). [figures] are the values the handler fetched from the entrance's records (an
 * amount, a share of ideal parts, a stored date): the only other numerals the text may hold, beside its citations.
 */
sealed interface Output {
    val text: String
    /** What it cites (PM-AI-005) — an answer as much as a draft. */
    val grounding: Grounding
    val figures: List<String>
    data class Answer(override val text: String, override val grounding: Grounding, override val figures: List<String> = emptyList()) : Output

    /** A draft of [targetKind] (e.g. `assembly.notice`) whose owning module offers its release (ADR-016 §2.4). */
    data class Proposal(
        override val text: String,
        val targetKind: String,
        override val grounding: Grounding,
        override val figures: List<String> = emptyList(),
    ) : Output {
        init {
            require(text.isNotBlank()) { "a proposal has content" }
            require(TARGET_KIND.matches(targetKind)) { "a target kind is <module>.<kind>: $targetKind" }
        }
        private companion object { val TARGET_KIND = Regex("^[a-z][a-z_]*\\.[a-z][a-z_]*$") }
    }
}

/**
 * A capability's implementation. None exists for a PROHIBITED entry: the dispatcher will not start beside one. It may
 * ask the model once through [AgentCall]; null — nothing to say, the model off included — is the not-in-records answer (PM-AI-005).
 */
interface CapabilityHandler {
    val capability: Capability
    fun handle(request: CapabilityRequest, call: AgentCall): Output?
}

/** The class recorded for an entrance (agent.capability_class_log), or null when none: then the registry's holds. */
fun interface CapabilityClassesInForce {
    fun recorded(entranceId: UUID, capability: Capability, on: LocalDate): CapabilityClass?
}

/** A dispatch and the agent.interaction row that keeps it. */
data class Kept(val dispatched: Dispatched, val interactionId: UUID)

/** A dispatch that failed, once its failure was kept as [interactionId]: what [CapabilityDispatcher.kept] throws. */
class DispatchFailed(val interactionId: UUID, override val cause: RuntimeException) : RuntimeException(cause.message, cause)

/** What the dispatcher returned: the output, or a refusal naming the class and the rule. */
sealed interface Dispatched {
    /** [proposalId] names the stored proposal when the output is one (agent.proposal), and is null for an answer. */
    data class Done(val cls: CapabilityClass, val output: Output, val proposalId: UUID? = null) : Dispatched
    /** [answer] is what the person is told, when it is the fixed [NOT_IN_RECORDS] sentence rather than a refusal of the call. */
    data class Refused(val cls: CapabilityClass, val rules: List<String>, val reason: String, val answer: String? = null) : Dispatched
}

/**
 * Raised once a proposal is stored, in the same transaction: the outbox (the event publication registry) delivers it to
 * the owning module of [targetKind]. The entrance and the catalogue version ride in the envelope (docs/events).
 * [contentHash] is the hash as stored, keyed under the entrance's key when [hashKeyed] (PM-SEC-010); the port reads the
 * plain one. An event raised before carries the plain SHA-256, and no [hashKeyed].
 */
data class ProposalCreated(
    val proposalId: UUID,
    val entranceId: UUID,
    val capability: Capability,
    val targetKind: String,
    val contentHash: String,
    val basisHash: String,
    val engineVersion: String,
    val hashKeyed: Boolean = false,
)

/** A stored proposal as the owning modules read it (ADR-016 §2.4 step 2). [content] is the exact text; [contentHash] its SHA-256. */
data class StoredProposal(
    val id: UUID,
    val entranceId: UUID,
    val capability: Capability,
    val targetKind: String,
    val content: String,
    val contentHash: String,
    val grounding: Grounding,
    val requestedBy: RequestingSubject,
    val createdAt: Instant,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
)

/** The agent's published read of proposals, within the asking scope — row-level security hides another entrance's. */
interface Proposals {
    fun find(proposalId: UUID): StoredProposal?

    /** The entrance's proposals of [targetKind] whose grounding cites the record [sourceId], in the asking scope. */
    fun citing(entranceId: UUID, targetKind: String, sourceId: UUID): List<StoredProposal>
}

/**
 * Raised when a capability is demoted in an entrance (PM-AI-014, ADR-016 §2.8), in the transaction that adds its
 * agent.capability_class_log row [classLogId]: the owner's notice, through the outbox. [cls] is in force from
 * [inForceFrom]; [corrected] of [released] releases since the window opened, for the model named, passed
 * [correctionThreshold] over [window]. One way: nothing raises the reverse. [capability] and [cls] are the names of a
 * [Capability] and a [CapabilityClass], as strings: this record is the one agent class another module may name
 * (PM-AI-013, ProcessingModeTest).
 */
data class CapabilityDemoted(
    val classLogId: UUID,
    val entranceId: UUID,
    val capability: String,
    val cls: String,
    val inForceFrom: LocalDate,
    val modelProvider: String,
    val modelId: String,
    val modelVersion: String,
    val released: Int,
    val corrected: Int,
    val correctionThreshold: String,
    val window: String,
    val engineVersion: String,
)
