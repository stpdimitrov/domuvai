package zues.app.assembly

import org.springframework.stereotype.Component
import zues.app.registry.BindingDecision
import zues.app.registry.BindingDecisions
import zues.app.registry.DecisionSource
import zues.kernel.toSofiaDate
import java.time.LocalDate
import java.util.UUID

/** The assembly's published answer on its decisions. Money depends on this port, never on `assembly`'s tables (ADR-003). */
interface GaDecisions {
    /**
     * Whether [decisionId] names a decision the general assembly of [entranceId] took and that stands as passed — taken
     * at a sitting, or recorded from a paper protocol. Standing PROVISIONAL counts (the owner's answer on #326,
     * 2026-10-31); an unknown id, another entrance's and anything that is no decision's id answer the same.
     */
    fun passed(entranceId: UUID, decisionId: String): Boolean
}

/**
 * Once an item's absentee ballots are merged its outcome is the merged decision's, whichever of the two ids is asked
 * after (PM-VOTE-013). A paper decision claims no tally: being recorded is what it has to show (DEC-01). Nothing records
 * an annulment yet, so no decision holds ANNULLED today; the column allows it and this refuses it.
 */
@Component
class GaDecisionsAdapter(
    private val decisions: DecisionRepository,
    private val merged: MergedDecisionRepository,
    private val paper: PaperDecisionRepository,
) : GaDecisions {
    // Rule: PM-FEE-012
    // Rule: PM-VOTE-013
    override fun passed(entranceId: UUID, decisionId: String): Boolean {
        val id = uuidOf(decisionId) ?: return false
        val merge = merged.findById(id).orElse(null)
        val decision = decisions.findById(merge?.supersedes ?: id).orElse(null)
            ?: return paper.findById(id).filter { it.entranceId == entranceId }.isPresent
        val outcome = (merge ?: merged.findBySupersedes(decision.id))?.outcome ?: decision.outcome
        return decision.entranceId == entranceId && decision.status != ANNULLED && outcome == PASSED
    }

    /** The id as a line keeps it: [UUID.fromString] also takes a shortened or upper-case spelling of a stored one. */
    private fun uuidOf(id: String): UUID? = runCatching { UUID.fromString(id) }.getOrNull()?.takeIf { it.toString() == id }

    private companion object {
        const val PASSED = "PASSED"
        const val ANNULLED = "ANNULLED"
    }
}

/**
 * Registry's [BindingDecisions] port, answered from assembly's own tables (ADR-003): every item closed at a sitting —
 * an absentee merge's outcome in place of the sitting's (PM-VOTE-013) — and every decision recorded from a paper
 * protocol. In force is exactly what [GaDecisions.passed] answers, so the two can never disagree.
 */
@Component
class BindingDecisionsAdapter(
    private val decisions: DecisionRepository,
    private val merged: MergedDecisionRepository,
    private val agenda: AgendaItemRepository,
    private val paper: PaperDecisionRepository,
    private val standing: GaDecisions,
) : BindingDecisions {
    // Rule: PM-ORG-012
    // Rule: PM-VOTE-013
    // ponytail: one standing lookup per decision; batch it if an entrance's history grows past a few hundred
    override fun of(entranceId: UUID): List<BindingDecision> {
        val sitting = decisions.findByEntranceId(entranceId)
        val texts = agenda.findAllById(sitting.map { it.agendaItemId }).associate { it.id to it.text }
        val mergedOutcome = merged.findByEntranceId(entranceId).associate { it.supersedes to it.outcome }
        return sitting.map {
            BindingDecision(
                it.id, LocalDate.parse(toSofiaDate(it.decidedAt)), texts.getValue(it.agendaItemId), DecisionSource.SITTING,
                adopted = (mergedOutcome[it.id] ?: it.outcome) == "PASSED", inForce = standing.passed(entranceId, it.id.toString()),
            )
        } + paper.findByEntranceIdOrderByProtocolDateDescRecordedAtDesc(entranceId).map {
            BindingDecision(it.id, it.protocolDate, it.decisionText, DecisionSource.PAPER, adopted = true, inForce = standing.passed(entranceId, it.id.toString()))
        }
    }
}
