package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import org.springframework.data.annotation.Id
import org.springframework.data.annotation.ReadOnlyProperty
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.kernel.ReportCorrection
import zues.kernel.ReportSnapshot
import zues.kernel.eur
import zues.kernel.toSofiaDate
import zues.kernel.verifyReexport
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID
import zues.kernel.ReportLine as SnapshotLine

/**
 * Rule: PM-SYS-012 — a month's figures as the kernel's snapshot lines: each income and expense line by account, and each
 * money account's opening and closing. The totals are their sums, so the lines are the figures. Pure.
 */
// Rule: PM-SYS-012
fun snapshotLines(f: MonthlyFigures): List<SnapshotLine> =
    (f.income + f.expense).map { SnapshotLine(it.account, eur(it.amountMinor)) } +
        f.held.flatMap { listOf(SnapshotLine("${it.account}/opening", eur(it.openingMinor)), SnapshotLine("${it.account}/closing", eur(it.closingMinor))) }

/** A posting recorded after a snapshot was taken: its journal, account and value date — what a correction cites. */
data class LatePosting(val journalId: UUID, val account: String, val valueDate: LocalDate)

/**
 * Rule: PM-SYS-012 — the report lines of [month] a [late] posting moves: an income or expense dated in the month, a
 * money account's closing when dated by the month's end, and its opening when dated before the month. Pure.
 */
// Rule: PM-SYS-012
fun linesMoved(month: YearMonth, late: LatePosting): Set<String> {
    val inMonth = !late.valueDate.isBefore(month.atDay(1)) && !late.valueDate.isAfter(month.atEndOfMonth())
    return when {
        late.account.startsWith("INCOME:") || late.account.startsWith("EXPENSE:") -> if (inMonth) setOf(late.account) else emptySet()
        late.account == "CASH" || late.account.startsWith("BANK:") -> when {
            late.valueDate.isAfter(month.atEndOfMonth()) -> emptySet()
            late.valueDate.isBefore(month.atDay(1)) -> setOf("${late.account}/opening", "${late.account}/closing")
            else -> setOf("${late.account}/closing")
        }
        else -> emptySet()
    }
}

/**
 * Rule: PM-SYS-012 — accepts [now] as the successor of [prior] (taken at [priorAt]) only when its figures differ and every
 * line that differs is moved by a journal posted since [priorAt]; returns those journals, oldest posting's first. Pure.
 */
// Rule: PM-SYS-012
fun correctionCites(month: YearMonth, prior: MonthlyFigures, priorAt: Instant, now: MonthlyFigures, late: List<LatePosting>, reason: String, by: String, at: Instant): List<UUID> {
    val before = ReportSnapshot.of(month.toString(), snapshotLines(prior), priorAt)
    val after = ReportSnapshot.of(month.toString(), snapshotLines(now), at)
    if (before.hash == after.hash) throw ReportConflict("the figures of $month are as last exported: there is nothing to correct (PM-SYS-012)")
    val moved = late.filter { linesMoved(month, it).isNotEmpty() }
    // the correction documents itself: the issuer's reason, recorded now, naming every line its journals moved
    val documented = moved.flatMapTo(mutableSetOf()) { linesMoved(month, it) }.takeIf { it.isNotEmpty() }
        ?.let { listOf(ReportCorrection(month.toString(), it, reason, by, at)) }.orEmpty()
    verifyReexport(before, after, documented)
    return moved.map { it.journalId }.distinct()
}

/** Mapped unqualified; the search_path resolves it to `money.monthly_report_correction`. Never altered. */
@Table("monthly_report_correction")
data class MonthlyReportCorrectionRow(
    @Id val id: UUID,
    val entranceId: UUID,
    val reportId: UUID,
    val seq: Int,
    val supersedesId: UUID,
    val month: String,
    val report: JsonbValue,
    val figuresHash: String,
    val reason: String,
    val citedJournals: JsonbValue,
    val basis: JsonbValue,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val issuedOn: LocalDate,
    val issuedBy: UUID?,
    @ReadOnlyProperty val issuedAt: Instant? = null,
)

interface MonthlyReportCorrectionRepository : ListCrudRepository<MonthlyReportCorrectionRow, UUID> {
    fun findByReportIdOrderBySeq(reportId: UUID): List<MonthlyReportCorrectionRow>
}

data class CorrectReport(val reason: String)

/**
 * One snapshot of a month's report (Rule: PM-SYS-012): the original issue (`sequence` 0) or a correction of the one it
 * `supersedes`, with its frozen figures, their hash, and — a correction — why and the journals that intervened.
 */
data class ReportSnapshotView(
    val snapshotId: UUID, val month: String, val sequence: Int, val supersedes: UUID?, val figures: MonthlyFigures, val figuresHash: String,
    val basisHash: String, val lawVersion: String, val engineVersion: String, val issuedOn: String, val issuedBy: UUID?,
    val reason: String?, val citedJournals: List<UUID>,
)

@Service
class MonthlyReportCorrections(
    private val reports: MonthlyReportRepository,
    private val corrections: MonthlyReportCorrectionRepository,
    private val journal: PostingRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val jdbc: JdbcTemplate,
    private val json: ObjectMapper,
    private val clock: Clock,
) {

    /** Rule: PM-SYS-012 — every snapshot of a month's report, the original first; none ever overwritten. */
    // Rule: PM-SYS-012
    @Transactional(readOnly = true)
    fun chain(entranceId: UUID, month: YearMonth): List<ReportSnapshotView> {
        val original = reportOf(entranceId, month)
        val figures: MonthlyFigures = json.readValue(original.report.json)
        val first = ReportSnapshotView(
            original.id, original.month, 0, null, figures, ReportSnapshot.of(original.month, snapshotLines(figures), Instant.EPOCH).hash,
            original.basisHash, original.lawVersion, original.engineVersion, original.issuedOn.toString(), original.issuedBy, null, emptyList(),
        )
        return listOf(first) + corrections.findByReportIdOrderBySeq(original.id).map {
            ReportSnapshotView(
                it.id, it.month, it.seq, it.supersedesId, json.readValue(it.report.json), it.figuresHash, it.basisHash, it.lawVersion,
                it.engineVersion, it.issuedOn.toString(), it.issuedBy, it.reason, json.readValue(it.citedJournals.json),
            )
        }
    }

    /** Rule: PM-SYS-012 — the month re-exported: the snapshot in force, as stored, whatever the journal holds since. */
    // Rule: PM-SYS-012
    @Transactional(readOnly = true)
    fun export(entranceId: UUID, month: YearMonth): ReportSnapshotView = chain(entranceId, month).last()

    /**
     * Rule: PM-SYS-012 — a documented correction: the month's figures as the journal holds them now, stored as a new
     * snapshot that cites the one it supersedes, the reason, and the journals posted since that moved them. Refused
     * when nothing changed, or when a line changed that no journal posted since explains.
     */
    // Rule: PM-SYS-012
    @Transactional
    fun correct(entranceId: UUID, month: YearMonth, request: CorrectReport, issuedBy: UUID?): ReportSnapshotView {
        require(request.reason.isNotBlank()) { "a correction of a report states its reason (PM-SYS-012)" }
        val original = reportOf(entranceId, month)
        jdbc.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?, 0))", Int::class.java, original.id.toString())
        val prior = corrections.findByReportIdOrderBySeq(original.id).lastOrNull()
        val priorFigures: MonthlyFigures = json.readValue((prior?.report ?: original.report).json)
        val priorAt = checkNotNull(prior?.issuedAt ?: original.issuedAt) { "a stored snapshot carries the time it was taken" }
        val now = monthlyFigures(month, journal.findByEntranceIdAndValueDateLessThanEqual(entranceId, month.atEndOfMonth()))
        val late = jdbc.query(
            "SELECT journal_id, account, value_date FROM money.posting WHERE entrance_id = ? AND value_date <= ? AND posted_at > ? ORDER BY posted_at, journal_id",
            { rs, _ -> LatePosting(rs.getObject(1, UUID::class.java), rs.getString(2), rs.getObject(3, LocalDate::class.java)) },
            entranceId, month.atEndOfMonth(), java.sql.Timestamp.from(priorAt),
        )
        val at = clock.instant()
        val cites = correctionCites(month, priorFigures, priorAt, now, late, request.reason, issuedBy?.toString() ?: "system", at)
        val supersedes = prior?.id ?: original.id
        val basis = BasisJson.canonical(
            sortedMapOf(
                "rule" to "PM-SYS-012", "entranceId" to entranceId.toString(), "month" to month.toString(), "supersedes" to supersedes.toString(),
                "citedJournals" to cites.map { it.toString() }, "reason" to request.reason.trim(), "figures" to now,
            ),
        )
        val row = MonthlyReportCorrectionRow(
            UUID.randomUUID(), entranceId, original.id, (prior?.seq ?: 0) + 1, supersedes, month.toString(), JsonbValue(json.writeValueAsString(now)),
            ReportSnapshot.of(month.toString(), snapshotLines(now), at).hash, request.reason.trim(), JsonbValue(json.writeValueAsString(cites)), JsonbValue(basis), BasisJson.hash(basis),
            CATALOGUE_VERSION, ENGINE_VERSION, LocalDate.parse(toSofiaDate(at)), issuedBy,                 // Rule: PM-SYS-004
        )
        aggregates.insert(row)
        return chain(entranceId, month).last()
    }

    private fun reportOf(entranceId: UUID, month: YearMonth) = reports.findByEntranceIdAndMonth(entranceId, month.toString())
        ?: throw NoSuchElementException("this entrance's report for $month is not issued")
}
