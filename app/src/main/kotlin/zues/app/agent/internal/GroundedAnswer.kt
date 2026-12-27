package zues.app.agent.internal

import org.springframework.stereotype.Component
import zues.app.UnitEntrance
import zues.app.agent.AgentCall
import zues.app.agent.Capability
import zues.app.agent.CapabilityHandler
import zues.app.agent.CapabilityRequest
import zues.app.agent.Grounding
import zues.app.agent.Output
import zues.app.agent.ReadRefused
import zues.app.identity_org.HouseRulesInForce
import zues.app.identity_org.MandateAnswer
import zues.app.money.MoneyReadForbidden
import zues.app.money.UnitStatements
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/**
 * A question answered from the entrance's own records (ADR-016 §2.6), read through their owners' published reads as the
 * asking person — never as the manager, never as the firm (PM-AI-006). The first retrieval is narrow: the statement of
 * the unit the question names, or else of the asker's own units, and the internal rules in force today. The model is
 * not asked: §2.9's minimisation is not built, so no record goes to any port. The answer is a fixed template that lists
 * what was read, says which reads were refused, and says it does not interpret the question; the dispatcher's guard
 * still runs on it. A refused read is kept in the interaction. Nothing read is the not-in-records answer (null).
 */
@Component
class GroundedAnswer(
    private val policy: Policy,
    private val statements: UnitStatements,
    private val houseRules: HouseRulesInForce,
    private val clock: Clock,
    private val units: UnitEntrance,
) : CapabilityHandler {
    override val capability = Capability.ANSWER_GROUNDED_QUESTION

    // Rule: PM-AI-005, PM-AI-006
    override fun handle(request: CapabilityRequest, call: AgentCall): Output? {
        val who = Asking(Login(request.onBehalfOf.issuer, request.onBehalfOf.subject), request.party)
        val entrance = request.entranceId
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        val gate = policy.decide(who, Action.ASK_AGENT, Resource.OfEntrance(entrance), today)
        if (!gate.allowed) throw ReadRefused(gate.ruleId, "the assistant is asked by those who hold a role in the entrance")
        // a unit the question names is one of this entrance's, or nothing is read at all: the registry holds it here or not
        request.about?.let { unit ->
            if (units.entranceOf(unit) != entrance) throw ReadRefused("PM-AI-006", "unit $unit is not in entrance $entrance")
        }
        val lines = mutableListOf<String>()
        val sources = mutableListOf<UUID>()
        val figures = mutableListOf<String>()
        val asked = request.about?.let(::listOf) ?: policy.rolesOf(who, entrance, today).flatMap { it.units }.distinct().sorted()
        for (unit in asked) {
            // a unit the question names and the person may not read is a refusal; one of their own they may not, withheld and said
            val statement = try { statements.read(unit, who) } catch (e: MoneyReadForbidden) {
                if (request.about != null) throw ReadRefused(e.ruleId, "the charges of unit $unit")
                call.withheld(e.ruleId, "the charges of unit $unit")
                lines += "— извлечение за ваш обект: нямате достъп до него"
                continue
            }
            for (line in statement.lines) {
                lines += "— извлечение за обект ${statement.unitId}: начисление ${line.chargeLineId}, период ${line.period}"
                sources += listOf(statement.unitId, line.chargeLineId)
                figures += line.period
            }
        }
        when (val rules = houseRules.inForce(who, entrance, today)) {
            is MandateAnswer.Done -> rules.value?.let {
                lines += "— правилник за вътрешния ред ${it.versionId}, в сила от ${it.inForceFrom}"
                sources += it.versionId
                figures += it.inForceFrom.toString()
            }
            is MandateAnswer.Refused -> {
                call.withheld(rules.ruleId, "the internal rules of entrance $entrance")
                lines += "— правилникът за вътрешния ред: нямате достъп до него"
            }
        }
        call.retrieved(sources)
        if (sources.isEmpty()) return null
        return Output.Answer((listOf(HEADER) + lines + LIMIT).joinToString("\n"), Grounding(sources.distinct(), emptyList()), figures.distinct())
    }

    private companion object {
        const val HEADER = "В документите на тази етажна собственост, които можете да четете, са:"
        /** With the model off nothing reads the question: the answer is the records the person may see, not a reply to it. */
        const val LIMIT = "Това са записите, които мога да покажа; не тълкувам въпроса."
    }
}
