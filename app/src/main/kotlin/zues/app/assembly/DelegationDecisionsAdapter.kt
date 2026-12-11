package zues.app.assembly

import org.springframework.stereotype.Component
import zues.app.identity_org.DelegationDecisions
import java.util.UUID

/**
 * Identity's [DelegationDecisions] port, answered from the published [GaDecisions] (ADR-003): a passed sitting decision
 * or paper decision of this entrance taken under the delegation item. Passed is exactly what [GaDecisions.passed] answers.
 */
@Component
class DelegationDecisionsAdapter(private val decisions: GaDecisions) : DelegationDecisions {
    // Rule: PM-GOV-010
    // Rule: PM-PMC-004
    override fun delegates(entranceId: UUID, decisionId: String): Boolean = decisions.itemType(entranceId, decisionId) == DELEGATION_ITEM
}
