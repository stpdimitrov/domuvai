package zues.app.assembly

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.registry.Holdings
import zues.app.registry.TitleRole
import zues.kernel.KeyDecision
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.Comparison
import zues.law.Denominator
import zues.law.ENGINE_VERSION
import zues.law.MajorityRule
import java.math.BigDecimal
import java.math.RoundingMode
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * What an item of the agenda decided, as it was closed (Rule: PM-VOTE-016): the majority applied, the tally, the
 * represented share it was counted against — the register re-weighed at the close (#283) — the sitting, the outcome and
 * the status — and [basis], the result line, every vote counted and every holding weighed present ("present …"), so it
 * can be recomputed years later. Never edited.
 */
@Table("decision")
data class Decision(
    @Id val id: UUID,
    val entranceId: UUID,
    val assemblyId: UUID,
    val agendaItemId: UUID,
    val sessionNo: Int,
    val majorityRuleId: String,
    val denominator: String,        // TOTAL | REPRESENTED
    val comparison: String,         // MORE_THAN | AT_LEAST
    val thresholdPct: BigDecimal,
    val represented: BigDecimal,
    val tallyFor: BigDecimal,
    val tallyAgainst: BigDecimal,
    val tallyAbstain: BigDecimal,
    val outcome: String,            // PASSED | NOT_PASSED
    val status: String,             // PROVISIONAL | FINAL | ANNULLED
    val basis: String,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val decidedAt: Instant,
    val closedBy: UUID,
    val loginIssuer: String,
    val loginSubject: String,
    /** The keyed request that closed the item (Rule: PM-SYS-014); none on a decision stored before the close took a key. */
    val requestKeyId: UUID? = null,
)

interface DecisionRepository : ListCrudRepository<Decision, UUID> {
    fun existsByAgendaItemId(agendaItemId: UUID): Boolean
    fun findByAgendaItemId(agendaItemId: UUID): Decision?
    fun findByRequestKeyId(requestKeyId: UUID): Decision?
}

/** One vote in effect, as the tally counts it. */
data class Cast(val voteId: UUID, val partyId: UUID, val unitId: UUID, val weight: BigDecimal, val choice: VoteChoice)

/** The tally of an item against its majority, and the result line that says so. */
data class Tally(val forParts: BigDecimal, val againstParts: BigDecimal, val abstainParts: BigDecimal, val passed: Boolean, val line: String)

/** All the ideal parts of an entrance, in percent (ADR-006: they sum to 100% per entrance) — the TOTAL denominator. */
private val ALL_IDEAL_PARTS = BigDecimal(100)   // not-legal: the whole of the ideal parts, not a threshold

/** Half a unit of a share's last decimal as the schema stores it (`title.share numeric(7,6)`), as Holdings bounds an excess. */
private val HALF_LAST_DECIMAL = BigDecimal("0.0000005")   // not-legal: a storage precision, not a threshold

/**
 * Whether the votes of a unit of [whole] ideal parts, [weights] together, are short of it by no more than the rounding of
 * their stored shares: half a unit of a share's last decimal for each vote, of the unit's parts.
 */
// Rule: PM-VOTE-011
private fun wholeButForRounding(weights: List<BigDecimal>, whole: BigDecimal): Boolean =
    whole - weights.fold(BigDecimal.ZERO, BigDecimal::add) <= HALF_LAST_DECIMAL * BigDecimal(weights.size) * whole

/**
 * Tallies [casts] on ideal parts against [rule] (Rule: PM-VOTE-011): a unit counts for a choice no more than its own
 * ideal parts ([unitParts]), however its co-owners' rounded shares add up — as quorum weighing caps it. Against
 * REPRESENTED, FOR is weighed against [represented]; against TOTAL, against all the ideal parts and never the
 * represented subset (PM-VOTE-012). Passing is decided on the exact numbers; the line reports them to 2 decimals.
 * The cap is per choice: a cast is a title share of the unit, so co-owners together overshoot it only by the rounding
 * Holdings tolerates — a unit voted one way counts its parts exactly; one split between choices may count that hair.
 * Against TOTAL, a unit all of whose votes are one choice counts its whole ideal parts for it when they are short of it
 * by the rounding of its stored shares alone ([wholeButForRounding]) — thirds are stored as 0.333333 × 3 (#550). Not
 * against REPRESENTED: [represented] is weighed from the same shares and is not rounded up, so one half against the
 * other would pass as more than half.
 */
// Rule: PM-VOTE-002
// Rule: PM-VOTE-011
// Rule: PM-VOTE-012
fun tally(casts: List<Cast>, unitParts: Map<UUID, BigDecimal>, represented: BigDecimal, rule: MajorityRule): Tally {
    require(represented.signum() > 0) { "nothing was represented at the sitting" }
    val byUnit = casts.groupBy { it.unitId }
    fun parts(choice: VoteChoice) = byUnit.entries.fold(BigDecimal.ZERO) { sum, (unit, ofUnit) ->
        val whole = unitParts[unit] ?: throw IllegalStateException("unit $unit is not in the book on the sitting's day")
        val weights = ofUnit.filter { it.choice == choice }.map { it.weight }
        val votedOneWay = rule.denominator == Denominator.TOTAL && weights.size == ofUnit.size
        sum + if (votedOneWay && wholeButForRounding(weights, whole)) whole else weights.fold(BigDecimal.ZERO, BigDecimal::add).min(whole)
    }
    val (forParts, against, abstain) = VoteChoice.entries.map(::parts)
    val base = if (rule.denominator == Denominator.TOTAL) ALL_IDEAL_PARTS else represented
    val threshold = BigDecimal(rule.thresholdPct)
    val share = (forParts * ALL_IDEAL_PARTS).compareTo(threshold * base)   // FOR / base against threshold / 100, without dividing
    val passed = if (rule.comparison == Comparison.MORE_THAN) share > 0 else share >= 0
    fun pct(of: BigDecimal, over: BigDecimal) = (of * ALL_IDEAL_PARTS).divide(over, 2, RoundingMode.HALF_UP).toPlainString()
    val ofWhat = if (rule.denominator == Denominator.TOTAL) "of total" else "of represented"
    val line = "FOR ${pct(forParts, base)}% $ofWhat (${pct(forParts, ALL_IDEAL_PARTS)}% of total, ${pct(represented, ALL_IDEAL_PARTS)}% represented); " +
        "threshold ${if (rule.comparison == Comparison.MORE_THAN) "more than" else "at least"} ${rule.thresholdPct}% $ofWhat (${rule.id}) — " +
        if (passed) "PASSED" else "NOT PASSED"
    return Tally(forParts, against, abstain, passed, line)
}

@Service
class DecisionService(
    private val aggregates: JdbcAggregateTemplate,
    private val assemblies: AssemblyRepository,
    private val agenda: AgendaItemRepository,
    private val sittings: SittingRepository,
    private val sittingService: SittingService,
    private val votes: VoteRepository,
    private val decisions: DecisionRepository,
    private val holdings: Holdings,
    private val majorities: Majorities,
    private val keys: VoteRequestKeys,
    private val clock: Clock,
) {
    /**
     * Closes [itemId], by whoever runs the assembly ([by]), at the sitting that opened, on its day: the votes in effect
     * are tallied against the majority the item was bound to, and the decision is stored, PROVISIONAL — PM-VOTE-013 and
     * PM-GA-023 make it final only later. "Represented" is the register re-weighed now, as quorum is: an owner who arrived
     * after the opening counts, and their vote with them. After this no vote on the item is taken or corrected (PM-VOTE-014).
     * Closed under [key] (PM-SYS-014): the same request under the same key — an answer lost, the form sent again — stores
     * nothing more and is answered with the decision the first one made, even once the item is closed; the same key for
     * another request or operation is an [IdempotencyKeyReused].
     */
    // Rule: PM-VOTE-016
    // Rule: PM-VOTE-014
    // Rule: PM-VOTE-011
    // Rule: PM-SYS-014
    @Transactional
    fun close(entranceId: UUID, assemblyId: UUID, itemId: UUID, key: String, by: Actor): Decision {
        val idempotencyKey = VoteRequestKeys.keyOf(key)   // a blank key is a 400, said once the policy has been asked
        val assembly = assemblies.lock(assemblyId, entranceId) ?: throw NoSuchElementException("no assembly $assemblyId in entrance $entranceId")
        val asked = VoteRequestKeys.hash(assemblyId, itemId, by.party)
        when (val decided = keys.decide(entranceId, idempotencyKey, VoteRequestKeys.CLOSE_ITEM, asked)) {   // decided under the assembly's lock
            is KeyDecision.Replay -> return checkNotNull(decisions.findByRequestKeyId(UUID.fromString(decided.resultId))) { "the key's decision is kept" }
            KeyDecision.Reused -> throw IdempotencyKeyReused("Idempotency-Key $key was used for another request (PM-SYS-014)")
            KeyDecision.Apply -> Unit
        }
        val item = agenda.findById(itemId).filter { it.assemblyId == assemblyId && it.entranceId == entranceId }
            .orElseThrow { NoSuchElementException("no item $itemId on the agenda of assembly $assemblyId") }
        check(assembly.status == AssemblyStatus.OPEN.name) { "an item is closed at a sitting that opened on its quorum; this assembly is ${assembly.status}" }
        check(!decisions.existsByAgendaItemId(itemId)) { "this item is closed: its decision is stored (PM-VOTE-014)" }
        val sitting = sittings.findByAssemblyIdOrderBySessionNo(assemblyId).single { it.quorumMet }
        check(LocalDate.parse(toSofiaDate(clock.instant())) == sitting.weighedOn) { "the items of sitting ${sitting.sessionNo} are closed on ${sitting.weighedOn}" }

        val all = votes.findByAgendaItemId(itemId)
        val reversed = all.mapNotNull { it.reverses }.toSet()
        val inEffect = all.filter { it.id !in reversed }
        // "represented" is the register as it stands at the close, weighed as quorum is (the owner's answer to #283)
        val present = sittingService.reweigh(assembly, sitting)
        val weighed = present.basis.lines().drop(1).map { it.split(" ").let { (party, unit) -> party to unit } }.toSet()
        check(inEffect.all { (it.partyId.toString() to it.unitId.toString()) in weighed }) {
            "a vote comes from an owner the register does not make present at the close: the represented share does not hold it"
        }
        val rule = majorities.on(item.itemType, item.majorityRuleId.substringAfter('@'))
        check(rule.id == item.majorityRuleId) { "the item was bound to ${item.majorityRuleId}, the law now names ${rule.id}" }
        val unitParts = holdings.inForce(entranceId, sitting.weighedOn, TitleRole.OWN).holdings.associate { it.unitId to BigDecimal(it.unitIdealParts) }
        val casts = inEffect.map { Cast(it.id, it.partyId, it.unitId, it.weight, VoteChoice.valueOf(it.choice)) }
        val result = tally(casts, unitParts, present.representedPct, rule)
        val basis = (listOf("item ${item.id} at sitting ${sitting.sessionNo}, ${present.representedPct.stripTrailingZeros().toPlainString()} represented at the close: ${result.line}") +
            casts.map { "${it.partyId} ${it.unitId} ${it.weight.stripTrailingZeros().toPlainString()} ${it.choice} by ${it.voteId}" }.sorted() +
            present.basis.lines().drop(1).map { "present $it" }).joinToString("\n")
        val made = keys.keep(entranceId, idempotencyKey, VoteRequestKeys.CLOSE_ITEM, asked)   // kept with the decision, in this transaction
        return aggregates.insert(
            Decision(
                UUID.randomUUID(), entranceId, assemblyId, item.id, sitting.sessionNo, rule.id, rule.denominator.name, rule.comparison.name,
                BigDecimal(rule.thresholdPct), present.representedPct, result.forParts, result.againstParts, result.abstainParts,
                if (result.passed) "PASSED" else "NOT_PASSED", "PROVISIONAL", basis,
                MessageDigest.getInstance("SHA-256").digest(basis.toByteArray()).joinToString("") { "%02x".format(it) },
                CATALOGUE_VERSION, ENGINE_VERSION, clock.instant().truncatedTo(ChronoUnit.MICROS), by.party, by.loginIssuer, by.loginSubject, made,
            ),
        )
    }
}
