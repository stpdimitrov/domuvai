package zues.app.money

import org.springframework.stereotype.Component
import zues.app.assembly.GaDecisions
import zues.law.numberOn
import zues.law.statutoryDeadline
import java.time.LocalDate
import java.util.UUID

/**
 * Rule: PM-DEBT-001, PM-DEBT-002 — what a debt's due day is set from: the day its term begins ([startsOn]), the latest
 * term its decisions state on or after that day ([statedOn], PM-GA-025), and whether any of its charges stands on no
 * such stated term ([unstated]) — a run citing no decision, or a decision stating none — so the law's term applies too.
 */
data class DebtTerm(val startsOn: LocalDate, val statedOn: LocalDate? = null, val unstated: Boolean = statedOn == null)

/** Rule: PM-DEBT-001 — which source set a debt's due day: the term its decision states, or the law's default term. */
enum class DueBy { STATED_TERM, PAYMENT_TERM_DAYS }

/** A debt's due day and the source that set it (Rule: PM-DEBT-001). */
data class Due(val on: LocalDate, val by: DueBy)

/**
 * Rule: PM-DEBT-002 — the term of each of a unit's debts, by the debt's date: it begins on the later of that date and
 * the announcement of every decision its charge run cites, so a charge never falls due before its owners could know of
 * the decision that set it. None where a cited decision has no recorded announcement — it has not fallen due, and bears
 * no interest (the strictest reading: чл. 38 ал. 1 counts from the announcement, and none is known). A debt whose run
 * cites no decision (lines stored before one was kept) begins on its own date: the only date the ledger holds.
 * Rule: PM-DEBT-001 — a cited decision's stated term (PM-GA-025) on or after that beginning is carried with it.
 */
interface TermStarts {
    /** Each unit's debts, by date, and each one's term — the receivables of many units in one read. */
    fun byUnit(receivables: List<PostingRow>): Map<UUID?, Map<LocalDate, DebtTerm?>>

    /** The terms of one unit's receivables. */
    fun of(receivables: List<PostingRow>): Map<LocalDate, DebtTerm?> = byUnit(receivables).values.firstOrNull().orEmpty()

    /** Each debt begins on its own date, no term stated — the stand-in where no decision is read (a test, or a service built bare). */
    object OwnDate : TermStarts {
        override fun byUnit(receivables: List<PostingRow>) =
            receivables.groupBy { it.unitId }.mapValues { (_, rows) -> rows.map(Ledger::debtDate).associateWith { DebtTerm(it) } }
    }
}

/**
 * Rule: PM-DEBT-002, PM-DEBT-001 — [TermStarts] from the ledger and the assembly's published port (ADR-003): a charge's
 * journal is its run (one journal per run), the run's lines cite their decisions (PM-FEE-012), and
 * [GaDecisions.announcement] answers the recorded act of posting each one's protocol (PM-GA-020) and the term it states
 * (PM-GA-025). Never assembly's tables. Each run and each decision is looked up once per read.
 *
 * A stated term before the day the term begins — a charge raised after the decision's term had passed — sets no due day:
 * the debt would be due before its owners could know of it, so the law's term from that day applies (the strictest
 * reading; no rule states a term for it).
 */
@Component
class AnnouncedTermStarts(private val lines: ChargeLineRepository, private val decisions: GaDecisions) : TermStarts {
    /** A run's cited decisions: whether it cites any, the latest of their announcements — none while any is unannounced — and each one's stated term. */
    private data class Cited(val any: Boolean, val announcedOn: LocalDate?, val stated: List<LocalDate?>)

    override fun byUnit(receivables: List<PostingRow>): Map<UUID?, Map<LocalDate, DebtTerm?>> {
        val announced = HashMap<Pair<UUID, String>, Pair<LocalDate?, LocalDate?>>()
        val runs = HashMap<UUID, Cited>()
        fun cited(charge: PostingRow) = runs.getOrPut(charge.journalId) {
            val ids = lines.decisionsOf(charge.journalId)
            val read = ids.map { id ->
                announced.getOrPut(charge.entranceId to id) { decisions.announcement(charge.entranceId, id).let { it?.posting?.postedOn to it?.statedTerm } }
            }
            val days = read.map { it.first }
            Cited(ids.isNotEmpty(), if (null in days) null else days.filterNotNull().maxOrNull(), read.map { it.second })
        }
        return receivables.groupBy { it.unitId }.mapValues { (_, unit) ->
            unit.groupBy(Ledger::debtDate).mapValues { (debtDate, rows) ->
                val charges = rows.filter { it.amountMinor > 0 && it.settlesValueDate == null }.map(::cited)
                if (charges.any { it.any && it.announcedOn == null }) null
                else {
                    val startsOn = (charges.mapNotNull { it.announcedOn } + debtDate).max()
                    val stated = charges.flatMap { it.stated }.map { term -> term?.takeIf { !it.isBefore(startsOn) } }
                    DebtTerm(startsOn, stated.filterNotNull().maxOrNull(), charges.isEmpty() || charges.any { !it.any } || null in stated)
                }
            }
        }
    }
}

/** Rule: PM-DEBT-002 — the payment term in force on a date, from dated configuration (Rule: PM-SYS-002). */
internal fun paymentTermOn(date: LocalDate): Long = numberOn("PAYMENT_TERM_DAYS", date.toString()).toLong()

/**
 * Rule: PM-DEBT-002, PM-SYS-004, PM-SYS-005 — the day a debt falls due under the law's term: the term in force on the
 * day it begins, counted in calendar days from that day through the one deadline utility, so a due day on a weekend or a
 * statutory holiday moves to the next working day. None where the term has not begun.
 */
internal fun dueOn(start: LocalDate?, termOn: (LocalDate) -> Long): LocalDate? =
    start?.let { LocalDate.parse(statutoryDeadline(it.toString(), termOn(it).toInt(), it.toString())) }

/**
 * Rule: PM-DEBT-001, PM-DEBT-002, PM-SYS-005 — the day a debt falls due and what set it: the term its decision states,
 * through the one deadline utility (no days added), so a stated day on a weekend or a statutory holiday moves to the next
 * working day as the law's term does; where any of its charges stands on no stated term, the law's term from the day it
 * begins as well, and the later of the two (the strictest reading: no charge falls due before its own term). The law's
 * term is not read where every charge's decision states one. None where the term has not begun.
 */
internal fun dueOf(term: DebtTerm?, termOn: (LocalDate) -> Long): Due? {
    if (term == null) return null
    val stated = term.statedOn?.let { Due(LocalDate.parse(statutoryDeadline(it.toString(), 0, it.toString())), DueBy.STATED_TERM) }
    val byLaw = if (term.unstated || stated == null) Due(dueOn(term.startsOn, termOn)!!, DueBy.PAYMENT_TERM_DAYS) else null
    return listOfNotNull(stated, byLaw).maxBy { it.on }
}
