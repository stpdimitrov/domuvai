package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import zues.app.registry.Holdings
import zues.app.registry.OwnershipChanges
import zues.app.registry.TitleRole
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/**
 * Whose a month's charge is when a unit changes hands (Rule: PM-ORG-011). ЗУЕС sets no convention, so this is product
 * data, not a legal number: the deployment's `domuvai.money.sale-split`, recorded in each run's basis. It only says who
 * the debtor is: the charge stays whole on the unit, and nothing is posted or moved.
 */
enum class SaleSplit {
    /** The whole charge is the owner's of record on the day it falls due, or on its month's last day if it falls due later. */
    BY_DUE_DAY,

    /** Pro rata by calendar day of the charge's month, the rounding remainder to the buyer. */
    BY_DAYS,

    /** The whole charge is the owner's of record on the first day of its month. */
    TO_SELLER,
}

/** A debt's part that falls in one owner period (an index into the periods), with what has been credited against it. */
data class DebtShare(val debtDate: LocalDate, val period: Int, val chargedMinor: Long, val settledMinor: Long) {
    val outstandingMinor get() = chargedMinor - settledMinor
}

/** A unit's owner periods and each debt's parts in them. */
data class Attributed(val periods: List<OwnerSplit.Period>, val shares: List<DebtShare>)

/**
 * Rule: PM-ORG-011, PM-DEBT-012 — who owes which part of a unit's debts. Who owned the unit when is read only through
 * the registry's published answers ([OwnershipChanges], [Holdings]). A run's charges, and the credit and debit notes on
 * them, follow the run's month and the convention its basis records; any other charge, and a run stored before it was
 * recorded, follows the deployment's. A debt's due day is the arrears' own ([dueOf]), but never later than the end of the
 * charge's month, which also stands for one with no due day yet: a month that ended before a sale stays with the seller,
 * whatever term is announced and whenever it is read.
 */
@Component
class OwnerAttribution(
    private val holdings: Holdings,
    private val changes: OwnershipChanges,
    private val runs: ChargeRunRepository,
    private val notes: ChargeNoteRepository,
    private val lines: ChargeLineRepository,
    private val starts: TermStarts,
    private val setting: SaleSplit,
    private val termOn: (LocalDate) -> Long,
) {
    @Autowired
    constructor(
        holdings: Holdings, changes: OwnershipChanges, runs: ChargeRunRepository, notes: ChargeNoteRepository,
        lines: ChargeLineRepository, starts: TermStarts,
        @Value("\${domuvai.money.sale-split:BY_DUE_DAY}") setting: SaleSplit,
    ) : this(holdings, changes, runs, notes, lines, starts, setting, ::paymentTermOn)

    /** [rows] are the unit's receivable postings the caller counts as of [on]. */
    // Rule: PM-ORG-011, PM-DEBT-012
    fun of(entranceId: UUID, unitId: UUID, rows: List<PostingRow>, on: LocalDate): Attributed {
        val periods = OwnerSplit.periods(changes.changedOn(entranceId, on), on) { day ->
            holdings.inForce(entranceId, day, TitleRole.OWN).holdings.filter { it.unitId == unitId }.map { OwnerOfRecord(it.partyId, it.share) }
        }
        // With one owner period there is nothing to choose between: no term and no run is read.
        if (periods.size == 1) return Attributed(periods, OwnerSplit.shares(rows) { listOf(0 to it.amountMinor) })
        val begun = starts.of(rows)
        val recorded = HashMap<UUID, Pair<SaleSplit, YearMonth?>>()
        return Attributed(periods, OwnerSplit.shares(rows) { charge ->
            val (split, billed) = recorded.getOrPut(charge.journalId) { conventionOf(charge.journalId) }
            val month = billed ?: YearMonth.from(Ledger.debtDate(charge))
            val due = dueOf(begun[Ledger.debtDate(charge)], termOn)?.on
            OwnerSplit.portions(split, periods, charge.amountMinor, month, minOf(due ?: month.atEndOfMonth(), month.atEndOfMonth()))
        })
    }

    private fun conventionOf(journalId: UUID): Pair<SaleSplit, YearMonth?> {
        val run = runs.findById(journalId).orElse(null) ?: correctedBy(journalId) ?: return setting to null
        val split = ObjectMapper().readTree(run.basis.json).get("saleSplit")?.asText()?.let(SaleSplit::valueOf)
        return (split ?: setting) to YearMonth.parse(run.period)
    }

    /** The run of the charge line a note corrects (Rule: PM-FEE-015 — a note's journal is the note), or none. */
    private fun correctedBy(journalId: UUID): ChargeRunRow? = notes.findAllById(listOf(journalId)).firstOrNull()
        ?.let { lines.findById(it.chargeLineId).orElse(null) }
        ?.let { runs.findById(it.chargeRunId).orElse(null) }
}
