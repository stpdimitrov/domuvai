package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import org.springframework.data.annotation.Id
import org.springframework.data.annotation.ReadOnlyProperty
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/** One income or expense account of a month: what was credited to the income, or debited to the expense. EUR minor units, never negative for an ordinary month. */
data class ReportLine(val account: String, val amountMinor: Long)

/** A money account of the entrance — a bank account (`BANK:*`) or the cash box (`CASH`) — at the month's start and end. */
data class MoneyHeld(val account: String, val openingMinor: Long, val closingMinor: Long)

/** A month's income and expense figures (Rule: PM-REG-009): the lines by account, their totals, and the money held. */
data class MonthlyFigures(
    val month: String,
    val income: List<ReportLine>,
    val expense: List<ReportLine>,
    val incomeMinor: Long,
    val expenseMinor: Long,
    val held: List<MoneyHeld>,
)

/**
 * Rule: PM-REG-009, PM-REG-010 — a month's figures from the entrance's journal: [upToEnd] is every posting dated up to
 * the month's last day. The income and expense lines are the month's own; the money held opens with what was posted
 * before the month and closes with what was posted by its end. Pure. A posting not in EUR stops it (PM-FEE-016).
 */
// Rule: PM-REG-009, PM-REG-010, PM-FEE-016
fun monthlyFigures(month: YearMonth, upToEnd: List<PostingRow>): MonthlyFigures {
    check(upToEnd.all { it.currency == "EUR" }) { "a posting not in EUR is not summed with EUR (PM-FEE-016)" }
    val first = month.atDay(1)
    val within = upToEnd.filter { !it.valueDate.isBefore(first) && !it.valueDate.isAfter(month.atEndOfMonth()) }
    fun lines(prefix: String, sign: Long) = within.filter { it.account.startsWith(prefix) }.groupBy { it.account }
        .map { (account, ps) -> ReportLine(account, sign * ps.sumOf { it.amountMinor }) }.sortedBy { it.account }
    val income = lines("INCOME:", -1)                                                    // an income is a credit: below zero
    val expense = lines("EXPENSE:", 1)
    val held = upToEnd.filter { it.account == "CASH" || it.account.startsWith("BANK:") }.groupBy { it.account }
        .map { (account, ps) ->
            MoneyHeld(account, ps.filter { it.valueDate.isBefore(first) }.sumOf { it.amountMinor }, ps.filter { !it.valueDate.isAfter(month.atEndOfMonth()) }.sumOf { it.amountMinor })
        }.sortedBy { it.account }
    return MonthlyFigures(month.toString(), income, expense, income.sumOf { it.amountMinor }, expense.sumOf { it.amountMinor }, held)
}

/** Mapped unqualified; the search_path resolves it to `money.monthly_report`. Never altered. */
@Table("monthly_report")
data class MonthlyReportRow(
    @Id val id: UUID,
    val entranceId: UUID,
    val month: String,
    val report: JsonbValue,
    val basis: JsonbValue,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val issuedOn: LocalDate,
    val issuedBy: UUID?,
    @ReadOnlyProperty val issuedAt: Instant? = null,
)

interface MonthlyReportRepository : ListCrudRepository<MonthlyReportRow, UUID> {
    fun findByEntranceIdAndMonth(entranceId: UUID, month: String): MonthlyReportRow?
    fun findByEntranceId(entranceId: UUID): List<MonthlyReportRow>
}

/** The act of posting a report at a visible, publicly accessible place (Rule: PM-REG-009). Never altered. */
@Table("monthly_report_posting")
data class MonthlyReportPostingRow(
    @Id val id: UUID,
    val reportId: UUID,
    val entranceId: UUID,
    val postedOn: LocalDate,
    val place: String,
    val postedBy: UUID?,
)

interface MonthlyReportPostingRepository : ListCrudRepository<MonthlyReportPostingRow, UUID> {
    fun findByReportId(reportId: UUID): MonthlyReportPostingRow?
    fun findByEntranceId(entranceId: UUID): List<MonthlyReportPostingRow>
}

data class PostReport(val postedOn: String, val place: String)

data class ReportPostingView(val postedOn: String, val place: String, val postedBy: UUID?)

/** A report as issued: its frozen figures, the hash that stamps them, its posting if recorded, and whether the journal still sums to it. */
data class MonthlyReportView(
    val id: UUID, val entranceId: UUID, val figures: MonthlyFigures, val issuedOn: String, val issuedBy: UUID?,
    val basisHash: String, val lawVersion: String, val engineVersion: String, val posting: ReportPostingView?, val matchesLedger: Boolean,
)

/** One month of the income and expenses book (Rule: PM-REG-010): the journal's figures, beside the month's report where one is issued. */
data class BookMonth(val figures: MonthlyFigures, val reportId: UUID?, val basisHash: String?, val posted: Boolean, val matchesReport: Boolean?)

class ReportConflict(message: String) : RuntimeException(message)

/** Published to other modules (Rule: PM-REG-009): the months whose report an entrance has posted — what a missing-month check reads. */
interface MonthlyReports {
    fun postedMonths(entranceId: UUID): Set<YearMonth>
}

@Service
class MonthlyReportService(
    private val reports: MonthlyReportRepository,
    private val postings: MonthlyReportPostingRepository,
    private val journal: PostingRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val json: ObjectMapper,
    private val clock: Clock,
) : MonthlyReports {

    /** Rule: PM-REG-009 — generates and archives an ended month's report, frozen with its basis, hash and versions; one per month. */
    // Rule: PM-REG-009
    @Transactional
    fun issue(entranceId: UUID, month: YearMonth, issuedBy: UUID?): MonthlyReportView {
        val today = today()
        require(month.isBefore(YearMonth.from(today))) { "the report of $month is generated once the month has ended, not on $today (PM-REG-009)" }
        if (reports.findByEntranceIdAndMonth(entranceId, month.toString()) != null) throw ReportConflict("this entrance's report for $month is already issued")
        val figures = figuresOf(entranceId, month)
        val basis = BasisJson.canonical(sortedMapOf("rule" to "PM-REG-009", "entranceId" to entranceId.toString(), "month" to month.toString(), "figures" to figures))
        val row = MonthlyReportRow(
            UUID.randomUUID(), entranceId, month.toString(), JsonbValue(json.writeValueAsString(figures)), JsonbValue(basis),
            BasisJson.hash(basis), CATALOGUE_VERSION, ENGINE_VERSION, today, issuedBy,
        )
        aggregates.insert(row)
        return view(row, figures, null, true)
    }

    /** Rule: PM-REG-009 — records that the issued report was posted: on a day from its issue to today, at a named place; once. */
    // Rule: PM-REG-009
    @Transactional
    fun post(entranceId: UUID, month: YearMonth, request: PostReport, postedBy: UUID?): MonthlyReportView {
        val row = reportOf(entranceId, month)
        val on = LocalDate.parse(request.postedOn)
        require(request.place.isNotBlank()) { "the place the report was posted at is required (PM-REG-009)" }
        require(!on.isBefore(row.issuedOn) && !on.isAfter(today())) { "a report issued on ${row.issuedOn} is posted from that day to today, not on $on" }
        if (postings.findByReportId(row.id) != null) throw ReportConflict("this entrance's report for $month is already posted")
        val posting = MonthlyReportPostingRow(UUID.randomUUID(), row.id, entranceId, on, request.place.trim(), postedBy)
        aggregates.insert(posting)
        return read(entranceId, month)
    }

    /** Rule: PM-REG-009 — a report as archived, and whether the month's postings still sum to it. */
    // Rule: PM-REG-009
    @Transactional(readOnly = true)
    fun read(entranceId: UUID, month: YearMonth): MonthlyReportView {
        val row = reportOf(entranceId, month)
        val frozen: MonthlyFigures = json.readValue(row.report.json)
        return view(row, frozen, postings.findByReportId(row.id), frozen == figuresOf(entranceId, month))
    }

    /** Rule: PM-REG-010 — the income and expenses book from one month to another, kept with the reports: each month as the journal holds it. */
    // Rule: PM-REG-010
    @Transactional(readOnly = true)
    fun book(entranceId: UUID, from: YearMonth, to: YearMonth): List<BookMonth> {
        require(!from.isAfter(to)) { "the book runs from $from to a month not before it, not $to" }
        require(!to.isAfter(YearMonth.from(today()))) { "the book is kept up to this month, not $to" }
        val upToEnd = journal.findByEntranceIdAndValueDateLessThanEqual(entranceId, to.atEndOfMonth())
        val issued = reports.findByEntranceId(entranceId).associateBy { it.month }
        val posted = postings.findByEntranceId(entranceId).map { it.reportId }.toSet()
        return generateSequence(from) { it.plusMonths(1) }.takeWhile { !it.isAfter(to) }.map { month ->
            val figures = monthlyFigures(month, upToEnd.filter { !it.valueDate.isAfter(month.atEndOfMonth()) })
            val report = issued[month.toString()]
            BookMonth(figures, report?.id, report?.basisHash, report?.id in posted, report?.let { json.readValue<MonthlyFigures>(it.report.json) == figures })
        }.toList()
    }

    // Rule: PM-REG-009
    @Transactional(readOnly = true)
    override fun postedMonths(entranceId: UUID): Set<YearMonth> {
        val posted = postings.findByEntranceId(entranceId).map { it.reportId }.toSet()
        return reports.findByEntranceId(entranceId).filter { it.id in posted }.map { YearMonth.parse(it.month) }.toSet()
    }

    private fun today() = LocalDate.parse(toSofiaDate(clock.instant()))                   // Rule: PM-SYS-004

    private fun reportOf(entranceId: UUID, month: YearMonth) = reports.findByEntranceIdAndMonth(entranceId, month.toString())
        ?: throw NoSuchElementException("this entrance's report for $month is not issued")

    private fun figuresOf(entranceId: UUID, month: YearMonth) =
        monthlyFigures(month, journal.findByEntranceIdAndValueDateLessThanEqual(entranceId, month.atEndOfMonth()))

    private fun view(row: MonthlyReportRow, figures: MonthlyFigures, posting: MonthlyReportPostingRow?, matches: Boolean) = MonthlyReportView(
        row.id, row.entranceId, figures, row.issuedOn.toString(), row.issuedBy, row.basisHash, row.lawVersion, row.engineVersion,
        posting?.let { ReportPostingView(it.postedOn.toString(), it.place, it.postedBy) }, matches,
    )
}
