package zues.app.money

import org.springframework.stereotype.Component
import zues.app.assembly.GaDecisions
import zues.law.numberOn
import zues.law.statutoryDeadline
import java.time.LocalDate
import java.util.UUID

/**
 * Rule: PM-DEBT-002 — the day each of a unit's debts begins its payment term, by the debt's date: the later of that date
 * and the announcement of every decision its charge run cites, so a charge never falls due before its owners could know
 * of the decision that set it. None where a cited decision has no recorded announcement — it has not fallen due, and
 * bears no interest (the strictest reading: чл. 38 ал. 1 counts from the announcement, and none is known). A debt whose
 * run cites no decision (lines stored before one was kept) begins on its own date: the only date the ledger holds.
 */
interface TermStarts {
    /** Each unit's debts, by date, and the day each one's term begins — the receivables of many units in one read. */
    fun byUnit(receivables: List<PostingRow>): Map<UUID?, Map<LocalDate, LocalDate?>>

    /** The term starts of one unit's receivables. */
    fun of(receivables: List<PostingRow>): Map<LocalDate, LocalDate?> = byUnit(receivables).values.firstOrNull().orEmpty()

    /** Each debt begins on its own date — the stand-in where no decision is read (a test, or a service built bare). */
    object OwnDate : TermStarts {
        override fun byUnit(receivables: List<PostingRow>) =
            receivables.groupBy { it.unitId }.mapValues { (_, rows) -> rows.map(Ledger::debtDate).associateWith { it } }
    }
}

/**
 * Rule: PM-DEBT-002 — [TermStarts] from the ledger and the assembly's published port (ADR-003): a charge's journal is its
 * run (one journal per run), the run's lines cite their decisions (PM-FEE-012), and [GaDecisions.announcement] answers
 * the recorded act of posting each one's protocol (PM-GA-020). Never assembly's tables. Each run and each decision is
 * looked up once per read.
 */
@Component
class AnnouncedTermStarts(private val lines: ChargeLineRepository, private val decisions: GaDecisions) : TermStarts {
    /** A run's cited decisions: whether it cites any, and the latest of their announcements — none while any is unannounced. */
    private data class Cited(val any: Boolean, val announcedOn: LocalDate?)

    override fun byUnit(receivables: List<PostingRow>): Map<UUID?, Map<LocalDate, LocalDate?>> {
        val announced = HashMap<Pair<UUID, String>, LocalDate?>()
        val runs = HashMap<UUID, Cited>()
        fun cited(charge: PostingRow) = runs.getOrPut(charge.journalId) {
            val ids = lines.decisionsOf(charge.journalId)
            val days = ids.map { announced.getOrPut(charge.entranceId to it) { decisions.announcement(charge.entranceId, it)?.posting?.postedOn } }
            Cited(ids.isNotEmpty(), if (null in days) null else days.filterNotNull().maxOrNull())
        }
        return receivables.groupBy { it.unitId }.mapValues { (_, unit) ->
            unit.groupBy(Ledger::debtDate).mapValues { (debtDate, rows) ->
                val charges = rows.filter { it.amountMinor > 0 && it.settlesValueDate == null }.map(::cited)
                if (charges.any { it.any && it.announcedOn == null }) null
                else (charges.mapNotNull { it.announcedOn } + debtDate).max()
            }
        }
    }
}

/** Rule: PM-DEBT-002 — the payment term in force on a date, from dated configuration (Rule: PM-SYS-002). */
internal fun paymentTermOn(date: LocalDate): Long = numberOn("PAYMENT_TERM_DAYS", date.toString()).toLong()

/**
 * Rule: PM-DEBT-002, PM-SYS-004, PM-SYS-005 — the day a debt falls due: the term in force on the day it begins, counted
 * in calendar days from that day through the one deadline utility, so a due day on a weekend or a statutory holiday
 * moves to the next working day. None where the term has not begun.
 */
internal fun dueOn(start: LocalDate?, termOn: (LocalDate) -> Long): LocalDate? =
    start?.let { LocalDate.parse(statutoryDeadline(it.toString(), termOn(it).toInt(), it.toString())) }
