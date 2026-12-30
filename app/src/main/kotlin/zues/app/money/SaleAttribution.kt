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

/**
 * Where a charge's attribution came from (Rule: PM-ORG-011): the journal posted, the charge run whose basis was read
 * (none for a charge outside a run) and the convention applied — the run's recorded one, or the deployment's.
 */
data class AttributionSource(val journalId: UUID, val runId: UUID?, val saleSplit: SaleSplit)

/** A unit's owner periods and each debt's parts in them; [sources], what each charge's split was read from (none with one period). */
data class Attributed(val periods: List<OwnerSplit.Period>, val shares: List<DebtShare>, val sources: List<AttributionSource> = emptyList())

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
        val recorded = LinkedHashMap<UUID, Convention>()
        val shares = OwnerSplit.shares(rows) { charge ->
            val convention = recorded.getOrPut(charge.journalId) { conventionOf(charge.journalId) }
            val month = convention.month ?: YearMonth.from(Ledger.debtDate(charge))
            val due = dueOf(begun[Ledger.debtDate(charge)], termOn)?.on
            OwnerSplit.portions(convention.split, periods, charge.amountMinor, month, minOf(due ?: month.atEndOfMonth(), month.atEndOfMonth()))
        }
        return Attributed(periods, shares, recorded.map { (journal, c) -> AttributionSource(journal, c.runId, c.split) })
    }

    private class Convention(val split: SaleSplit, val month: YearMonth?, val runId: UUID?)

    private fun conventionOf(journalId: UUID): Convention {
        val run = runs.findById(journalId).orElse(null) ?: correctedBy(journalId) ?: return Convention(setting, null, null)
        val split = ObjectMapper().readTree(run.basis.json).get("saleSplit")?.asText()?.let(SaleSplit::valueOf)
        return Convention(split ?: setting, YearMonth.parse(run.period), run.id)
    }

    /** The run of the charge line a note corrects (Rule: PM-FEE-015 — a note's journal is the note), or none. */
    private fun correctedBy(journalId: UUID): ChargeRunRow? = notes.findAllById(listOf(journalId)).firstOrNull()
        ?.let { lines.findById(it.chargeLineId).orElse(null) }
        ?.let { runs.findById(it.chargeRunId).orElse(null) }
}
