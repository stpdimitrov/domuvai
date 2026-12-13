package zues.app.money

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.registry.Holdings
import zues.app.registry.OwnershipChanges
import zues.app.registry.TitleRole
import zues.app.registry.Units
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/** An owner of record of a unit: the party and the share of its title (an exact decimal, e.g. "0.5"). */
data class OwnerOfRecord(val partyId: UUID, val share: String)

/**
 * One owner period of a unit and what accrued in it (Rule: PM-DEBT-012): `[from, until)` — `from` absent for the
 * period before the first transfer the registry records, `until` absent for the period still running on the read
 * day. [chargedMinor] is what was charged for debts dated in the period, [settledMinor] what has been credited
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
 * A unit's arrears split by who owned it when each debt accrued (Rule: PM-DEBT-012), oldest period first. The
 * periods' outstanding sums to [totalMinor] — the unit's gross outstanding on the read day. Nothing is posted or
 * moved by the read: a transfer leaves each debt with the owners of its own date.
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
     * Each debt — a charge and the credits that name it (Ledger.debtDate) — goes to the period its own date falls
     * in: the debt accrued to whoever owned the unit then, whenever it is read. A credit stays with the debt it
     * settled, so a payment is never re-allocated across a transfer. Only postings made by [on] count.
     */
    // Rule: PM-DEBT-012
    fun split(receivables: List<PostingRow>, on: LocalDate, periods: List<Period>): List<OwnerPeriodArrears> {
        val byPeriod = receivables.filter { !it.valueDate.isAfter(on) }
            .groupBy { row -> periods.indexOfFirst { it.contains(Ledger.debtDate(row)) } }
        return periods.mapIndexed { i, period ->
            val rows = byPeriod[i].orEmpty()
            val charged = rows.filter { it.amountMinor > 0 }.sumOf { it.amountMinor }
            val settled = -rows.filter { it.amountMinor < 0 }.sumOf { it.amountMinor }
            OwnerPeriodArrears(period.from, period.until, period.owners.sortedBy { it.partyId.toString() }, charged, settled, charged - settled)
        }
    }

    private fun Period.contains(day: LocalDate) = (from == null || !day.isBefore(from)) && (until == null || day.isBefore(until))
}

/**
 * Rule: PM-DEBT-012 — a unit's arrears by owner period. Who owned the unit when is read only through the registry's
 * published answers: the days ownership changed hands in the entrance ([OwnershipChanges]) and the owners' titles in
 * force on a day ([Holdings], role OWN). No day asked is the legal today, the Europe/Sofia date (Rule: PM-SYS-004).
 */
@Service
class ArrearsByOwnerService(
    private val postings: PostingRepository,
    private val units: Units,
    private val holdings: Holdings,
    private val changes: OwnershipChanges,
    private val clock: Clock,
) {
    // Rule: PM-DEBT-012
    @Transactional(readOnly = true)
    fun forUnit(unitId: UUID, on: LocalDate?): ArrearsByOwner {
        val day = on ?: LocalDate.parse(toSofiaDate(clock.instant()))
        val entranceId = units.entranceOf(unitId) ?: throw NoSuchElementException("no unit $unitId")
        val ownersOn = { d: LocalDate ->
            holdings.inForce(entranceId, d, TitleRole.OWN).holdings.filter { it.unitId == unitId }.map { OwnerOfRecord(it.partyId, it.share) }
        }
        val periods = OwnerSplit.split(
            postings.findByUnitIdAndAccount(unitId, Ledger.RECEIVABLE), day, OwnerSplit.periods(changes.changedOn(entranceId, day), day, ownersOn),
        )
        return ArrearsByOwner(unitId, day, periods.sumOf { it.outstandingMinor }, periods)
    }
}
