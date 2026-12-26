package zues.app.money

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.kernel.calendarDaysBetween
import java.time.LocalDate
import java.util.UUID

/**
 * Ageing bands for arrears (Rule: PM-DEBT-001). These are an accounting convention — 0–30 /
 * 31–60 / 61–90 / 90+ days overdue — not statutory numbers, which is why the edges are marked
 * `not-legal`. `CURRENT` is an amount not yet due.
 */
object Ageing {
    val BANDS = listOf("CURRENT", "0-30", "31-60", "61-90", "90+")
    private val EDGES = listOf(30L, 60L, 90L)   // not-legal: accounting ageing bands, a convention not a statute

    fun band(overdueDays: Long): String {
        if (overdueDays < 0) return BANDS.first()          // not yet due — CURRENT
        val i = EDGES.indexOfFirst { overdueDays <= it }
        return if (i < 0) BANDS.last() else BANDS[i + 1]
    }
}

data class AgeingBucket(val band: String, val amountMinor: Long)

/**
 * A unit's outstanding, aged (Rule: PM-DEBT-001). `totalMinor` is everything still owed; the
 * buckets split it by how overdue each charge is as of the read date. Every band is present,
 * in order, so the shape is stable for a caller. `oldestDebt` is the oldest debt still open — the one
 * that fell due first — absent when nothing is owed. `advanceMinor` is the credit the unit holds from
 * overpayments made by the read date, and `netMinor` what it still owes after that credit — never below
 * zero; `totalMinor` and the buckets stay gross, because an advance settles no particular debt.
 */
data class UnitArrears(
    val unitId: UUID,
    val asOf: String,
    val totalMinor: Long,
    val buckets: List<AgeingBucket>,
    val oldestDebt: OldestDebt? = null,
    val advanceMinor: Long = 0,
    val netMinor: Long = totalMinor,
    /** What the general assembly remitted of the unit's debt by the read date (Rule: PM-DEBT-010) — already out of `totalMinor`, never counted as paid. */
    val remittedMinor: Long = 0,
    /** The furthest dunning step of the escalation running on the read date (Rule: PM-DEBT-009) — absent when none is. */
    val dunningStep: DunningStage? = null,
)

/**
 * A unit's oldest debt still open (Rule: PM-DEBT-002): the day it fell due, and how far past it the read date is — 0 while
 * not yet due. A debt whose decision is not yet announced has no due day and is never the oldest. [dueBy] names what set
 * the day (Rule: PM-DEBT-001): the term its decision states, or the law's payment term.
 */
data class OldestDebt(val dueOn: LocalDate, val overdueDays: Long, val dueBy: DueBy = DueBy.PAYMENT_TERM_DAYS)

/**
 * A debt the payer can name (Rule: PM-DEBT-008): the date a payment designates it by, the day it fell due and what is
 * still outstanding on it. [dueOn] is none while the decision that set the charge is not announced (PM-DEBT-002).
 */
data class OpenDebt(val debtDate: LocalDate, val dueOn: LocalDate?, val outstandingMinor: Long)

/**
 * An entrance's arrears in one read (Rule: PM-DEBT-001): every unit that owes something on the read
 * date, aged as its own read ages it, largest first, and what they owe together — gross, the credit
 * their advances cover, and net, so `totalMinor − advanceMinor = netMinor`. A unit's advance covers only
 * that unit's debt (money never moves between units, PM-PMC-008): a surplus shows on the unit's own
 * figure, not here. A unit with an open debt is listed even when its advance covers it; a unit owing
 * nothing is left out, whatever advance it holds.
 */
data class EntranceArrears(
    val entranceId: UUID,
    val asOf: String,
    val totalMinor: Long,
    val units: List<UnitArrears>,
    val advanceMinor: Long = 0,
    val netMinor: Long = totalMinor,
)

/**
 * Arrears ageing for a unit (Rule: PM-DEBT-001). Reads the unit's receivable postings made by the
 * read date — and its advance postings, for the credit it holds — — a charge is owed until a payment posts its credit (ADR-006), and a payment made
 * after the read date had not reduced it yet. A charge falls due on the term its decision states (PM-GA-025), or else
 * `PAYMENT_TERM_DAYS` after its term begins — the later of its value date and its decision's announcement ([TermStarts],
 * Rule: PM-DEBT-002) — either through the one deadline utility ([dueOf]), a weekend or holiday moving it to the next working day (Rule: PM-SYS-005). The
 * term is the one in force on the day it begins, not on the read date (Rule: PM-SYS-002): the read date picks which
 * postings count, never when a debt fell due. Overdue days are counted from that due date, a debt not yet due — or
 * whose decision is not yet announced — is CURRENT, and a payment's credit is banded with the debt it settled.
 *
 * [termOn] is the payment term in force on a date. It is passed in so that a test can supply two
 * terms; the running service reads it from the law catalogue, the only home of the number.
 */
@Service
class ArrearsService(private val postings: PostingRepository, private val termOn: (LocalDate) -> Long) {

    @Autowired
    constructor(postings: PostingRepository) : this(postings, ::paymentTermOn)

    /** The unit's dunning steps (Rule: PM-DEBT-009), to show how far each escalation has come; none read where unset. */
    @Autowired(required = false)
    var dunning: DunningStepRepository? = null

    /** Rule: PM-DEBT-002 — where each debt's term begins; each debt's own date where unset (a service built bare, in a test). */
    @Autowired(required = false)
    var starts: TermStarts = TermStarts.OwnDate

    @Transactional(readOnly = true)
    fun forUnit(unitId: UUID, asOf: LocalDate): UnitArrears =
        aged(
            unitId, postings.findByUnitIdAndAccount(unitId, Ledger.RECEIVABLE), postings.findByUnitIdAndAccount(unitId, Ledger.ADVANCE), asOf,
            postings.findByUnitIdAndAccount(unitId, Ledger.REMITTED), dunning?.findByUnitId(unitId).orEmpty(),
        )

    /**
     * Rule: PM-DEBT-008 — what a payment valued on [asOf] can settle, the oldest first: the list the allocation itself
     * works from, so a date offered here is never one a designation is refused for. It is not the arrears of that date:
     * a credit recorded after [asOf] has already closed its debt here, as it has for that payment, where [forUnit] does
     * not count it yet. Rule: PM-SYS-002, PM-DEBT-002, PM-SYS-005 — each open debt falls due as in [forUnit]: the term in
     * force on the day it begins, from its decision's announcement, through the one deadline utility.
     */
    @Transactional(readOnly = true)
    fun openDebts(unitId: UUID, asOf: LocalDate): List<OpenDebt> {
        val receivables = postings.findByUnitIdAndAccount(unitId, Ledger.RECEIVABLE)
        val open = Ledger.openDebts(receivables, asOf).sortedBy { it.valueDate }
        val begun = if (open.isEmpty()) emptyMap() else starts.of(receivables)
        return open.map { OpenDebt(it.valueDate, dueOf(begun[it.valueDate], termOn)?.on, it.outstandingMinor) }
    }

    /** Rule: PM-DEBT-001 — the entrance's receivable and advance postings, unit by unit, each aged exactly as [forUnit] ages it. */
    @Transactional(readOnly = true)
    fun forEntrance(entranceId: UUID, asOf: LocalDate): EntranceArrears {
        val advances = postings.findByEntranceIdAndAccount(entranceId, Ledger.ADVANCE).groupBy { it.unitId }
        val remitted = postings.findByEntranceIdAndAccount(entranceId, Ledger.REMITTED).groupBy { it.unitId }
        val steps = dunning?.findByEntranceId(entranceId).orEmpty().groupBy { it.unitId }
        val receivables = postings.findByEntranceIdAndAccount(entranceId, Ledger.RECEIVABLE).filter { it.unitId != null }
        val begun = starts.byUnit(receivables.filter { !it.valueDate.isAfter(asOf) })
        val owing = receivables
            .groupBy { it.unitId!! }
            .map { (unitId, rows) -> aged(unitId, rows, advances[unitId].orEmpty(), asOf, remitted[unitId].orEmpty(), steps[unitId].orEmpty(), begun[unitId]) }
            .filter { it.totalMinor > 0 }
            .sortedWith(compareByDescending<UnitArrears> { it.totalMinor }.thenBy { it.unitId })
        return EntranceArrears(
            entranceId, asOf.toString(), owing.sumOf { it.totalMinor }, owing,
            advanceMinor = owing.sumOf { minOf(it.advanceMinor, it.totalMinor) }, netMinor = owing.sumOf { it.netMinor },
        )
    }

    private fun aged(
        unitId: UUID, receivables: List<PostingRow>, advances: List<PostingRow>, asOf: LocalDate, remitted: List<PostingRow> = emptyList(),
        steps: List<DunningStepRow> = emptyList(), termStarts: Map<LocalDate, DebtTerm?>? = null,
    ): UnitArrears {
        val rows = receivables.filter { !it.valueDate.isAfter(asOf) }
        // Rule: PM-DEBT-001 — the unit's credit from overpayments made by the read date (an ADVANCE credit is negative).
        val advanceMinor = -advances.filter { !it.valueDate.isAfter(asOf) }.sumOf { it.amountMinor }
        val totalMinor = rows.sumOf { it.amountMinor }
        // Rule: PM-SYS-002, PM-DEBT-002, PM-SYS-005 — each debt falls due the term in force on the day it begins after it,
        // through the one deadline utility. Only the debts raised by the read date are looked up, open or settled: a read
        // date before any term has none, and reads as nothing owed; a debt begun before any term stops the read — the
        // unit's and its entrance's — naming the missing constant. A debt with no due day yet is CURRENT.
        val begun = termStarts ?: if (rows.isEmpty()) emptyMap() else starts.of(rows)
        val due = rows.map { Ledger.debtDate(it) }.distinct().associateWith { dueOf(begun[it], termOn) }
        val byBand = rows
            .groupBy { row -> due.getValue(Ledger.debtDate(row))?.on?.let { Ageing.band(calendarDaysBetween(it, asOf)) } ?: Ageing.BANDS.first() }
            .mapValues { (_, ps) -> ps.sumOf { it.amountMinor } }
        // The oldest debt still open: a charge's date whose postings — the charge and the credits that settled it — net
        // above zero. The oldest is the one that fell due first, which a change of term can make a later charge.
        val oldestDue = rows.groupBy { Ledger.debtDate(it) }
            .filterValues { debt -> debt.sumOf { it.amountMinor } > 0 }
            .keys.mapNotNull { due.getValue(it) }.minByOrNull { it.on }
        return UnitArrears(
            unitId = unitId,
            asOf = asOf.toString(),
            totalMinor = totalMinor,
            buckets = Ageing.BANDS.map { AgeingBucket(it, byBand[it] ?: 0) },
            oldestDebt = oldestDue?.let { OldestDebt(it.on, maxOf(0, calendarDaysBetween(it.on, asOf)), it.by) },
            advanceMinor = advanceMinor,
            netMinor = maxOf(0, totalMinor - advanceMinor),
            // Rule: PM-DEBT-010 — the remissions recorded by the read date, shown as such (a REMITTED debit is positive).
            remittedMinor = remitted.filter { !it.valueDate.isAfter(asOf) }.sumOf { it.amountMinor },
            // Rule: PM-DEBT-009 — how far the unit's running escalation has come by the read date.
            dunningStep = Escalation.current(steps, receivables, asOf).maxOfOrNull { DunningStage.valueOf(it.step) },
        )
    }
}
