package zues.app.money

import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import zues.app.assembly.GaDecisions
import zues.app.assembly.SpendingPurpose
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/**
 * A disbursement to sign off: its purpose, and a GA decision or an emergency's justification (PM-FUND-006…008) — or a
 * GA decision's standing authorisation, cited by [decisionId] with the board's [urgentReason] (PM-VOTE-009).
 */
data class CommitDisbursement(
    val amountMinor: Long,
    val purpose: String,
    val authorisedBy: UUID?,
    val decisionId: String? = null,
    val emergencyJustification: String? = null,
    val passportMeasure: String? = null,
    val urgentReason: String? = null,
)

/** A payout the fund's bank made on [paidOn], recorded by the party holding the fund's account (PM-FUND-007). */
data class PayDisbursement(val paidOn: LocalDate, val paidBy: UUID?)

/** A signed-off disbursement withdrawn, with its reason, by the party holding the fund's account (PM-FUND-007). */
data class CancelDisbursement(val cancelledBy: UUID?, val reason: String)

data class DisbursementView(
    val id: UUID,
    val amountMinor: Long,
    val purpose: String,
    val decisionId: String?,
    val passportMeasure: String?,
    val emergencyJustification: String?,
    val authorisedBy: UUID?,
    val status: String,
    val committedOn: LocalDate,
    val paidOn: LocalDate? = null,
    val paidBy: UUID? = null,
    val cancelledOn: LocalDate? = null,
    val cancelledBy: UUID? = null,
    val cancelReason: String? = null,
    /** The board's reason the expense is urgent, where it rests on a standing authorisation (PM-VOTE-009). */
    val urgentReason: String? = null,
    /** The rule the sign-off rests on: a decision's spending mark, a standing authorisation, or an emergency. */
    val basisRule: String = "PM-FUND-007",
) {
    /** Rule: PM-SEC-002 — the disbursement as an owner reads it: what, how much and when, not who signed (#253). */
    fun withoutParties() = copy(authorisedBy = null, paidBy = null, cancelledBy = null)

    companion object {
        fun of(row: FundDisbursementRow) = DisbursementView(
            row.id, row.amountMinor, row.purpose, row.decisionId, row.passportMeasure, row.emergencyJustification,
            row.authorisedBy, row.status, row.committedOn, row.paidOn, row.paidBy, row.cancelledOn, row.cancelledBy, row.cancelReason,
            row.urgentReason, basisOf(row),
        )

        // Rule: PM-VOTE-009
        private fun basisOf(row: FundDisbursementRow) = when {
            row.urgentReason != null -> "PM-VOTE-009"
            row.emergencyJustification != null -> "PM-FUND-008"
            else -> "PM-FUND-007"
        }
    }
}

/** The repair and renewal fund: its balance, and what is available net of committed disbursements (PM-FUND-009). */
data class FundView(
    val entranceId: UUID,
    val iban: String,
    val holderName: String,
    val balanceMinor: Long,
    val committedMinor: Long,
    val availableMinor: Long,
    val disbursements: List<DisbursementView>,
) {
    /** Rule: PM-SEC-002 — the fund as an owner reads it: every figure, and nobody the disbursements name (#253). */
    fun withoutParties() = copy(disbursements = disbursements.map(DisbursementView::withoutParties))
}

/** An emergency disbursement the fund's available balance does not cover (Rule: PM-FUND-008). */
class FundShortfall(message: String) : RuntimeException(message)

/** A decided disbursement that, with the decision's earlier ones, would spend past the ceiling it voted (Rule: PM-FUND-006). */
class OverCeiling(message: String) : RuntimeException(message)

/** A fund account whose holder is not a registered party, so nobody can sign off a disbursement (Rule: PM-FUND-007). */
class FundUnsignable(message: String) : RuntimeException(message)

/** A standing authorisation not in force on the day of the sign-off: before its decision was taken, or past its last valid day (Rule: PM-VOTE-009). */
class AuthorisationNotInForce(message: String) : RuntimeException(message)

/** A keeper of the accounts who is not the party holding the fund's account (Rule: PM-FUND-007). */
class NotTheHolder(message: String) : RuntimeException(message)

/** A disbursement already paid out or cancelled: it is closed, and neither can happen twice (Rule: PM-FUND-007). */
class DisbursementClosed(message: String) : RuntimeException(message)

/**
 * The repair and renewal fund's disbursements and balance. A disbursement is for a lawful purpose
 * (Rule: PM-FUND-006) and is signed off by the party holding the fund's account on a GA decision (Rule:
 * PM-FUND-007) — or, without one, as an emergency repair with its justification, and only while the
 * available balance covers it (Rule: PM-FUND-008) — or as the board's urgent decision under a GA decision's standing
 * authorisation, in force on the day and within its cap (Rule: PM-VOTE-009). Once signed off it is paid out, or cancelled, once.
 * The balance is what the fund's bank account received less what it paid out, read from the ledger;
 * committed but unpaid disbursements are not available (Rule: PM-FUND-009). The money moves in the
 * fund's own bank account, never through the platform (ADR-007) — a payout records what the bank did.
 */
@Service
class FundService(
    private val aggregates: JdbcAggregateTemplate,
    private val accounts: FundAccountRepository,
    private val disbursements: FundDisbursementRepository,
    private val postings: PostingRepository,
    private val keys: FundRequestKeys,
    private val decisions: GaDecisions,
    private val jdbc: JdbcTemplate,
    private val clock: Clock,
    private val handoverBlock: FundHandoverBlock,
) {
    /** A repeat with the same key and request returns the disbursement the first one signed off, as it stands now (DEVBRIEF §8). */
    @Transactional
    fun commit(entranceId: UUID, idempotencyKey: String, command: CommitDisbursement): DisbursementView {
        lock(entranceId)
        keys.prior(entranceId, idempotencyKey, FundOperation.COMMIT, command.asRequest())?.let { return DisbursementView.of(disbursements.findById(it).orElseThrow()) }
        val fund = fundAccount(entranceId)
        handoverBlock.refuseWhileOpen(entranceId, today(), "sign off a disbursement")      // Rule: PM-GOV-018
        require(command.amountMinor > 0) { "amountMinor must be positive" }
        val purpose = enumValueOf<DisbursementPurpose>(command.purpose)                 // Rule: PM-FUND-006
        require(purpose != DisbursementPurpose.PASSPORT_MEASURE || !command.passportMeasure.isNullOrBlank()) {
            "a passport-measure disbursement names the measure (PM-FUND-006)"
        }
        val signatory = holder(fund, command.authorisedBy, "sign off")                  // Rule: PM-FUND-007
        val decided = !command.decisionId.isNullOrBlank()
        val emergency = !command.emergencyJustification.isNullOrBlank()
        require(decided != emergency) {
            "a disbursement rests on a GA decision, or is an emergency with its justification — one of the two (PM-FUND-007, PM-FUND-008)"
        }
        val urgent = !command.urgentReason.isNullOrBlank()
        require(!urgent || decided) { "an urgent disbursement cites the GA decision whose standing authorisation it rests on (PM-VOTE-009)" }
        if (emergency) {                                                                // Rule: PM-FUND-008
            require(purpose == DisbursementPurpose.WORKS) {
                "only repair works may be ordered as an emergency, without a GA decision (PM-FUND-008)"
            }
            val available = view(entranceId).availableMinor
            if (command.amountMinor > available) {
                throw FundShortfall("an emergency disbursement of ${command.amountMinor} exceeds the ${available} available (PM-FUND-008)")
            }
        } else if (urgent) {                                                            // Rule: PM-VOTE-009
            withinStanding(entranceId, command.decisionId.orEmpty(), command.amountMinor)
        } else {                                                                        // Rule: PM-FUND-007
            require(decisions.passed(entranceId, command.decisionId.orEmpty())) {
                "no passed GA decision of this entrance is ${command.decisionId}: nothing is signed off without one (PM-FUND-007)"
            }
            withinMark(entranceId, command.decisionId.orEmpty(), purpose, command.amountMinor)
        }
        val row = disbursements.insert(
            FundDisbursementRow(
                id = UUID.randomUUID(),
                entranceId = entranceId,
                fundAccountId = fund.id,
                amountMinor = command.amountMinor,
                currency = "EUR",
                purpose = purpose.name,
                decisionId = command.decisionId.takeIf { decided },
                passportMeasure = command.passportMeasure?.takeIf { it.isNotBlank() },
                emergencyJustification = command.emergencyJustification.takeIf { emergency },
                authorisedBy = signatory,
                status = DisbursementStatus.COMMITTED.name,
                committedOn = today(),
                urgentReason = command.urgentReason.takeIf { urgent },
            ),
        )
        keys.keep(entranceId, idempotencyKey, FundOperation.COMMIT, command.asRequest(), row.id)
        return DisbursementView.of(row)
    }

    /**
     * Records that the fund's bank paid a signed-off disbursement out (Rule: PM-FUND-007): exactly the amount
     * signed off, once, on the bank's value date — not after today, not before the sign-off — naming who recorded it. Its journal credits
     * the fund's bank account, so the balance and what is committed fall alike and what is available does not
     * move (Rule: PM-FUND-009). The balance may go below zero: the bank is the truth, and a negative balance
     * shows receipts not yet recorded. A repeat with the same key and request returns the paid disbursement, not a
     * refusal that it is closed (DEVBRIEF §8).
     */
    @Transactional
    fun pay(entranceId: UUID, disbursementId: UUID, idempotencyKey: String, command: PayDisbursement, by: PostingActor): DisbursementView {
        lock(entranceId)
        keys.prior(entranceId, idempotencyKey, FundOperation.PAY, command.asRequest(disbursementId))?.let { return DisbursementView.of(disbursements.findById(it).orElseThrow()) }
        val row = open(entranceId, disbursementId)
        val paidBy = holder(fundAccount(entranceId), command.paidBy, "pay out")
        val today = today()
        handoverBlock.refuseWhileOpen(entranceId, today, "pay out a disbursement")          // Rule: PM-GOV-018
        require(!command.paidOn.isAfter(today)) { "a payout cannot be dated after today ($today)" }
        require(!command.paidOn.isBefore(row.committedOn)) { "a payout cannot be dated before the sign-off (${row.committedOn})" }
        val paid = disbursements.update(row.copy(status = DisbursementStatus.PAID.name, paidOn = command.paidOn, paidBy = paidBy))
        Ledger.forPayout(paid, command.paidOn, by).forEach { aggregates.insert(it) }   // Rule: PM-PMC-013
        keys.keep(entranceId, idempotencyKey, FundOperation.PAY, command.asRequest(disbursementId), paid.id)
        return DisbursementView.of(paid)
    }

    /**
     * Withdraws a signed-off, unpaid disbursement (Rule: PM-FUND-007): the party holding the fund's account
     * cancels it with a written reason, and it is no longer committed, so what is available rises (Rule:
     * PM-FUND-009). A paid disbursement is not cancelled. A repeat with the same key and request returns the
     * cancelled disbursement (DEVBRIEF §8).
     */
    @Transactional
    fun cancel(entranceId: UUID, disbursementId: UUID, idempotencyKey: String, command: CancelDisbursement): DisbursementView {
        lock(entranceId)
        keys.prior(entranceId, idempotencyKey, FundOperation.CANCEL, command.asRequest(disbursementId))?.let { return DisbursementView.of(disbursements.findById(it).orElseThrow()) }
        val row = open(entranceId, disbursementId)
        val cancelledBy = holder(fundAccount(entranceId), command.cancelledBy, "cancel")
        require(command.reason.isNotBlank()) { "a cancellation gives its reason (PM-FUND-007)" }
        val cancelled = disbursements.update(
            row.copy(
                status = DisbursementStatus.CANCELLED.name, cancelledOn = today(),
                cancelledBy = cancelledBy, cancelReason = command.reason,
            ),
        )
        keys.keep(entranceId, idempotencyKey, FundOperation.CANCEL, command.asRequest(disbursementId), cancelled.id)
        return DisbursementView.of(cancelled)
    }

    /** One snapshot for both reads, so a payout committing between them cannot pair the old balance with the new committed. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    fun view(entranceId: UUID): FundView {
        val fund = fundAccount(entranceId)
        val inAccount = postings.findByEntranceIdAndAccount(entranceId, Ledger.receivedAccount(ReceivedInto.REPAIR_RENEWAL))
            .sumOf { it.amountMinor }                                                   // derived from the ledger (ADR-006)
        val all = disbursements.findByEntranceId(entranceId).sortedBy { it.committedOn }
        val committed = all.filter { it.status == DisbursementStatus.COMMITTED.name }.sumOf { it.amountMinor }
        return FundView(entranceId, fund.iban, fund.holderName, inAccount, committed, inAccount - committed, all.map(DisbursementView::of))
    }

    /**
     * A decided disbursement spends what its decision let the fund be spent on (Rule: PM-FUND-006, PM-FUND-007): the
     * decision carries a spending mark, of this purpose, and where it voted a ceiling, this amount and the decision's
     * earlier disbursements not cancelled — committed or paid — stay within it, summed by the decision's canonical id
     * whichever of its ids each one cited (PM-VOTE-013), each still storing the id it cited. With no ceiling voted, only the mark and
     * its purpose are checked (the owner on #539, 2026-12-05: "539 A no cap"). Read under the entrance's lock, so two
     * sign-offs cannot both pass the ceiling.
     */
    // Rule: PM-FUND-006
    // Rule: PM-FUND-007
    // Rule: PM-VOTE-013
    private fun withinMark(entranceId: UUID, decisionId: String, purpose: DisbursementPurpose, amountMinor: Long) {
        val mark = requireNotNull(decisions.spending(entranceId, decisionId)) {
            "GA decision $decisionId lets no fund money be spent: it carries no spending purpose (PM-FUND-006)"
        }
        require(mark.purpose == purpose.asSpending()) {
            "GA decision $decisionId lets the fund be spent on ${mark.purpose}, not on $purpose (PM-FUND-006)"
        }
        val ceiling = mark.ceilingMinor ?: return
        val decision = mark.decisionId ?: decisionId                    // the canonical id: a sitting's and its merge's are one (PM-VOTE-013)
        val earlier = disbursements.findByEntranceId(entranceId).filter { it.decisionId != null && it.status != DisbursementStatus.CANCELLED.name }
        val canonical = earlier.mapNotNull { it.decisionId }.distinct()
            .associateWith { cited -> if (cited == decisionId) decision else decisions.spending(entranceId, cited)?.decisionId ?: cited }
        val spent = earlier.filter { canonical[it.decisionId] == decision }.sumOf { it.amountMinor }
        if (amountMinor > ceiling - spent) {
            throw OverCeiling("GA decision $decisionId lets $ceiling be spent; $spent is already signed off, so $amountMinor more exceeds it (PM-FUND-006)")
        }
    }

    /**
     * The management board decides an urgent repair or non-deferrable expense without a further meeting (Rule: PM-VOTE-009)
     * only under a passed decision's standing authorisation, in force on today's Sofia date, and only while this amount and
     * every earlier disbursement not cancelled that cites the decision — under either of its ids (PM-VOTE-013), whatever
     * path it was signed off on — stay within its cap: the same arithmetic as a spending ceiling (PM-FUND-006). No spending
     * mark is asked after. What counts as urgent is the board's judgment, recorded as its reason. Read under the entrance's lock.
     */
    // Rule: PM-VOTE-009
    // Rule: PM-VOTE-013
    private fun withinStanding(entranceId: UUID, decisionId: String, amountMinor: Long) {
        val standing = requireNotNull(decisions.standingAuthorisation(entranceId, decisionId)) {
            "no passed GA decision of this entrance gives $decisionId a standing authorisation: nothing urgent is signed off without one (PM-VOTE-009)"
        }
        val today = today()
        if (!standing.inForceOn(today)) {
            throw AuthorisationNotInForce("the standing authorisation of GA decision $decisionId is not in force on $today (PM-VOTE-009)")
        }
        val decision = standing.decisionId ?: decisionId
        val earlier = disbursements.findByEntranceId(entranceId).filter { it.decisionId != null && it.status != DisbursementStatus.CANCELLED.name }
        val canonical = earlier.mapNotNull { it.decisionId }.distinct()
            .associateWith { cited -> if (cited == decisionId) decision else decisions.standingAuthorisation(entranceId, cited)?.decisionId ?: cited }
        val spent = earlier.filter { canonical[it.decisionId] == decision }.sumOf { it.amountMinor }
        if (amountMinor > standing.capMinor - spent) {
            throw OverCeiling("GA decision $decisionId lets the board spend ${standing.capMinor} as urgent; $spent is already signed off, so $amountMinor more exceeds it (PM-VOTE-009)")
        }
    }

    private fun DisbursementPurpose.asSpending(): SpendingPurpose = when (this) {
        DisbursementPurpose.WORKS -> SpendingPurpose.WORKS
        DisbursementPurpose.PASSPORT_MEASURE -> SpendingPurpose.PASSPORT_MEASURE
        DisbursementPurpose.GA_PURPOSE -> SpendingPurpose.GA_PURPOSE
    }

    /** One write at a time per entrance, so two emergencies cannot both pass the cap (PM-FUND-008) nor two payouts close one disbursement. */
    private fun lock(entranceId: UUID) {
        jdbc.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?, 0))", Int::class.java, "fund:$entranceId")
    }

    /**
     * Only the party holding the fund's account signs off, pays out or cancels a disbursement (Rule: PM-FUND-007): the
     * holder, for the record. [party] is who the sign-in says acts; null with sign-in off, where the holder is the only
     * party who could have.
     */
    private fun holder(fund: FundAccountRow, party: UUID?, act: String): UUID {
        val holder = fund.holderParty
            ?: throw FundUnsignable("the fund account's holder is not a registered party, so nobody can $act a disbursement (PM-FUND-007)")
        if (party != null && party != holder) throw NotTheHolder("only the party holding the fund's account can $act a disbursement (PM-FUND-007)")
        return holder
    }

    /** The entrance's disbursement, still committed — neither paid out nor cancelled. */
    private fun open(entranceId: UUID, disbursementId: UUID): FundDisbursementRow {
        val row = disbursements.findById(disbursementId).orElse(null)?.takeIf { it.entranceId == entranceId }
            ?: throw NoSuchElementException("entrance $entranceId has no disbursement $disbursementId")
        if (row.status != DisbursementStatus.COMMITTED.name) {
            throw DisbursementClosed("disbursement $disbursementId is already ${row.status.lowercase()}")
        }
        return row
    }

    // What each request asked, field by field, for its Idempotency-Key's hash (DEVBRIEF §8).
    private fun CommitDisbursement.asRequest() = mapOf(
        "amountMinor" to amountMinor, "purpose" to purpose, "authorisedBy" to authorisedBy?.toString(), "decisionId" to decisionId,
        "emergencyJustification" to emergencyJustification, "passportMeasure" to passportMeasure,
    ) + (urgentReason?.let { mapOf("urgentReason" to it) } ?: emptyMap())   // absent when none, so earlier keys still match

    private fun PayDisbursement.asRequest(disbursementId: UUID) =
        mapOf("disbursementId" to disbursementId.toString(), "paidOn" to paidOn.toString(), "paidBy" to paidBy?.toString())

    private fun CancelDisbursement.asRequest(disbursementId: UUID) =
        mapOf("disbursementId" to disbursementId.toString(), "cancelledBy" to cancelledBy?.toString(), "reason" to reason)

    private fun today(): LocalDate = LocalDate.parse(toSofiaDate(clock.instant()))   // a Sofia calendar day (PM-SYS-004)

    private fun fundAccount(entranceId: UUID): FundAccountRow =
        accounts.findByEntranceId(entranceId).firstOrNull { it.purpose == FundPurpose.REPAIR_RENEWAL.name }
            ?: throw NoSuchElementException("entrance $entranceId has no repair and renewal fund account (PM-FUND-001)")
}
