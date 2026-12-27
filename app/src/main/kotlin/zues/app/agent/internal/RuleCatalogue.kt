package zues.app.agent.internal

import org.springframework.stereotype.Component
import zues.app.law.ImpactIndex

/** The rule ids of the catalogue in force, which an output may cite (PM-AI-005). */
fun interface RuleCatalogue {
    fun has(ruleId: String): Boolean
}

/**
 * The catalogue the build shipped: law's impact index, generated from docs/rules.json on every build — a read
 * interface of `law` (AgentBoundaryTest.READ_INTERFACES), never a copy kept here.
 */
@Component
class ShippedRuleCatalogue : RuleCatalogue {
    private val ids: Set<String> by lazy { ImpactIndex.shipped.rules.map { it.id }.toSet() }

    // Rule: PM-AI-005 — cited only from the catalogue in force
    override fun has(ruleId: String): Boolean = ruleId in ids
}
