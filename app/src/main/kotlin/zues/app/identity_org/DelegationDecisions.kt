package zues.app.identity_org

import java.util.UUID

/**
 * Whether [decisionId] names a decision the general assembly of [entranceId] took, that stands as passed, and that was
 * taken under the delegation item (Rule: PM-GOV-010, PM-PMC-004) — the decision a firm's mandate rests on. An unknown id,
 * another entrance's, a failed decision, another item's and a paper decision (which claims no item) all answer false.
 *
 * Declared here, answered by the assembly, which keeps the decisions: this module cannot depend on it, since the
 * assembly depends on this one (ADR-003: a cycle fails the boundary check).
 */
// Rule: PM-GOV-010
// Rule: PM-PMC-004
fun interface DelegationDecisions {
    fun delegates(entranceId: UUID, decisionId: String): Boolean
}
