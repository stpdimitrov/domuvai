package zues.app.assembly

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.jdbc.repository.query.Query
import org.springframework.data.relational.core.conversion.DbActionExecutionException
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.registry.Holdings
import zues.app.registry.TitleRole
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import zues.law.constantOn
import zues.law.statutoryDeadline
import java.math.BigDecimal
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Owners' demand that an assembly be convened (Rule: PM-GA-003). Its weight is read, never stored. */
@Table("petition")
data class Petition(@Id val id: UUID, val entranceId: UUID, val openedBy: UUID, val subject: String, val openedAt: Instant)

/** One owner's signature under a petition. Append-only. */
@Table("petition_signature")
data class PetitionSignature(
    @Id val id: UUID,
    val entranceId: UUID,
    val petitionId: UUID,
    val partyId: UUID,
    val signedAt: Instant,
    /** The sign-in that signed, as tied to [partyId] at that moment (PM-SEC-001). */
    val loginIssuer: String,
    val loginSubject: String,
)

/**
 * What unlocked a petition, kept as it was on the day the owners convened on it: the share its signatories
 * owned, the threshold — which dated constant, and whether counsel had confirmed it — the convenor's statement
 * that the demand was not met, what was weighed ([basis]), and the versions that computed it (PM-LAW-002). One per
 * petition; never rewritten — an unlock stored before TALLY-03 has no basis; nothing reads a row back into this class.
 */
@Table("petition_unlock")
data class PetitionUnlock(
    @Id val petitionId: UUID,
    val entranceId: UUID,
    val convenedBy: UUID,
    val demandUnmetNote: String,
    val weighedOn: LocalDate,
    val heldPct: BigDecimal,
    val thresholdPct: BigDecimal,
    val thresholdConstant: String,
    val thresholdVerified: Boolean,
    val lawVersion: String,
    val engineVersion: String,
    val recordedAt: Instant,
    /** The sign-in that convened, as tied to [convenedBy] at that moment (PM-SEC-001). */
    val loginIssuer: String,
    val loginSubject: String,
    val basis: String,
    val basisHash: String,
    /** The day the demand reached the board (manager), from which its 10 days ran (PM-GA-003); none on an unlock stored before CNS-02. */
    val demandServedOn: LocalDate? = null,
)

interface PetitionRepository : ListCrudRepository<Petition, UUID> {
    /** The petition, its row locked until the transaction ends — signing and convening on it take turns. */
    @Query("SELECT * FROM assembly.petition WHERE id = :id AND entrance_id = :entranceId FOR UPDATE")
    fun lock(id: UUID, entranceId: UUID): Petition?
}

interface PetitionSignatureRepository : ListCrudRepository<PetitionSignature, UUID> {
    fun findByPetitionIdOrderBySignedAt(petitionId: UUID): List<PetitionSignature>
}

/**
 * A petition weighed on a day: the ideal parts its signatories own that day against the threshold the law
 * has in force that day. [cannotWeigh] is why it cannot be weighed at all; a petition that cannot be
 * weighed unlocks nothing, and [heldPct] leaves out every unit that must not be weighed. [basis] says what was
 * weighed against what, then one line per holding counted — the owner, the unit, the parts, and "whole" where the
 * unit counts whole though its stored shares round short of it — and [basisHash] is its SHA-256.
 */
data class PetitionWeight(
    val on: LocalDate,
    val heldPct: BigDecimal,
    val thresholdPct: BigDecimal,
    val thresholdSource: String,
    val thresholdVerified: Boolean,
    val thresholdConstant: String,
    val cannotWeigh: List<String>,
    val derivedParts: Boolean,
    /** The signatories who own in the entrance on [on] — one who has sold is a signature, no longer an owner. */
    val owners: Set<UUID>,
    val basis: String,
) {
    val basisHash: String get() = MessageDigest.getInstance("SHA-256").digest(basis.toByteArray()).joinToString("") { "%02x".format(it) }

    /** "At least" the threshold (PM-GA-003), and nothing in the way of weighing it. */
    val unlocked: Boolean get() = cannotWeigh.isEmpty() && heldPct >= thresholdPct
}

/** What a signatory states when the owners convene on their petition. Who convenes is the sign-in's party, never stated. */
data class ConveneOnPetition(
    val scheduledAt: Instant,
    val place: String,
    val mode: String,
    val demandUnmet: String,
    val urgent: Boolean = false,
    val urgencyReason: String? = null,
    /** The Sofia day the demand reached the board (manager): the owners convene only once its term has run (PM-GA-003). */
    val demandServedOn: LocalDate? = null,
)

/** The petition does not unlock self-convening: it cannot be weighed, or it holds too little. */
class PetitionLocked(message: String) : IllegalStateException(message)

@Service
class PetitionService(
    private val aggregates: JdbcAggregateTemplate,
    private val petitions: PetitionRepository,
    private val signatures: PetitionSignatureRepository,
    private val assemblies: AssemblyRepository,
    private val convening: AssemblyService,
    private val holdings: Holdings,
    private val clock: Clock,
    private val template: AgendaTemplate,
) {
    // Rule: PM-GA-003
    @Transactional
    fun open(entranceId: UUID, by: Actor, subject: String): Petition {
        require(subject.isNotBlank()) { "a petition says what the assembly is demanded for" }
        requireOwner(entranceId, by.party)
        val now = clock.instant()
        val petition = aggregates.insert(Petition(UUID.randomUUID(), entranceId, by.party, subject.trim(), now))
        aggregates.insert(signature(petition, by, now))                             // who opens it signs it
        return petition
    }

    // Rule: PM-GA-003
    @Transactional
    fun sign(entranceId: UUID, petitionId: UUID, by: Actor) {
        val petition = petitions.lock(petitionId, entranceId) ?: throw NoSuchElementException("no petition $petitionId in entrance $entranceId")
        check(assemblies.findByPetitionId(petition.id) == null) { "an assembly is already convened on this petition" }
        check(signatures.findByPetitionIdOrderBySignedAt(petitionId).none { it.partyId == by.party }) { "this owner has already signed the petition" }
        requireOwner(entranceId, by.party)
        aggregates.insert(signature(petition, by, clock.instant()))
    }

    private fun signature(petition: Petition, by: Actor, at: Instant) =
        PetitionSignature(UUID.randomUUID(), petition.entranceId, petition.id, by.party, at, by.loginIssuer, by.loginSubject)

    /** The petition, who signed it, what it weighs today in Sofia, and the assembly convened on it if any. */
    @Transactional(readOnly = true)
    fun read(entranceId: UUID, petitionId: UUID): PetitionRead {
        val petition = petitions.findById(petitionId).filter { it.entranceId == entranceId }
            .orElseThrow { NoSuchElementException("no petition $petitionId in entrance $entranceId") }
        val signed = signatures.findByPetitionIdOrderBySignedAt(petitionId).map { it.partyId }
        return PetitionRead(petition, signed, weigh(entranceId, signed.toSet(), today()), assemblies.findByPetitionId(petitionId)?.id)
    }

    /**
     * The owners convene on their petition: one of its signatories, once, when it is unlocked today, stating
     * that the demand was made and not met, and the day it reached the board (manager). The board had the term in force
     * on that day to convene (10 days, the one deadline utility's last day): the owners convene from the day after it.
     */
    // Rule: PM-GA-003
    // TODO(legal): PM-GA-003 — the 10 days are the recommended answer of 2026-12-24 (§13), not confirmed by counsel
    @Transactional
    fun convene(entranceId: UUID, petitionId: UUID, by: Actor, request: ConveneOnPetition): Pair<Assembly, PetitionUnlock> {
        val petition = petitions.lock(petitionId, entranceId) ?: throw NoSuchElementException("no petition $petitionId in entrance $entranceId")
        check(assemblies.findByPetitionId(petition.id) == null) { "an assembly is already convened on this petition" }
        require(request.demandUnmet.isNotBlank()) { "the owners convene only when their demand was not met: say how it was made and that it was not (PM-GA-003)" }
        val today = today()
        val signed = signatures.findByPetitionIdOrderBySignedAt(petitionId).map { it.partyId }.toSet()
        require(by.party in signed) { "the owners' assembly is convened by one of the petition's signatories (PM-GA-003)" }
        val weight = weigh(entranceId, signed, today)
        require(by.party in weight.owners) { "the convening signatory no longer owns in the entrance (PM-GA-003)" }
        if (weight.cannotWeigh.isNotEmpty()) throw PetitionLocked("the petition cannot be weighed: " + weight.cannotWeigh.joinToString("; "))
        if (!weight.unlocked) {
            throw PetitionLocked(
                "the petition's signatories own ${weight.heldPct.percent()}% of the ideal parts; " +
                    "${weight.thresholdPct.percent()}% are needed (${weight.thresholdSource}) — PM-GA-003",
            )
        }
        val served = request.demandServedOn ?: throw IllegalArgumentException("the owners convene only once the board's term has run: say the day the demand reached it (PM-GA-003)")
        require(served <= today) { "the demand reached the board on a day up to today, $today; not $served (PM-GA-003)" }
        val term = constantOn("GA_PETITION_CONVENE_DAYS", served.toString())
        val runsTo = statutoryDeadline(served.toString(), term.value.toInt(), served.toString())
        if (today.toString() <= runsTo) {
            throw PetitionLocked("the board has until $runsTo to convene on the demand served on $served (${term.value} days, ${term.source}); the owners convene from the day after — PM-GA-003")
        }
        val unlock = aggregates.insert(
            PetitionUnlock(
                petitionId = petition.id, entranceId = entranceId, convenedBy = by.party, demandUnmetNote = request.demandUnmet.trim(),
                weighedOn = weight.on, heldPct = weight.heldPct, thresholdPct = weight.thresholdPct,
                thresholdConstant = weight.thresholdConstant, thresholdVerified = weight.thresholdVerified,
                lawVersion = CATALOGUE_VERSION, engineVersion = ENGINE_VERSION, recordedAt = clock.instant(),
                loginIssuer = by.loginIssuer, loginSubject = by.loginSubject, basis = weight.basis, basisHash = weight.basisHash,
                demandServedOn = served,
            ),
        )
        // a meeting the notice period forbids, or an unknown mode, fails here and takes the unlock record with it
        val convene = Convene(by.party, OWNERS, request.scheduledAt, request.place, request.mode, request.urgent, request.urgencyReason)
        val convened = convening.conveneByOwners(entranceId, convene, by) { it.copy(petitionId = petition.id) }
        // the owners' assembly is a general assembly like any other: the template applies (PM-GOV-007), and it reads as it then stands
        return (if (template.apply(convened)) assemblies.findById(convened.id).orElseThrow() else convened) to unlock
    }

    /**
     * What the signatories own on [on], by title share and never by a count of units (PM-ORG-004, PM-ORG-005), weighed
     * by [represented] as the quorum is — a unit never more than itself, and whole when only the rounding of its owners'
     * shares is missing and every one of them signed — against the threshold in force that day (PM-SYS-002). The day is the day of weighing: a petition is
     * weighed when it is read and when the owners convene on it, never from a stored figure.
     *
     * The owner's decision of 2026-10-10: while counsel has not said whose ideal parts count for a unit with both
     * an owner and a holder of a right of use, such a unit is not weighed — and a petition in an entrance that has
     * one cannot be weighed at all, since who may demand, and with what, is the same open question.
     */
    // Rule: PM-GA-003
    // Rule: PM-ORG-005
    // TODO(legal): PM-GA-003 — whose ideal parts count for a unit with both an owner and a holder of a right of use
    internal fun weigh(entranceId: UUID, signatories: Set<UUID>, on: LocalDate): PetitionWeight {
        val owned = holdings.inForce(entranceId, on, TitleRole.OWN)
        val theirs = owned.holdings.filter { it.partyId in signatories }
        val ownedUnits = owned.holdings.map { it.unitId }.toSet()
        val bothRoles = holdings.inForce(entranceId, on, TitleRole.USR).holdings.map { it.unitId }.filter { it in ownedUnits }.toSet()
        val overHeld = theirs.map { it.unitId }.filter { it in owned.overHeldUnitIds }.toSet()
        val cannotWeigh = bothRoles.sortedBy { it.toString() }.map {
            "unit $it has both an owner and a holder of a right of use — whose ideal parts count is not settled (TODO(legal): PM-GA-003)"
        } + overHeld.sortedBy { it.toString() }.map {
            "unit $it is owned for more than the whole of it — weighing it would count it twice (PM-ORG-005)"
        }
        val weighed = theirs.filter { it.unitId !in bothRoles && it.unitId !in overHeld }
        val threshold = constantOn("GA_PETITION_MIN_PCT", on.toString())           // TODO(legal): PM-GA-003 — unconfirmed
        val share = represented(weighed.map(::part), owned.holdings)
        val thresholdConstant = "${threshold.code}@${threshold.inForceFrom}"
        return PetitionWeight(
            on = on,
            heldPct = share.total,
            thresholdPct = BigDecimal(threshold.value),
            thresholdSource = threshold.source,
            thresholdVerified = threshold.verified,
            thresholdConstant = thresholdConstant,
            cannotWeigh = cannotWeigh,
            derivedParts = weighed.any { it.idealPartsSource != "DECLARED" },
            owners = theirs.map { it.partyId }.toSet(),
            basis = (
                listOf("petition on $on against $thresholdConstant ${threshold.value}: ${share.total.percent()}") +
                    weighed.map { "${it.partyId} ${it.unitId} ${it.idealParts} of ${it.unitIdealParts}" + if (it.unitId in share.rounded) " whole" else "" }.sorted()
                ).joinToString("\n"),
        )
    }

    /** "Owners … MUST be able to demand": a party who owns nothing in the entrance today does not sign. */
    private fun requireOwner(entranceId: UUID, partyId: UUID) {
        val owns = holdings.inForce(entranceId, today(), TitleRole.OWN).holdings.any { it.partyId == partyId }
        require(owns) { "only an owner in the entrance signs a petition to convene (PM-GA-003)" }
    }

    private fun today(): LocalDate = LocalDate.parse(toSofiaDate(clock.instant()))   // a Sofia calendar day (PM-SYS-004)
}

/** An exact percent as it is shown: no padding zeros, no exponent — 20.0 is "20". */
fun BigDecimal.percent(): String = stripTrailingZeros().toPlainString()

data class PetitionRead(val petition: Petition, val signatories: List<UUID>, val weight: PetitionWeight, val assemblyId: UUID?)
