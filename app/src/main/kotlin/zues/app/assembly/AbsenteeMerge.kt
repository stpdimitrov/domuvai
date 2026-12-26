package zues.app.assembly

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.registry.Holding
import zues.app.registry.Holdings
import zues.app.registry.TitleRole
import zues.kernel.KeyDecision
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.math.BigDecimal
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * An eligible item's decision with the absent owners' ballots merged in (Rule: PM-VOTE-013): it [supersedes] the
 * provisional one, which stays as it was stored. [represented] is what was present at the close plus the absent owners'
 * parts (the owner's, 2026-10-25); [basis] names the superseded decision and its hash, every vote and ballot counted, every
 * holding weighed present and every unit counted whole but for rounding, so it can be recomputed. Once per item; never edited.
 */
@Table("merged_decision")
data class MergedDecision(
    @Id val id: UUID,
    val entranceId: UUID,
    val assemblyId: UUID,
    val agendaItemId: UUID,
    val supersedes: UUID,
    val represented: BigDecimal,
    val tallyFor: BigDecimal,
    val tallyAgainst: BigDecimal,
    val tallyAbstain: BigDecimal,
    val outcome: String,            // PASSED | NOT_PASSED
    val basis: String,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val mergedAt: Instant,
    val mergedBy: UUID,
    val loginIssuer: String,
    val loginSubject: String,
    /** The keyed request that merged them (Rule: PM-SYS-014); none on a merge made before the write took a key. */
    val requestKeyId: UUID? = null,
)

interface MergedDecisionRepository : ListCrudRepository<MergedDecision, UUID> {
    fun findBySupersedes(decisionId: UUID): MergedDecision?
    fun findByEntranceId(entranceId: UUID): List<MergedDecision>
    fun findByRequestKeyId(requestKeyId: UUID): MergedDecision?
}

/**
 * The holdings a decision's basis names present at its close. One stored before the close re-weighed the register (#283)
 * names none: its represented share is the sitting's own weighing, whose basis names them after its first line.
 */
// Rule: PM-VOTE-013
internal fun presentAtTheClose(decisionBasis: String, sittingBasis: String): List<String> =
    decisionBasis.lines().filter { it.startsWith(PRESENT) }.map { it.removePrefix(PRESENT) }.ifEmpty { sittingBasis.lines().drop(1) }

/**
 * The represented share at the merge: the holdings [atTheClose] — the lines of the decision's basis, "party unit parts of
 * whole …" — and each absent owner's ballot (Rule: PM-GA-017), weighed together as the quorum is, against the book [owned]
 * of the sitting's day. A unit the book no longer has that day keeps the parts it was weighed with.
 */
// Rule: PM-GA-017
// Rule: PM-VOTE-013
fun representedWithBallots(atTheClose: List<String>, ballots: List<AbsenteeBallot>, owned: List<Holding>): Represented {
    val unitParts = owned.associate { it.unitId to BigDecimal(it.unitIdealParts) }
    val present = atTheClose.map { line ->
        val (party, unit, parts, _, whole) = line.split(" ")
        val unitId = UUID.fromString(unit)
        Part(UUID.fromString(party), unitId, BigDecimal(parts), unitParts[unitId] ?: BigDecimal(whole))
    }
    val absent = ballots.map {
        Part(it.partyId, it.unitId, it.weight, unitParts[it.unitId] ?: throw IllegalStateException("unit ${it.unitId} is not in the book on the sitting's day"))
    }
    return represented(present + absent, owned)
}

@Service
class AbsenteeMergeService(
    private val acts: AssemblyActs,
    private val assemblies: AssemblyRepository,
    private val agenda: AgendaItemRepository,
    private val sittings: SittingRepository,
    private val votes: VoteRepository,
    private val decisions: DecisionRepository,
    private val ballots: AbsenteeBallotRepository,
    private val merged: MergedDecisionRepository,
    private val holdings: Holdings,
    private val majorities: Majorities,
    private val aggregates: JdbcAggregateTemplate,
    private val keys: VoteRequestKeys,
    private val postings: ProtocolPostingRepository,
    private val executions: ExecutionTasks,
    private val clock: Clock,
) {
    /**
     * Merges the absentee ballots on [itemId] into its tally, by whoever runs the assembly (RECORD_VOTE, PM-SEC-001),
     * once day 7 has closed — "the tally reopens until day 7": the votes in effect and every ballot, against the majority
     * the item was bound to. Entered on an item whose sitting held absentee voting even with no ballot: it is what makes the item final.
     * Entered under [key] (PM-SYS-014): the same request under the same key stores nothing more and is answered with the
     * merge the first one made, even though the item is merged; the same key for another request or operation is an
     * [IdempotencyKeyReused]. Where the ballots would turn an item marked necessary and urgent into a rejection, the merge
     * is a [NecessaryNotRefusable] (PM-VOTE-008): nothing is stored, and the provisional decision stays as it was.
     */
    // Rule: PM-VOTE-013
    // Rule: PM-VOTE-008
    // Rule: PM-GA-017
    // Rule: PM-SEC-001
    // Rule: PM-SYS-014
    // Rule: PM-VOTE-006
    @Transactional
    fun merge(who: Asking, entranceId: UUID, assemblyId: UUID, itemId: UUID, key: String): Pair<Decision, MergedDecision> {
        val by = acts.runBy(who, entranceId, assemblyId, Action.RECORD_VOTE)
        val idempotencyKey = VoteRequestKeys.keyOf(key)   // a blank key is a 400, said once the policy has been asked
        assemblies.lock(assemblyId, entranceId) ?: throw NoSuchElementException("no assembly $assemblyId in entrance $entranceId")
        val asked = VoteRequestKeys.hash(assemblyId, itemId, by.party)
        when (val decided = keys.decide(entranceId, idempotencyKey, VoteRequestKeys.MERGE_ABSENTEE, asked)) {   // decided under the assembly's lock
            is KeyDecision.Replay -> {
                val first = checkNotNull(merged.findByRequestKeyId(UUID.fromString(decided.resultId))) { "the key's merge is kept" }
                return decisions.findById(first.supersedes).orElseThrow { IllegalStateException("the merge's provisional decision is kept") } to first
            }
            KeyDecision.Reused -> throw IdempotencyKeyReused("Idempotency-Key $key was used for another request (PM-SYS-014)")
            KeyDecision.Apply -> Unit
        }
        val item = agenda.findById(itemId).filter { it.assemblyId == assemblyId && it.entranceId == entranceId }
            .orElseThrow { NoSuchElementException("no item $itemId on the agenda of assembly $assemblyId") }
        check(item.absenteeEligible) { "this item is not tagged for absentee ballots: its decision has nothing to merge (PM-GA-017)" }
        val decision = decisions.findByAgendaItemId(itemId) ?: throw IllegalStateException("the item is not closed at its sitting: it has no tally to merge into")
        if (!decision.absenteeHeld) throw AbsenteeNotHeld("the sitting held no absentee voting on this item: its decision has nothing to merge (PM-GA-017)")
        val closes = standing(toSofiaDate(decision.decidedAt), null, toSofiaDate(clock.instant())).absenteeCloses
        check(toSofiaDate(clock.instant()) > closes) { "absentee ballots are entered until $closes, day 7: they are merged after it (PM-VOTE-013)" }
        check(merged.findBySupersedes(decision.id) == null) { "the absentee ballots on this item are merged: once (PM-VOTE-013)" }

        val sitting = sittings.findByAssemblyIdOrderBySessionNo(assemblyId).single { it.sessionNo == decision.sessionNo }
        val all = votes.findByAgendaItemId(itemId)
        val reversed = all.mapNotNull { it.reverses }.toSet()
        val inEffect = all.filter { it.id !in reversed }.map { Cast(it.id, it.partyId, it.unitId, it.weight, VoteChoice.valueOf(it.choice)) }
        val absent = ballots.findByAgendaItemId(itemId)
        val owned = holdings.inForce(entranceId, sitting.weighedOn, TitleRole.OWN).holdings
        val atTheClose = presentAtTheClose(decision.basis, sitting.basis)
        val represented = representedWithBallots(atTheClose, absent, owned)
        // TODO(legal): PM-VOTE-010 — a PM-VOTE-010 item is decided on the recommended answer's row (2026-12-24), not confirmed by counsel.
        val rule = majorities.on(item.itemType, decision.majorityRuleId.substringAfter('@'))
        check(rule.id == decision.majorityRuleId) { "the item was decided on ${decision.majorityRuleId}, the law now names ${rule.id}" }
        val result = tally(inEffect + absent.map { Cast(it.id, it.partyId, it.unitId, it.weight, VoteChoice.valueOf(it.choice)) }, owned, represented, rule, excludedBy(rule, item))
        notRefusingNecessary(item, result.passed)   // the ballots may not turn a necessary and urgent expense into a refusal (PM-VOTE-008)
        fun plain(it: BigDecimal) = it.stripTrailingZeros().toPlainString()
        val basis = (
            listOf(
                "item ${item.id} at sitting ${sitting.sessionNo}, merged after day 7 ($closes), ${plain(represented.total)} represented with ${absent.size} absentee ballots: ${result.line}",
                "supersedes ${decision.id} ${decision.basisHash}",
            ) +
                (inEffect.map { "${it.partyId} ${it.unitId} ${plain(it.weight)} ${it.choice} by ${it.voteId}" } +
                    absent.map { "absentee ${it.partyId} ${it.unitId} ${plain(it.weight)} ${it.choice} by ${it.id} ${it.documentSha256}" }).sorted() +
                atTheClose.map { PRESENT + it } + represented.rounded.map { "whole $it" }.sorted()
            ).joinToString("\n")
        val made = keys.keep(entranceId, idempotencyKey, VoteRequestKeys.MERGE_ABSENTEE, asked)   // kept with the merge, in this transaction
        val stored = aggregates.insert(
            MergedDecision(
                UUID.randomUUID(), entranceId, assemblyId, item.id, decision.id, represented.total, result.forParts, result.againstParts, result.abstainParts,
                if (result.passed) "PASSED" else "NOT_PASSED", basis,
                MessageDigest.getInstance("SHA-256").digest(basis.toByteArray()).joinToString("") { "%02x".format(it) },
                CATALOGUE_VERSION, ENGINE_VERSION, clock.instant().truncatedTo(ChronoUnit.MICROS), by.party, by.loginIssuer, by.loginSubject, made,
            ),
        )
        postings.findByAssemblyId(assemblyId)?.let(executions::open)   // merged after the protocol's posting: adopted now, its task from that day (PM-GA-025)
        return decision to stored
    }
}
