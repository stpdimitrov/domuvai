package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import org.springframework.dao.DuplicateKeyException
import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.assembly.GaDecisions
import zues.app.identity_org.WhoAsks
import zues.law.CATALOGUE_VERSION
import zues.law.CostStream
import zues.law.ENGINE_VERSION
import java.time.LocalDate
import java.util.UUID

/** One charge kind's line of an annual budget: what the assembly expects it to bring in and to spend, EUR minor units. */
data class BudgetLine(val kind: String, val incomeMinor: Long, val expenseMinor: Long)   // kind: MANAGEMENT | MAINTENANCE | REPAIR_FUND

data class RecordBudget(val decisionId: String, val year: Int, val lines: List<BudgetLine>)

data class BudgetView(val id: UUID, val decisionId: String, val year: Int, val lines: List<BudgetLine>)

/**
 * One charge kind, budgeted against what the ledger holds for the year. A variance is actual less budget.
 * `expensesRecorded` is false where nothing in money posts that kind's expenses yet — management and maintenance
 * today — so its actual expense is not what was spent, only what was posted: none. It turns true when a slice posts them.
 */
data class BudgetVsActualLine(
    val kind: String,
    val budgetIncomeMinor: Long,
    val actualIncomeMinor: Long,
    val incomeVarianceMinor: Long,
    val budgetExpenseMinor: Long,
    val actualExpenseMinor: Long,
    val expenseVarianceMinor: Long,
    val expensesRecorded: Boolean,
)

data class BudgetVsActual(val entranceId: UUID, val year: Int, val budgetId: UUID, val decisionId: String, val lines: List<BudgetVsActualLine>)

/** Mapped unqualified; the search_path resolves `budget` to `money.budget`. Never altered. */
@Table("budget")
data class BudgetRow(
    @Id val id: UUID,
    val entranceId: UUID,
    val decisionId: String,
    val year: Int,
    val lines: JsonbValue,
    val basis: JsonbValue,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
)

interface BudgetRepository : ListCrudRepository<BudgetRow, UUID> {
    fun findByEntranceIdAndYear(entranceId: UUID, year: Int): BudgetRow?
}

class BudgetConflict(message: String) : RuntimeException(message)

/**
 * Rule: PM-FEE-013 — each budgeted line beside the year's actuals from the entrance's own [postings]: income is what
 * was credited to the kind's income account (what its charge runs raised), expense what was debited to its expense
 * account. Pure. Every writer posts EUR (PM-FEE-016); a posting in anything else stops the read rather than add it.
 */
// Rule: PM-FEE-013, PM-FEE-016
fun budgetVsActual(lines: List<BudgetLine>, postings: List<PostingRow>): List<BudgetVsActualLine> {
    check(postings.all { it.currency == "EUR" }) { "a posting not in EUR is not summed with EUR (PM-FEE-016)" }
    val held = postings.groupBy { it.account }.mapValues { (_, ps) -> ps.sumOf { it.amountMinor } }
    return lines.map {
        val income = -(held[Ledger.incomeAccount(it.kind)] ?: 0)                            // an income is a credit: below zero
        val expense = held[Ledger.expenseAccount(it.kind)] ?: 0
        BudgetVsActualLine(
            it.kind, it.incomeMinor, income, income - it.incomeMinor, it.expenseMinor, expense, expense - it.expenseMinor,
            it.kind in Ledger.EXPENSES_POSTED,
        )
    }
}

@Service
class Budgets(
    private val budgets: BudgetRepository,
    private val postings: PostingRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val decisions: GaDecisions,
    private val json: ObjectMapper,
) {
    /** Rule: PM-FEE-013 — the year's budget, one line per charge kind, under a passed GA decision of the entrance. */
    // Rule: PM-FEE-013
    @Transactional
    fun record(entranceId: UUID, request: RecordBudget): BudgetView {
        require(request.year in 1..9999) { "a budget's year is a calendar year, not ${request.year}" }
        val kinds = CostStream.entries.map { it.name }
        require(request.lines.map { it.kind }.sorted() == kinds.sorted()) {
            "a budget has one line for each charge kind, ${kinds.joinToString(", ")}: not ${request.lines.map { it.kind }}"
        }
        require(request.lines.all { it.incomeMinor >= 0 && it.expenseMinor >= 0 }) { "a budgeted income or expense is not negative" }
        require(decisions.passed(entranceId, request.decisionId)) {
            "no passed GA decision of this entrance is ${request.decisionId}: no budget is recorded without one (PM-FEE-013)"
        }
        if (budgets.findByEntranceIdAndYear(entranceId, request.year) != null) {
            throw BudgetConflict("this entrance already has a budget for ${request.year}")
        }
        val lines = request.lines.sortedBy { kinds.indexOf(it.kind) }
        val basis = BasisJson.canonical(
            sortedMapOf("entranceId" to entranceId.toString(), "decisionId" to request.decisionId, "year" to request.year, "lines" to lines),
        )
        val row = BudgetRow(
            UUID.randomUUID(), entranceId, request.decisionId, request.year, JsonbValue(json.writeValueAsString(lines)),
            JsonbValue(basis), BasisJson.hash(basis), CATALOGUE_VERSION, ENGINE_VERSION,
        )
        aggregates.insert(row)
        return BudgetView(row.id, row.decisionId, row.year, lines)
    }

    /** Rule: PM-FEE-013 — the year's budget as the assembly adopted it, its decision and lines; none where the entrance has none (PM-MNT-015 reads it). */
    // Rule: PM-FEE-013
    @Transactional(readOnly = true)
    fun adopted(entranceId: UUID, year: Int): BudgetView? =
        budgets.findByEntranceIdAndYear(entranceId, year)?.let { BudgetView(it.id, it.decisionId, it.year, json.readValue(it.lines.json)) }

    /** Rule: PM-FEE-013 — the year's budget against the entrance's postings dated in that year. */
    // Rule: PM-FEE-013
    @Transactional(readOnly = true)
    fun vsActual(entranceId: UUID, year: Int): BudgetVsActual {
        require(year in 1..9999) { "a budget's year is a calendar year, not $year" }
        val budget = budgets.findByEntranceIdAndYear(entranceId, year)
            ?: throw NoSuchElementException("this entrance has no budget for $year")
        val held = postings.findByEntranceIdAndValueDateBetween(entranceId, LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31))
        return BudgetVsActual(entranceId, year, budget.id, budget.decisionId, budgetVsActual(json.readValue(budget.lines.json), held))
    }
}

/**
 * Rule: PM-FEE-013 — an entrance's annual budget: recorded by who keeps its accounts (PM-SEC-001), and read against
 * the actuals as the fund and the operating account are — a report of the condominium with no person's debts in it.
 */
@RestController
@RequestMapping("/api/money/entrances/{entranceId}/budgets")
class BudgetController(private val budgets: Budgets, private val access: MoneyAccess, private val who: WhoAsks) {

    // Rule: PM-FEE-013
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun record(@PathVariable entranceId: UUID, @RequestBody request: RecordBudget, signedIn: JwtAuthenticationToken?): BudgetView {
        access.keep(entranceId, who.of(signedIn))                                         // Rule: PM-SEC-001
        return budgets.record(entranceId, request)
    }

    // Rule: PM-FEE-013
    @GetMapping("/{year}/vs-actual")
    fun vsActual(@PathVariable entranceId: UUID, @PathVariable year: Int, signedIn: JwtAuthenticationToken?): BudgetVsActual {
        access.fund(entranceId, who.of(signedIn))                                         // Rule: PM-SEC-002
        return budgets.vsActual(entranceId, year)
    }

    /** No passed decision of the entrance, a year that is not one, or lines that are not one per charge kind → 400. */
    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid budget"))

    /** No budget adopted for that year → 404. */
    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "no budget"))

    /** A budget already adopted for that year, or the table's unique key on a raced one → 409. */
    @ExceptionHandler(BudgetConflict::class, DuplicateKeyException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: RuntimeException): Map<String, String> =
        mapOf("error" to ((e as? BudgetConflict)?.message ?: "this entrance already has a budget for that year"))
}
