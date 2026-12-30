package zues.app.money

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.registry.Units
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/** An owner of record of a unit: the party and the share of its title (an exact decimal, e.g. "0.5"). */
data class OwnerOfRecord(val partyId: UUID, val share: String)

/**
 * One owner period of a unit and what accrued in it (Rule: PM-DEBT-012): `[from, until)` — `from` absent for the
 * period before the first transfer the registry records, `until` absent for the period still running on the read
 * day. [chargedMinor] is what the period's owners were charged ([SaleSplit] says which charges are theirs), [settledMinor] what has been credited
 * against those debts by the read day (payments and remissions, as they were allocated — never re-allocated
 * here), [outstandingMinor] the difference: what the period's owners still owe.
 */
data class OwnerPeriodArrears(
    val from: LocalDate?,
    val until: LocalDate?,
    val owners: List<OwnerOfRecord>,
    val chargedMinor: Long,
    val settledMinor: Long,
    val outstandingMinor: Long,
)

/**
 * A unit's arrears split by which owners owe each debt (Rule: PM-DEBT-012, PM-ORG-011), oldest period first. The
 * periods' outstanding sums to [totalMinor] — the unit's gross outstanding on the read day. Nothing is posted or
 * moved by the read.
 */
data class ArrearsByOwner(val unitId: UUID, val on: LocalDate, val totalMinor: Long, val periods: List<OwnerPeriodArrears>)

/** Rule: PM-DEBT-012 — the split, pure so it is proved without a database. */
object OwnerSplit {

    /** An owner period before its balance is known. */
    data class Period(val from: LocalDate?, val until: LocalDate?, val owners: List<OwnerOfRecord>)

    /**
     * The unit's owner periods up to [on]. A transfer is a day among [candidateDays] on which the unit's owners of
     * record ([ownersOn]) differ from the day before's — a new party, a party gone or a share changed. With none,
     * one open period with the owners of [on].
     */
    // Rule: PM-DEBT-012
    fun periods(candidateDays: List<LocalDate>, on: LocalDate, ownersOn: (LocalDate) -> List<OwnerOfRecord>): List<Period> {
        val transfers = candidateDays.filter { !it.isAfter(on) }.distinct().sorted()
            .filter { ownersOn(it).toSet() != ownersOn(it.minusDays(1)).toSet() }
        if (transfers.isEmpty()) return listOf(Period(null, null, ownersOn(on)))
        val before = Period(null, transfers.first(), ownersOn(transfers.first().minusDays(1)))
        return listOf(before) + transfers.mapIndexed { i, day -> Period(day, transfers.getOrNull(i + 1), ownersOn(day)) }
    }

    /**
     * The parts of one charge of [month] falling due on [dueDay], by owner period under [split] (Rule: PM-ORG-011).
     * Exact minor units: under BY_DAYS each period takes its days' share rounded down, the latest the remainder.
     */
    // Rule: PM-ORG-011
    fun portions(split: SaleSplit, periods: List<Period>, amountMinor: Long, month: YearMonth, dueDay: LocalDate): List<Pair<Int, Long>> {
        fun periodOf(day: LocalDate) = periods.indexOfFirst { it.contains(day) }
        return when (split) {
            SaleSplit.BY_DUE_DAY -> listOf(periodOf(dueDay) to amountMinor)
            SaleSplit.TO_SELLER -> listOf(periodOf(month.atDay(1)) to amountMinor)
            SaleSplit.BY_DAYS -> {
                val days = (1..month.lengthOfMonth()).groupingBy { periodOf(month.atDay(it)) }.eachCount().toSortedMap().toList()
                val whole = days.map { (period, n) -> period to Math.multiplyExact(amountMinor, n.toLong()) / month.lengthOfMonth() }
                whole.dropLast(1) + (whole.last().first to amountMinor - whole.dropLast(1).sumOf { it.second })
            }
        }
    }

    /**
     * Each debt — a charge and the credits that name it (Ledger.debtDate) — in the parts [portionsOf] gives its charges.
     * A credit stays with the debt it settled, so a payment is never re-allocated across a transfer; where a debt has
     * two parts, the earlier owners' part is credited first, as the oldest accrual (no payment records who paid).
     */
    // Rule: PM-DEBT-012
    fun shares(rows: List<PostingRow>, portionsOf: (PostingRow) -> List<Pair<Int, Long>>): List<DebtShare> =
        rows.groupBy(Ledger::debtDate).flatMap { (debtDate, debt) ->
            val charged = debt.filter { it.amountMinor > 0 }.flatMap(portionsOf).groupBy({ it.first }, { it.second })
                .mapValues { it.value.sum() }.toSortedMap()
            var left = -debt.filter { it.amountMinor < 0 }.sumOf { it.amountMinor }
            val parts = charged.map { (period, amount) ->
                val settled = if (period == charged.lastKey()) left else minOf(left, amount)
                left -= settled
                DebtShare(debtDate, period, amount, settled)
            }
            // A credit with no charge counted beside it stays with the owners of the debt's own period.
            parts.ifEmpty { debt.filter { it.amountMinor < 0 }.flatMap(portionsOf).map { DebtShare(debtDate, it.first, 0, -it.second) } }
        }

    /** The shares summed by owner period, every period present. */
    // Rule: PM-DEBT-012
    fun totals(attributed: Attributed): List<OwnerPeriodArrears> {
        val byPeriod = attributed.shares.groupBy { it.period }
        return attributed.periods.mapIndexed { i, period ->
            val shares = byPeriod[i].orEmpty()
            val charged = shares.sumOf { it.chargedMinor }
            val settled = shares.sumOf { it.settledMinor }
            OwnerPeriodArrears(period.from, period.until, period.owners.sortedBy { it.partyId.toString() }, charged, settled, charged - settled)
        }
    }

    private fun Period.contains(day: LocalDate) = (from == null || !day.isBefore(from)) && (until == null || day.isBefore(until))
}

/**
 * Rule: PM-DEBT-012 — a unit's arrears by owner period, attributed by [OwnerAttribution]. No day asked is the legal
 * today, the Europe/Sofia date (Rule: PM-SYS-004).
 */
@Service
class ArrearsByOwnerService(
    private val postings: PostingRepository,
    private val units: Units,
    private val attribution: OwnerAttribution,
    private val clock: Clock,
) {
    // Rule: PM-DEBT-012, PM-ORG-011
    @Transactional(readOnly = true)
    fun forUnit(unitId: UUID, on: LocalDate?): ArrearsByOwner {
        val day = on ?: LocalDate.parse(toSofiaDate(clock.instant()))
        val entranceId = units.entranceOf(unitId) ?: throw NoSuchElementException("no unit $unitId")
        val receivables = postings.findByUnitIdAndAccount(unitId, Ledger.RECEIVABLE).filter { !it.valueDate.isAfter(day) }
        val periods = OwnerSplit.totals(attribution.of(entranceId, unitId, receivables, day))
        return ArrearsByOwner(unitId, day, periods.sumOf { it.outstandingMinor }, periods)
    }
}
