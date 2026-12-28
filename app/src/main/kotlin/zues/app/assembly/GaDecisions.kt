package zues.app.assembly

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonProperty
import org.springframework.stereotype.Component
import zues.app.registry.BindingDecision
import zues.app.registry.BindingDecisions
import zues.app.registry.DecisionSource
import zues.kernel.toSofiaDate
import java.math.BigDecimal
import java.time.Clock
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

    /**
     * The fund spending mark of [decisionId] (Rule: PM-FUND-006, PM-FUND-007): what the decision lets the fund be spent
     * on and, if it voted one, up to how much — for exactly the decisions [passed] answers true, and none for any other
     * or for a passed decision that carries no mark. Under a merged decision's id, its decision's mark (PM-VOTE-013),
     * and under either id the mark names the decision's canonical id ([SpendingMark.decisionId]): the sitting decision's.
     */
    fun spending(entranceId: UUID, decisionId: String): SpendingMark?

    /**
     * The remission mark of [decisionId] (Rule: PM-DEBT-010): the units whose debt the decision remits and, where it voted
     * one, a ceiling for each — for exactly the decisions [passed] answers true, none for any other or for a passed
     * decision that carries no mark. Under either id of a merged decision the mark names the canonical id (PM-VOTE-013).
     */
    fun remission(entranceId: UUID, decisionId: String): RemissionMark?

    /**
     * The standing authorisation of [decisionId] (Rule: PM-VOTE-009): the cap up to which the management board may decide
     * urgent repairs and non-deferrable expenses without a further meeting, the day the decision was taken and, where the
     * assembly set one, the last day it is valid — for exactly the decisions [passed] answers true that stand FINAL on
     * today's Sofia date, none for any other or for a passed decision that carries none. A sitting's decision is FINAL
     * once absent owners may no longer vote and annulment may no longer be sought ([standing]); a paper decision, as it
     * is recorded. While PROVISIONAL it answers none, so nothing urgent is signed off under it (the owner, 2026-12-09:
     * no urgent repair while provisional); [passed] still counts it (#326). [StandingAuthorisation.inForceOn] says whether
     * it authorises on a given day. Under either id of a merged decision it names the canonical id (PM-VOTE-013), and
     * spending is summed against the cap by that id.
     */
    fun standingAuthorisation(entranceId: UUID, decisionId: String): StandingAuthorisation?

    /**
     * Every standing authorisation of [entranceId] in force on [onDate] (Rule: PM-VOTE-009): of a passed decision, taken
     * on or before it, FINAL by it, valid through it — each under its canonical id once, the earliest taken first.
     */
    fun standingAuthorisations(entranceId: UUID, onDate: LocalDate): List<StandingAuthorisation>

    /**
     * The decision and its announcement (Rule: PM-DEBT-004), for an enforcement packet under чл. 410 ГПК: for exactly
     * the decisions [passed] answers true, none for any other. Under either id of a merged decision it names the
     * canonical id and answers the merged tally (PM-VOTE-013). The posting act — a sitting's protocol posting, or a paper
     * decision's (PM-GA-020) — is none where none is recorded; no electronic message stands for it (PM-SYS-013). The
     * packet, not this port, refuses to export without it.
     */
    fun announcement(entranceId: UUID, decisionId: String): DecisionAnnouncement?

    /**
     * The agenda item type [decisionId] was taken under (e.g. `PM_DELEGATION`, Rule: PM-GOV-010) — for exactly the
     * sitting decisions [passed] answers true, under either id of a merged one (PM-VOTE-013). A paper decision claims no
     * agenda item or tally (DEC-01): it answers the item type it states (PM-FEE-003), or `PM_DELEGATION` where it carries
     * a delegation mark (PM-PMC-004), and none otherwise — as anything [passed] answers false for.
     */
    fun itemType(entranceId: UUID, decisionId: String): String?

    /**
     * The law's majority [decisionId] is shown to have met for its [itemType] (Rule: PM-FEE-003), as its row's id such
     * as `RUNNING_COST_SPLIT@2023-09-29`: a sitting decision's, as its tally was counted against it; a paper decision's
     * only where the protocol states the ideal parts in favour — a typed record without them shows no majority met. None
     * for anything [itemType] answers none for, under either id of a merged decision (PM-VOTE-013).
     */
    fun itemMajority(entranceId: UUID, decisionId: String): String?

    /**
     * The agenda item a sitting of [entranceId] took [decisionId] on (Rule: PM-MNT-003) — passed or not, so a vote against
     * an item is told from an id the assembly does not know; under either id of a merged decision (PM-VOTE-013). None for
     * a paper decision (it claims no item, DEC-01), an annulled one, another entrance's or an unknown id.
     */
    fun agendaItem(entranceId: UUID, decisionId: String): UUID?

    /**
     * The correction that stands in place of [decisionId] (DEC-02, #398): where it names a paper decision of [entranceId]
     * that a correction supersedes, the id of the last correction of that chain — every answer above is that record's,
     * under its id; none for any other id. What was issued on the superseded record (a tariff version, a charge run)
     * stays as issued: this says its basis was superseded, so a manager can act.
     */
    fun supersededBy(entranceId: UUID, decisionId: String): String?
}

/** What fund monies may be spent on (Rule: PM-FUND-006) — the same three as a fund disbursement's purpose. */
enum class SpendingPurpose {
    /** works under чл. 48–49 ЗУЕС, and equipment */
    WORKS,
    /** a measure the building's technical passport requires */
    PASSPORT_MEASURE,
    /** another purpose the general assembly decided */
    GA_PURPOSE,
}

/**
 * A decision's fund spending mark, entered as its item is closed or its paper protocol is recorded, and never edited
 * (Rule: PM-FUND-006): the purpose, and a ceiling in EUR minor units only where the assembly voted one — optional, never
 * required (the owner on #539, 2026-12-05: "539 A no cap"). A ceiling is whole cents, more than nothing (PM-FEE-016).
 */
data class SpendingMark(
    val purpose: SpendingPurpose,
    val ceilingMinor: Long? = null,
    /**
     * The decision's canonical id, as [GaDecisions.spending] answers it (Rule: PM-VOTE-013): a sitting decision's own id
     * under it and under its absentee merge's, a paper decision's own. A ceiling is summed by it, so a split across the
     * two ids of one decision cannot pass it (PM-FUND-007). None on a mark as entered or shown; never on the wire.
     */
    @get:JsonIgnore val decisionId: String? = null,
) {
    init {
        require(ceilingMinor == null || ceilingMinor > 0) { "a spending ceiling is an amount in EUR cents, more than nothing (PM-FUND-006)" }
    }

    companion object {
        /** As a request sends it: a ceiling with a fraction of a cent is refused, never cut to a whole one (PM-FEE-016). */
        @JvmStatic
        @JsonCreator
        fun of(@JsonProperty("purpose") purpose: SpendingPurpose, @JsonProperty("ceilingMinor") ceilingMinor: BigDecimal?): SpendingMark =
            SpendingMark(purpose, ceilingMinor?.let { runCatching { it.longValueExact() }.getOrElse { _ -> throw IllegalArgumentException("a spending ceiling is whole EUR cents (PM-FEE-016)") } })
    }
}

/** A spending mark as its two columns keep it; none where no purpose is kept. */
internal fun markOf(purpose: String?, ceilingMinor: Long?): SpendingMark? = purpose?.let { SpendingMark(enumValueOf(it), ceilingMinor) }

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
    private val remissions: RemissionMarks,
    private val standing: StandingAuthorisations,
    private val agenda: AgendaItemRepository,
    private val postings: ProtocolPostingRepository,
    private val paperPostings: PaperProtocolPostingRepository,
    private val clock: Clock,
    private val rows: AssemblyRows,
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

    // Rule: PM-FUND-006
    // Rule: PM-FUND-007
    // Rule: PM-VOTE-013
    override fun spending(entranceId: UUID, decisionId: String): SpendingMark? {
        if (!passed(entranceId, decisionId)) return null
        val id = checkNotNull(uuidOf(decisionId))
        val taken = decisions.findById(merged.findById(id).orElse(null)?.supersedes ?: id).orElse(null)
        if (taken != null) return markOf(taken.spendingPurpose, taken.spendingCeilingMinor)?.copy(decisionId = taken.id.toString())
        val recorded = paper.latest(paper.findById(id).orElseThrow())   // a correction in its place (DEC-02)
        return markOf(recorded.spendingPurpose, recorded.spendingCeilingMinor)?.copy(decisionId = recorded.id.toString())
    }

    // Rule: PM-DEBT-010
    // Rule: PM-VOTE-013
    override fun remission(entranceId: UUID, decisionId: String): RemissionMark? {
        if (!passed(entranceId, decisionId)) return null
        val id = checkNotNull(uuidOf(decisionId))
        val taken = decisions.findById(merged.findById(id).orElse(null)?.supersedes ?: id).orElse(null)
        val canonical = taken?.id ?: paper.latest(paper.findById(id).orElseThrow()).id   // a correction in its place (DEC-02)
        val mark = if (taken != null) remissions.ofDecision(canonical) else remissions.ofPaper(canonical)
        return mark?.copy(decisionId = canonical.toString())
    }

    // Rule: PM-VOTE-009
    // Rule: PM-VOTE-013
    override fun standingAuthorisation(entranceId: UUID, decisionId: String): StandingAuthorisation? =
        standingAuthorisation(entranceId, decisionId, LocalDate.parse(toSofiaDate(clock.instant())))

    /** The standing authorisation of [decisionId] where its decision stands FINAL on [onDate]; none while PROVISIONAL. */
    // Rule: PM-VOTE-009
    // Rule: PM-VOTE-013
    private fun standingAuthorisation(entranceId: UUID, decisionId: String, onDate: LocalDate): StandingAuthorisation? {
        if (!passed(entranceId, decisionId)) return null
        val id = checkNotNull(uuidOf(decisionId))
        val taken = decisions.findById(merged.findById(id).orElse(null)?.supersedes ?: id).orElse(null)
        if (taken != null) {
            val mark = standing.ofDecision(taken.id) ?: return null
            val finalOn = finalOn(taken)
            if (finalOn == null || onDate.isBefore(finalOn)) return null   // PROVISIONAL on that day
            return mark.copy(decisionId = taken.id.toString(), takenOn = LocalDate.parse(toSofiaDate(taken.decidedAt)))
        }
        val recorded = paper.latest(paper.findById(id).orElseThrow())   // stands final as it is recorded; a correction in its place (DEC-02)
        return standing.ofPaper(recorded.id)?.copy(decisionId = recorded.id.toString(), takenOn = recorded.protocolDate)
    }

    /**
     * The day a sitting's [decision] stands FINAL, as the decision's own view says it ([standing]): after the absentee
     * window and the time to seek annulment, and on an item whose sitting held absentee voting only once its ballots are merged; none while that
     * day is not known — no protocol posted, or an eligible item not merged.
     */
    // Rule: PM-VOTE-013
    // Rule: PM-GA-023
    // Rule: PM-GA-017
    private fun finalOn(decision: Decision): LocalDate? {
        val decidedOn = toSofiaDate(decision.decidedAt)
        val posted = postings.findByAssemblyId(decision.assemblyId)?.postedOn
        val eligible = decision.absenteeHeld   // ballots await their merge only where the sitting held absentee voting (PM-GA-017)
        val mergedOn = if (eligible) merged.findBySupersedes(decision.id)?.let { toSofiaDate(it.mergedAt) } else null
        return standing(decidedOn, posted?.toString(), decidedOn, eligible, mergedOn).finalOn?.let(LocalDate::parse)
    }

    // Rule: PM-VOTE-009
    // Rule: PM-VOTE-013
    override fun standingAuthorisations(entranceId: UUID, onDate: LocalDate): List<StandingAuthorisation> {
        // a merge keeps its decision's id for the mark: asked by the sitting decision's id, each decision is answered once
        // a corrected paper decision is answered by its correction, once (DEC-02)
        val marked = standing.marked(decisions.findByEntranceId(entranceId).map { it.id }, uncorrected(paper.findByEntranceIdOrderByProtocolDateDescRecordedAtDesc(entranceId)).map { it.id })
        return marked.mapNotNull { standingAuthorisation(entranceId, it.toString(), onDate) }.filter { it.inForceOn(onDate) }
            .sortedWith(compareBy({ it.takenOn }, { it.decisionId }))
    }

    // Rule: PM-DEBT-004
    // Rule: PM-VOTE-013
    // Rule: PM-GA-020
    // Rule: PM-SYS-013
    // Rule: PM-GA-025
    override fun announcement(entranceId: UUID, decisionId: String): DecisionAnnouncement? {
        if (!passed(entranceId, decisionId)) return null
        val id = checkNotNull(uuidOf(decisionId))
        val merge = merged.findById(id).orElse(null)
        val taken = decisions.findById(merge?.supersedes ?: id).orElse(null)
        if (taken == null) {
            val recorded = paper.latest(paper.findById(id).orElseThrow())   // a correction in its place, with its own posting (DEC-02)
            val posted = paperPostings.findByPaperDecisionId(recorded.id)?.takeIf { it.entranceId == entranceId }
                ?.let { PostingAct(it.postedOn, it.place, it.postedBy, it.recordedAt) }   // the recorded act, never a message (PM-SYS-013)
            return DecisionAnnouncement(recorded.id.toString(), rows.decisionText(recorded), recorded.protocolDate, null, recorded.protocolRef, posted, recorded.statedTerm)
        }
        val counted = merge ?: merged.findBySupersedes(taken.id)
        val tally = RecordedTally(
            taken.majorityRuleId, taken.denominator, taken.comparison, taken.thresholdPct,
            counted?.represented ?: taken.represented, counted?.tallyFor ?: taken.tallyFor, counted?.tallyAgainst ?: taken.tallyAgainst,
            counted?.tallyAbstain ?: taken.tallyAbstain, merged = counted != null, basisHash = counted?.basisHash ?: taken.basisHash,
        )
        val posting = postings.findByAssemblyId(taken.assemblyId)?.takeIf { it.entranceId == entranceId }
            ?.let { PostingAct(it.postedOn, it.place, it.postedBy, it.recordedAt) }
        val text = rows.itemText(agenda.findById(taken.agendaItemId).orElseThrow())
        return DecisionAnnouncement(taken.id.toString(), text, LocalDate.parse(toSofiaDate(taken.decidedAt)), tally, null, posting, taken.statedTerm)
    }

    // Rule: PM-GOV-010
    // Rule: PM-PMC-004
    // Rule: PM-VOTE-013
    // Rule: PM-FEE-002
    // Rule: PM-FEE-003
    // Rule: PM-VOTE-004
    override fun itemType(entranceId: UUID, decisionId: String): String? {
        if (!passed(entranceId, decisionId)) return null
        val id = uuidOf(decisionId) ?: return null
        val taken = decisions.findById(merged.findById(id).orElse(null)?.supersedes ?: id).orElse(null)
            // a paper decision: the type it states or its delegation mark, or none — a correction's in its place
            ?: return paper.latest(paper.findById(id).orElseThrow()).let { it.itemType ?: it.delegationMajorityRuleId?.let { DELEGATION_ITEM } }
        return agenda.findById(taken.agendaItemId).map { it.itemType }.orElse(null)
    }

    // Rule: PM-FEE-003
    // Rule: PM-VOTE-013
    override fun itemMajority(entranceId: UUID, decisionId: String): String? {
        if (itemType(entranceId, decisionId) == null) return null
        val id = checkNotNull(uuidOf(decisionId))
        val taken = decisions.findById(merged.findById(id).orElse(null)?.supersedes ?: id).orElse(null)
            // a paper decision: the type's majority only where the protocol states the parts that met it
            ?: return paper.latest(paper.findById(id).orElseThrow()).let { it.itemMajorityRuleId?.takeIf { _ -> it.itemForParts != null } }
        return taken.majorityRuleId
    }

    // Rule: PM-MNT-003
    // Rule: PM-VOTE-013
    override fun agendaItem(entranceId: UUID, decisionId: String): UUID? {
        val id = uuidOf(decisionId) ?: return null
        val taken = decisions.findById(merged.findById(id).orElse(null)?.supersedes ?: id).orElse(null) ?: return null
        return taken.agendaItemId.takeIf { taken.entranceId == entranceId && taken.status != ANNULLED }
    }

    // Rule: PM-SEC-004
    // Rule: PM-FEE-012
    override fun supersededBy(entranceId: UUID, decisionId: String): String? {
        val recorded = uuidOf(decisionId)?.let { paper.findById(it).orElse(null) }?.takeIf { it.entranceId == entranceId } ?: return null
        return paper.latest(recorded).takeIf { it.id != recorded.id }?.id?.toString()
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
    private val rows: AssemblyRows,
) : BindingDecisions {
    // Rule: PM-ORG-012
    // Rule: PM-VOTE-013
    // ponytail: one standing lookup per decision; batch it if an entrance's history grows past a few hundred
    override fun of(entranceId: UUID): List<BindingDecision> {
        val sitting = decisions.findByEntranceId(entranceId)
        val texts = agenda.findAllById(sitting.map { it.agendaItemId }).associate { it.id to rows.itemText(it) }
        val mergedOutcome = merged.findByEntranceId(entranceId).associate { it.supersedes to it.outcome }
        return sitting.map {
            BindingDecision(
                it.id, LocalDate.parse(toSofiaDate(it.decidedAt)), texts.getValue(it.agendaItemId), DecisionSource.SITTING,
                adopted = (mergedOutcome[it.id] ?: it.outcome) == "PASSED", inForce = standing.passed(entranceId, it.id.toString()),
            )
        } + uncorrected(paper.findByEntranceIdOrderByProtocolDateDescRecordedAtDesc(entranceId)).map {   // a correction in place of what it supersedes (DEC-02)
            BindingDecision(it.id, it.protocolDate, rows.decisionText(it), DecisionSource.PAPER, adopted = true, inForce = standing.passed(entranceId, it.id.toString()))
        }
    }
}
