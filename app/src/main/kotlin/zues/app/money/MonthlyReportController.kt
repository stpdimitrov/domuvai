package zues.app.money

import org.springframework.dao.DuplicateKeyException
import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.WhoAsks
import zues.kernel.ReportNotReproduced
import java.time.DateTimeException
import java.time.YearMonth
import java.util.UUID

/**
 * Rule: PM-REG-009, PM-REG-010 — the monthly income and expense reports and the book they are kept with: issued and
 * posted by who keeps the accounts (PM-SEC-001), read as the fund and the annual accounts are — reports of the
 * condominium with no person's debts in them (PM-SEC-002).
 */
@RestController
@RequestMapping("/api/money/entrances/{entranceId}")
class MonthlyReportController(
    private val reports: MonthlyReportService,
    private val snapshots: MonthlyReportCorrections,
    private val access: MoneyAccess,
    private val who: WhoAsks,
) {

    // Rule: PM-REG-009
    @PostMapping("/monthly-reports/{month}")
    @ResponseStatus(HttpStatus.CREATED)
    fun issue(@PathVariable entranceId: UUID, @PathVariable month: String, signedIn: JwtAuthenticationToken?): MonthlyReportView {
        val keeper = access.keeper(entranceId, who.of(signedIn))                           // Rule: PM-SEC-001
        return reports.issue(entranceId, YearMonth.parse(month), keeper)
    }

    // Rule: PM-REG-009
    @PostMapping("/monthly-reports/{month}/posting")
    @ResponseStatus(HttpStatus.CREATED)
    fun post(@PathVariable entranceId: UUID, @PathVariable month: String, @RequestBody request: PostReport, signedIn: JwtAuthenticationToken?): MonthlyReportView {
        val keeper = access.keeper(entranceId, who.of(signedIn))                           // Rule: PM-SEC-001
        return reports.post(entranceId, YearMonth.parse(month), request, keeper)
    }

    // Rule: PM-REG-009
    @GetMapping("/monthly-reports/{month}")
    fun read(@PathVariable entranceId: UUID, @PathVariable month: String, signedIn: JwtAuthenticationToken?): MonthlyReportView {
        access.fund(entranceId, who.of(signedIn))                                         // Rule: PM-SEC-002
        return reports.read(entranceId, YearMonth.parse(month))
    }

    // Rule: PM-SYS-012
    @PostMapping("/monthly-reports/{month}/corrections")
    @ResponseStatus(HttpStatus.CREATED)
    fun correct(@PathVariable entranceId: UUID, @PathVariable month: String, @RequestBody request: CorrectReport, signedIn: JwtAuthenticationToken?): ReportSnapshotView {
        val keeper = access.keeper(entranceId, who.of(signedIn))                           // Rule: PM-SEC-001
        return snapshots.correct(entranceId, YearMonth.parse(month), request, keeper)
    }

    // Rule: PM-SYS-012
    @GetMapping("/monthly-reports/{month}/export")
    fun export(@PathVariable entranceId: UUID, @PathVariable month: String, signedIn: JwtAuthenticationToken?): ReportSnapshotView {
        access.fund(entranceId, who.of(signedIn))                                         // Rule: PM-SEC-002
        return snapshots.export(entranceId, YearMonth.parse(month))
    }

    // Rule: PM-SYS-012
    @GetMapping("/monthly-reports/{month}/snapshots")
    fun snapshots(@PathVariable entranceId: UUID, @PathVariable month: String, signedIn: JwtAuthenticationToken?): List<ReportSnapshotView> {
        access.fund(entranceId, who.of(signedIn))                                         // Rule: PM-SEC-002
        return snapshots.chain(entranceId, YearMonth.parse(month))
    }

    // Rule: PM-REG-010
    @GetMapping("/income-expense-book")
    fun book(@PathVariable entranceId: UUID, @RequestParam from: String, @RequestParam to: String, signedIn: JwtAuthenticationToken?): List<BookMonth> {
        access.fund(entranceId, who.of(signedIn))                                         // Rule: PM-SEC-002
        return reports.book(entranceId, YearMonth.parse(from), YearMonth.parse(to))
    }

    /** A month not yyyy-mm, not ended, a posting day out of range or no place named → 400. */
    @ExceptionHandler(IllegalArgumentException::class, DateTimeException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: RuntimeException): Map<String, String> = mapOf("error" to (e.message ?: "invalid request"))

    /** No report issued for that month → 404. */
    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not issued"))

    /**
     * The month already issued or already posted, nothing to correct, a changed line no journal since explains
     * (PM-SYS-012), or the table's unique key on a raced one → 409.
     */
    @ExceptionHandler(ReportConflict::class, ReportNotReproduced::class, DuplicateKeyException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: RuntimeException): Map<String, String> =
        mapOf("error" to ((e as? ReportConflict ?: e as? ReportNotReproduced)?.message ?: "this entrance's report for that month is already issued or posted"))
}
