package zues.app.money

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.Constant
import zues.law.DEFAULT_INTEREST_DAY_BASIS
import zues.law.ENGINE_VERSION
import zues.law.constantInForce
import zues.law.defaultInterestOn
import zues.law.defaultInterestRateOn
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/** A run of days one unpaid base bore interest over, both ends counted (Rule: PM-DEBT-006). */
data class InterestSegment(val from: LocalDate, val through: LocalDate, val baseMinor: Long, val interestMinor: Long)

/**
 * One charge's default interest (Rule: PM-DEBT-006): the charge by its date, the day it fell due, what is still unpaid
 * of it on the asked day, and the interest it bore — one segment per base, a partial payment starting a new one.
 */
data class ChargeInterest(
    val debtDate: LocalDate, val dueOn: LocalDate, val unpaidMinor: Long, val interestMinor: Long, val segments: List<InterestSegment>,
)

/**
 * A unit's default interest on its arrears up to [on], per charge and in total (Rule: PM-DEBT-006). Computed, never
 * posted. [basis] is the canonical JSON [basisHash] is taken over, so a reader can check one against the other; the
 * figures are those of the law in force on each day under [lawVersion], by [engineVersion].
 */
data class UnitDefaultInterest(
    val unitId: UUID, val on: LocalDate, val totalMinor: Long, val charges: List<ChargeInterest>,
    val basis: String, val basisHash: String, val lawVersion: String, val engineVersion: String,
)

/** Rule: PM-DEBT-006 — no statutory rate (or day basis) is in force for a day the interest needs: no figure, never zero. */
class DefaultInterestAwaitingValue(on: LocalDate) :
    RuntimeException("PM-DEBT-006: the statutory default interest rate is awaiting its value — no interest can be computed to $on")

/**
 * Rule: PM-DEBT-006 — statutory default interest on a unit's arrears, read-only. Each charge (the receivable debits of
 * one date) falls due as the arrears read has it: on the term its decision states, or the payment term in force on the
 * day its term begins — the later of its date and its decision's announcement — through the one deadline utility (Rule:
 * PM-DEBT-001, PM-DEBT-002, PM-SYS-002, PM-SYS-005), the basis naming which set it; its unpaid remainder bears interest from the day after that moved due day through [forUnit]'s day. A
 * charge whose decision is not yet announced has no due day: it bears none and is not listed. Every
 * credit that settled the charge — a payment's allocation, a remission — lowers the base from its own value date, that
 * day included, so a partial payment recalculates the interest from then on; a credit valued after the asked day has
 * not. Each segment goes through the law's `defaultInterestOn`, which rounds it once, half-up, to the cent.
 *
 * While the law holds no rate or no day basis for the asked day, or for any day a segment covers, the answer is
 * [DefaultInterestAwaitingValue] — even for a unit with nothing overdue, so a zero never stands in for a missing rate.
 *
 * [table] is the law's own when null; a test passes figures of its own.
 */
@Service
class DefaultInterestService(
    private val postings: PostingRepository,
    private val clock: Clock,
    private val termOn: (LocalDate) -> Long,
    private val table: List<Constant>?,
) {
    @Autowired
    constructor(postings: PostingRepository, clock: Clock) : this(postings, clock, ::paymentTermOn, null)

    /** Rule: PM-DEBT-002 — where each charge's term begins; each charge's own date where unset (a service built bare, in a test). */
    @Autowired(required = false)
    var starts: TermStarts = TermStarts.OwnDate

    /** Rule: PM-SYS-004 — no day asked is the legal today: the Europe/Sofia date of the clock's instant, never the UTC one. */
    // Rule: PM-DEBT-006, PM-DEBT-002, PM-SYS-004
    // TODO(legal): PM-DEBT-006 — the rate from 2026 is a recommended answer, unverified; a day before 2026, or of a
    // half-year with no ECB reference held, is awaiting value.
    @Transactional(readOnly = true)
    fun forUnit(unitId: UUID, on: LocalDate?): UnitDefaultInterest {
        val day = on ?: LocalDate.parse(toSofiaDate(clock.instant()))
        val rate = if (table == null) defaultInterestRateOn(day.toString()) else defaultInterestRateOn(day.toString(), table)
        if (rate == null || inForce(DEFAULT_INTEREST_DAY_BASIS, day) == null) {
            throw DefaultInterestAwaitingValue(day)
        }
        val receivables = postings.findByUnitIdAndAccount(unitId, Ledger.RECEIVABLE).filter { !it.valueDate.isAfter(day) }
        val begun = if (receivables.isEmpty()) emptyMap() else starts.of(receivables)
        val due = HashMap<LocalDate, Due>()
        val charges = receivables
            .groupBy(Ledger::debtDate)
            .filterKeys { !it.isAfter(day) }
            .toSortedMap()
            .mapNotNull { (debtDate, rows) -> dueOf(begun[debtDate], termOn)?.let { due[debtDate] = it; accrue(debtDate, it.on, rows, day) } }
            .filter { it.unpaidMinor > 0 || it.interestMinor > 0 }
        val basis = BasisJson.canonical(
            mapOf(
                "rule" to "PM-DEBT-006", "unitId" to unitId.toString(), "legalDate" to day.toString(),
                "charges" to charges.map { c ->
                    mapOf(
                        "debtDate" to c.debtDate.toString(), "dueOn" to c.dueOn.toString(), "dueBy" to due.getValue(c.debtDate).by.name,   // PM-DEBT-001
                        "segments" to c.segments.map {
                            mapOf("from" to it.from.toString(), "through" to it.through.toString(), "baseMinor" to it.baseMinor, "interestMinor" to it.interestMinor)
                        },
                    )
                },
            ),
        )
        return UnitDefaultInterest(
            unitId, day, charges.sumOf { it.interestMinor }, charges, basis, BasisJson.hash(basis), CATALOGUE_VERSION, ENGINE_VERSION,
        )
    }

    // Rule: PM-DEBT-006 — the charge's base walks its credits from the first day of delay, the day after the due day the
    // deadline utility moved (PM-SYS-005); each base is one segment.
    private fun accrue(debtDate: LocalDate, dueOn: LocalDate, rows: List<PostingRow>, on: LocalDate): ChargeInterest {
        val first = dueOn.plusDays(1)
        val charged = rows.filter { it.amountMinor > 0 }.sumOf { it.amountMinor }
        val credits = rows.filter { it.amountMinor < 0 }
        // A credit valued on or before the first day of delay lowers the base before any interest.
        var base = charged + credits.filter { !it.valueDate.isAfter(first) }.sumOf { it.amountMinor }
        var cursor = first
        val segments = mutableListOf<InterestSegment>()
        val changes = credits.filter { it.valueDate.isAfter(first) }.groupBy { it.valueDate }.toSortedMap()
        for ((paidOn, paid) in changes) {
            segment(base, cursor, paidOn.minusDays(1), on)?.let(segments::add)
            base += paid.sumOf { it.amountMinor }
            cursor = paidOn
        }
        segment(base, cursor, on, on)?.let(segments::add)
        return ChargeInterest(debtDate, dueOn, maxOf(0, base), segments.sumOf { it.interestMinor }, segments)
    }

    private fun segment(base: Long, from: LocalDate, through: LocalDate, on: LocalDate): InterestSegment? {
        if (base <= 0 || from.isAfter(through) || from.isAfter(on)) return null
        val interest = defaultInterestOn(base, from.toString(), through.toString(), table) ?: throw DefaultInterestAwaitingValue(on)
        return InterestSegment(from, through, base, interest)
    }

    private fun inForce(code: String, on: LocalDate): Constant? =
        if (table == null) constantInForce(code, on.toString()) else constantInForce(code, on.toString(), table)
}
