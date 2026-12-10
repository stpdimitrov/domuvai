package zues.app.assembly

import org.springframework.stereotype.Component
import zues.app.identity_org.DelegationDecisions
import java.util.UUID

/**
 * Identity's [DelegationDecisions] port, answered from the published [GaDecisions] (ADR-003): a passed sitting decision
 * of this entrance taken under the delegation item. Passed is exactly what [GaDecisions.passed] answers.
 */
@Component
class DelegationDecisionsAdapter(private val decisions: GaDecisions) : DelegationDecisions {
    // Rule: PM-GOV-010
    // Rule: PM-PMC-004
    override fun delegates(entranceId: UUID, decisionId: String): Boolean = decisions.itemType(entranceId, decisionId) == DELEGATION

    private companion object {
        /** The agenda item type the law's delegation majority is bound to (GOV-10a). */
        const val DELEGATION = "PM_DELEGATION"
    }
}
