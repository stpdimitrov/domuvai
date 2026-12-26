package zues.app.assembly

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.registry.Holding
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
    /** The calendar date the decision states as its term (Rule: PM-GA-025); none where it states none. */
    val statedTerm: LocalDate? = null,
    /** The fund spending mark the decision carries (Rule: PM-FUND-006): its purpose, a [SpendingPurpose]; none where it spends no fund money. */
    val spendingPurpose: String? = null,
    /** The ceiling of that spending in EUR minor units, only where the assembly voted one. */
    val spendingCeilingMinor: Long? = null,
    /**
     * The assembly decided at the sitting to hold absentee voting on the item, and the minutes record it (Rule: PM-GA-017):
     * only then does an absent owner's ballot count. Stated as the item is closed; false where it was not, or not asked.
     */
    val absenteeHeld: Boolean = false,
)

/** What an idempotency hash names the assembly's decision to hold absentee voting by, apart from any other field (PM-SYS-014). */
internal const val ABSENTEE_HELD = "absentee held"

/**
 * An absent owner's ballot, or its merge, on an item whose sitting did not decide to hold absentee voting, or that
 * decision asked on an item not tagged for it (Rule: PM-GA-017): a 409 naming the rule.
 */
class AbsenteeNotHeld(message: String) : IllegalStateException(message)

interface DecisionRepository : ListCrudRepository<Decision, UUID> {
    fun findByAssemblyId(assemblyId: UUID): List<Decision>
    fun findByEntranceId(entranceId: UUID): List<Decision>
    fun existsByAgendaItemId(agendaItemId: UUID): Boolean
    fun findByAgendaItemId(agendaItemId: UUID): Decision?
    fun findByRequestKeyId(requestKeyId: UUID): Decision?
}

/** What a line of a decision's basis starts with that names a holding weighed present at its close. */
internal const val PRESENT = "present "

/** What an idempotency hash names a remission mark by, apart from any other field (PM-SYS-014). */
internal const val REMISSION = "remission"

/** One vote in effect, as the tally counts it. */
data class Cast(val voteId: UUID, val partyId: UUID, val unitId: UUID, val weight: BigDecimal, val choice: VoteChoice)

/** The tally of an item against its majority, and the result line that says so. */
data class Tally(val forParts: BigDecimal, val againstParts: BigDecimal, val abstainParts: BigDecimal, val passed: Boolean, val line: String)

/** All the ideal parts of an entrance, in percent (ADR-006: they sum to 100% per entrance) — the TOTAL denominator. */
private val ALL_IDEAL_PARTS = BigDecimal(100)   // not-legal: the whole of the ideal parts, not a threshold

/**
 * Who an item's majority takes out of its count: the person an expulsion concerns (Rule: PM-VOTE-006), no one else.
 */
// Rule: PM-VOTE-006
internal fun excludedBy(rule: MajorityRule, item: AgendaItem): Set<UUID> =
    if (rule.excludesRespondent) setOf(checkNotNull(item.respondentPartyId) { "item ${item.id} is an ${item.itemType} that names no respondent" }) else emptySet()

/**
 * Tallies [casts] on ideal parts against [rule] (Rule: PM-VOTE-011): a unit counts for a choice no more than its own
 * ideal parts, as the book of the sitting's day ([owned]) has them, however its co-owners' rounded shares add up — as
 * quorum weighing caps it. Against REPRESENTED, FOR is weighed against [represented]; against TOTAL, against all the ideal parts and never the
 * represented subset (PM-VOTE-012). Passing is decided on the exact numbers; the line reports them to 2 decimals.
 * The cap is per choice: a cast is a title share of the unit, so co-owners together overshoot it only by the rounding
 * Holdings tolerates — a unit voted one way counts its parts exactly; one split between choices may count that hair.
 * A unit all of whose votes are one choice counts its whole ideal parts for it when they are short of it by the rounding
 * of its stored shares alone ([wholeButForRounding]) — thirds are stored as 0.333333 × 3 (#550). The rounding
 * is that of every title the book has in the unit: a party with several titles in it casts one vote for them all. Every
 * owner of the unit must have voted it that way; a co-owner who did not vote is never rounded in. Against REPRESENTED only
 * where [represented] counted that unit whole too: one rounding for both, so a half against a half never passes (#556).
 * The parties in [excluded] (PM-VOTE-006) are out of both sides: their votes count for nothing, and the ideal parts the
 * book gives them — capped at each unit's own — leave the TOTAL denominator. An exclusion against REPRESENTED is refused:
 * no rule asks for one.
 */
// Rule: PM-VOTE-002
// Rule: PM-VOTE-011
// Rule: PM-VOTE-012
// Rule: PM-ORG-005
// Rule: PM-VOTE-006
fun tally(casts: List<Cast>, owned: List<Holding>, represented: Represented, rule: MajorityRule, excluded: Set<UUID> = emptySet()): Tally {
    require(represented.total.signum() > 0) { "nothing was represented at the sitting" }
    require(excluded.isEmpty() || rule.denominator == Denominator.TOTAL) { "an exclusion is counted against all the ideal parts (PM-VOTE-006)" }
    val out = owned.filter { it.partyId in excluded }.groupBy { it.unitId }.values.fold(BigDecimal.ZERO) { sum, theirs ->
        sum + theirs.fold(BigDecimal.ZERO) { parts, it -> parts + BigDecimal(it.idealParts) }.min(BigDecimal(theirs.first().unitIdealParts))
    }
    val byUnit = casts.filter { it.partyId !in excluded }.groupBy { it.unitId }
    val titles = owned.groupBy { it.unitId }
    fun parts(choice: VoteChoice) = byUnit.entries.fold(BigDecimal.ZERO) { sum, (unit, ofUnit) ->
        val ofBook = titles[unit] ?: throw IllegalStateException("unit $unit is not in the book on the sitting's day")
        val whole = BigDecimal(ofBook.first().unitIdealParts)
        val (theirs, others) = ofUnit.partition { it.choice == choice }
        val voted = theirs.fold(BigDecimal.ZERO) { parts, it -> parts + it.weight }
        val everyOwner = others.isEmpty() && theirs.map { it.partyId }.containsAll(ofBook.map { it.partyId })
        val mayCountWhole = everyOwner && (rule.denominator == Denominator.TOTAL || represented.whole(unit, whole))
        sum + if (mayCountWhole && wholeButForRounding(voted, ofBook.size, whole)) whole else voted.min(whole)
    }
    val (forParts, against, abstain) = VoteChoice.entries.map(::parts)
    val base = if (rule.denominator == Denominator.TOTAL) ALL_IDEAL_PARTS - out else represented.total
    require(base.signum() > 0) { "the respondent holds every ideal part: nobody is left to decide" }
    val threshold = BigDecimal(rule.thresholdPct)
    val share = (forParts * ALL_IDEAL_PARTS).compareTo(threshold * base)   // FOR / base against threshold / 100, without dividing
    val passed = if (rule.comparison == Comparison.MORE_THAN) share > 0 else share >= 0
    fun pct(of: BigDecimal, over: BigDecimal) = (of * ALL_IDEAL_PARTS).divide(over, 2, RoundingMode.HALF_UP).toPlainString()
    val ofWhat = if (rule.denominator == Denominator.TOTAL) "of total" else "of represented"
    val line = "FOR ${pct(forParts, base)}% $ofWhat (${pct(forParts, ALL_IDEAL_PARTS)}% of total, ${pct(represented.total, ALL_IDEAL_PARTS)}% represented)" +
        (if (excluded.isEmpty()) "" else ", the respondent's ${pct(out, ALL_IDEAL_PARTS)}% excluded from both sides (PM-VOTE-006)") + "; " +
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
    private val postings: ProtocolPostingRepository,
    private val executions: ExecutionTasks,
    private val remissionMarks: RemissionMarks,
    private val standingMarks: StandingAuthorisations,
    private val clock: Clock,
) {
    /**
     * Closes [itemId], by whoever runs the assembly ([by]), at the sitting that opened, on its day: the votes in effect
     * are tallied against the majority the item was bound to, and the decision is stored, PROVISIONAL — PM-VOTE-013 and
     * PM-GA-023 make it final only later. "Represented" is the register re-weighed now, as quorum is: an owner who arrived
     * after the opening counts, and their vote with them. After this no vote on the item is taken or corrected (PM-VOTE-014).
     * Closed under [key] (PM-SYS-014): the same request under the same key — an answer lost, the form sent again — stores
     * nothing more and is answered with the decision the first one made, even once the item is closed; the same key for
     * another request or operation is an [IdempotencyKeyReused]. The term the decision states, if it states one
     * ([statedTerm], PM-GA-025), is stored with it and is part of the request; an item closed once the protocol is
     * posted gets its execution task as it closes. So is the fund spending mark it carries, if it carries one
     * ([spending], PM-FUND-006): its purpose, and its ceiling only where one was voted; and the remission mark
     * ([remission], PM-DEBT-010): the units whose debt it remits, a ceiling each only where one was voted; and the standing authorisation ([standing], PM-VOTE-009): its cap,
     * and the last day it is valid only where one was set, never before the sitting's day. An item marked necessary and
     * urgent whose tally does not pass is a [NecessaryNotRefusable] (PM-VOTE-008): nothing is stored, the item stays open.
     */
    // Rule: PM-VOTE-016
    // Rule: PM-VOTE-008
    // Rule: PM-FUND-006
    // Rule: PM-DEBT-010
    // Rule: PM-VOTE-009
    // Rule: PM-GA-025
    // Rule: PM-VOTE-014
    // Rule: PM-VOTE-011
    // Rule: PM-SYS-014
    // Rule: PM-GA-017
    @Transactional
    fun close(entranceId: UUID, assemblyId: UUID, itemId: UUID, key: String, by: Actor, statedTerm: LocalDate? = null, spending: SpendingMark? = null, remission: RemissionMark? = null,
              standing: StandingAuthorisation? = null, absenteeHeld: Boolean = false): Decision {
        val idempotencyKey = VoteRequestKeys.keyOf(key)   // a blank key is a 400, said once the policy has been asked
        val assembly = assemblies.lock(assemblyId, entranceId) ?: throw NoSuchElementException("no assembly $assemblyId in entrance $entranceId")
        // a close that states no term hashes as before the term was asked, so its key still replays
        val asked = when {
            standing != null -> VoteRequestKeys.hash(assemblyId, itemId, by.party, statedTerm, spending?.purpose, spending?.ceilingMinor, REMISSION, remission?.hashed(), STANDING, standing.hashed())
            remission != null -> VoteRequestKeys.hash(assemblyId, itemId, by.party, statedTerm, spending?.purpose, spending?.ceilingMinor, REMISSION, remission.hashed())
            spending != null -> VoteRequestKeys.hash(assemblyId, itemId, by.party, statedTerm, spending.purpose, spending.ceilingMinor)
            statedTerm != null -> VoteRequestKeys.hash(assemblyId, itemId, by.party, statedTerm)
            else -> VoteRequestKeys.hash(assemblyId, itemId, by.party)
        }.let { if (absenteeHeld) VoteRequestKeys.hash(it, ABSENTEE_HELD) else it }   // a close that holds no absentee voting hashes as before
        when (val decided = keys.decide(entranceId, idempotencyKey, VoteRequestKeys.CLOSE_ITEM, asked)) {   // decided under the assembly's lock
            is KeyDecision.Replay -> return checkNotNull(decisions.findByRequestKeyId(UUID.fromString(decided.resultId))) { "the key's decision is kept" }
            KeyDecision.Reused -> throw IdempotencyKeyReused("Idempotency-Key $key was used for another request (PM-SYS-014)")
            KeyDecision.Apply -> Unit
        }
        val item = agenda.findById(itemId).filter { it.assemblyId == assemblyId && it.entranceId == entranceId }
            .orElseThrow { NoSuchElementException("no item $itemId on the agenda of assembly $assemblyId") }
        check(assembly.status == AssemblyStatus.OPEN.name) { "an item is closed at a sitting that opened on its quorum; this assembly is ${assembly.status}" }
        check(!decisions.existsByAgendaItemId(itemId)) { "this item is closed: its decision is stored (PM-VOTE-014)" }
        if (absenteeHeld && !item.absenteeEligible) throw AbsenteeNotHeld("absentee voting is held only on an item tagged for it, of a type under чл. 17 ал. 2 т. 3–6 (PM-GA-017)")
        val sitting = sittings.findByAssemblyIdOrderBySessionNo(assemblyId).single { it.quorumMet }
        check(LocalDate.parse(toSofiaDate(clock.instant())) == sitting.weighedOn) { "the items of sitting ${sitting.sessionNo} are closed on ${sitting.weighedOn}" }
        standing?.requireFrom(sitting.weighedOn)   // valid until before the decision is taken would authorise nothing (PM-VOTE-009)

        val all = votes.findByAgendaItemId(itemId)
        val reversed = all.mapNotNull { it.reverses }.toSet()
        val inEffect = all.filter { it.id !in reversed }
        // "represented" is the register as it stands at the close, weighed as quorum is (the owner's answer to #283)
        val present = sittingService.reweigh(assembly, sitting)
        val weighed = present.basis.lines().drop(1).map { it.split(" ").let { (party, unit) -> party to unit } }.toSet()
        check(inEffect.all { (it.partyId.toString() to it.unitId.toString()) in weighed }) {
            "a vote comes from an owner the register does not make present at the close: the represented share does not hold it"
        }
        // TODO(legal): PM-VOTE-010 — a PM-VOTE-010 item is decided on the recommended answer's row (2026-12-24), not confirmed by counsel.
        val rule = majorities.on(item.itemType, item.majorityRuleId.substringAfter('@'))
        check(rule.id == item.majorityRuleId) { "the item was bound to ${item.majorityRuleId}, the law now names ${rule.id}" }
        val owned = holdings.inForce(entranceId, sitting.weighedOn, TitleRole.OWN).holdings
        val casts = inEffect.map { Cast(it.id, it.partyId, it.unitId, it.weight, VoteChoice.valueOf(it.choice)) }
        val result = tally(casts, owned, present.represented, rule, excludedBy(rule, item))
        notRefusingNecessary(item, result.passed)   // a necessary and urgent expense is never refused: no decision, the item stays open (PM-VOTE-008)
        val basis = (listOf("item ${item.id} at sitting ${sitting.sessionNo}, ${present.representedPct.stripTrailingZeros().toPlainString()} represented at the close: ${result.line}") +
            casts.map { "${it.partyId} ${it.unitId} ${it.weight.stripTrailingZeros().toPlainString()} ${it.choice} by ${it.voteId}" }.sorted() +
            present.basis.lines().drop(1).map { PRESENT + it } +
            listOfNotNull("absentee voting held by the assembly, recorded in the minutes (чл. 17а ал. 1)".takeIf { absenteeHeld })).joinToString("\n")
        val made = keys.keep(entranceId, idempotencyKey, VoteRequestKeys.CLOSE_ITEM, asked)   // kept with the decision, in this transaction
        val decision = aggregates.insert(
            Decision(
                UUID.randomUUID(), entranceId, assemblyId, item.id, sitting.sessionNo, rule.id, rule.denominator.name, rule.comparison.name,
                BigDecimal(rule.thresholdPct), present.representedPct, result.forParts, result.againstParts, result.abstainParts,
                if (result.passed) "PASSED" else "NOT_PASSED", "PROVISIONAL", basis,
                MessageDigest.getInstance("SHA-256").digest(basis.toByteArray()).joinToString("") { "%02x".format(it) },
                CATALOGUE_VERSION, ENGINE_VERSION, clock.instant().truncatedTo(ChronoUnit.MICROS), by.party, by.loginIssuer, by.loginSubject, made, statedTerm,
                spending?.purpose?.name, spending?.ceilingMinor, absenteeHeld,
            ),
        )
        remissionMarks.keep(remission, decisionId = decision.id)   // with the decision, never edited (PM-DEBT-010)
        standingMarks.keep(standing, decisionId = decision.id)     // with the decision, never edited (PM-VOTE-009)
        postings.findByAssemblyId(assemblyId)?.let(executions::open)   // closed after the protocol's posting: its task from that day (PM-GA-025)
        return decision
    }
}
