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
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.CostStream
import zues.law.ENGINE_VERSION
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/**
 * One charge kind of a year's accounts: what the entrance's postings dated in that year hold — the income credited to
 * the kind, the expense debited to it — and, where a budget for the year is recorded, what it budgeted. EUR minor units.
 * `expensesRecorded` is false where money posts none of the kind's expenses yet, as in the budget read.
 */
data class AccountsLine(
    val kind: String,
    val incomeMinor: Long,
    val expenseMinor: Long,
    val expensesRecorded: Boolean,
    val budgetIncomeMinor: Long?,
    val budgetExpenseMinor: Long?,
)

data class ApproveAccounts(val decisionId: String, val year: Int)

/** An approval: the figures as the assembly approved them, and whether the ledger still holds them (`matchesLedger`). */
data class AnnualAccountsView(
    val id: UUID,
    val entranceId: UUID,
    val year: Int,
    val decisionId: String,
    val budgetId: UUID?,
    val lines: List<AccountsLine>,
    val basisHash: String,
    val matchesLedger: Boolean,
)

/** Mapped unqualified; the search_path resolves `annual_accounts` to `money.annual_accounts`. Never altered. */
@Table("annual_accounts")
data class AnnualAccountsRow(
    @Id val id: UUID,
    val entranceId: UUID,
    val decisionId: String,
    val year: Int,
    val budgetId: UUID?,
    val lines: JsonbValue,
    val basis: JsonbValue,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
)

interface AnnualAccountsRepository : ListCrudRepository<AnnualAccountsRow, UUID> {
    fun findByEntranceIdAndYear(entranceId: UUID, year: Int): AnnualAccountsRow?
}

class AccountsConflict(message: String) : RuntimeException(message)

/**
 * Rule: PM-FEE-013 — a year's accounts, per charge kind, from the entrance's own [postings] dated in it, beside the
 * year's [budget] lines where one is recorded (null where none is). Pure. A posting not in EUR stops it (PM-FEE-016), and so
 * does an income or expense of no charge kind: the accounts leave nothing out unannounced.
 */
// Rule: PM-FEE-013, PM-FEE-016
fun annualAccounts(postings: List<PostingRow>, budget: List<BudgetLine>?): List<AccountsLine> {
    check(postings.all { it.currency == "EUR" }) { "a posting not in EUR is not summed with EUR (PM-FEE-016)" }
    // Rule: PM-FEE-020 — the common parts' income and its uses are a line of the accounts once the year holds any.
    val common = Ledger.COMMON_PARTS.takeIf { postings.any { it.account.substringAfter(':', "") == Ledger.COMMON_PARTS } }
    val kinds = CostStream.entries.map { it.name } + listOfNotNull(common)
    val unknown = postings.map { it.account }.filter { a -> (a.startsWith("INCOME:") || a.startsWith("EXPENSE:")) && a.substringAfter(':') !in kinds }
    check(unknown.isEmpty()) { "an income or expense of no charge kind (${unknown.distinct()}) would be left out of the accounts" }
    val held = postings.groupBy { it.account }.mapValues { (_, ps) -> ps.sumOf { it.amountMinor } }
    val budgeted = budget?.associateBy { it.kind }
    return kinds.map { kind ->
        AccountsLine(
            kind,
            -(held[Ledger.incomeAccount(kind)] ?: 0),                                       // an income is a credit: below zero
            held[Ledger.expenseAccount(kind)] ?: 0,
            kind in Ledger.EXPENSES_POSTED,
            budgeted?.get(kind)?.incomeMinor,
            budgeted?.get(kind)?.expenseMinor,
        )
    }
}

@Service
class AnnualAccountsService(
    private val approvals: AnnualAccountsRepository,
    private val budgets: BudgetRepository,
    private val postings: PostingRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val decisions: GaDecisions,
    private val json: ObjectMapper,
    private val clock: Clock,
) {
    /**
     * Rule: PM-REG-011 — the GA's approval of an ended year's accounts, recorded as the passed decision of the entrance
     * that approved them, never a status: the figures it approved are frozen with their basis and versions.
     */
    // Rule: PM-FEE-013, PM-REG-011
    @Transactional
    fun approve(entranceId: UUID, request: ApproveAccounts): AnnualAccountsView {
        require(request.year in 1..9999) { "annual accounts are of a calendar year, not ${request.year}" }
        val today = LocalDate.parse(toSofiaDate(clock.instant()))                          // Rule: PM-SYS-004
        require(request.year < today.year) { "the accounts of ${request.year} are approved once the year has ended, not on $today" }
        require(decisions.passed(entranceId, request.decisionId)) {
            "no passed GA decision of this entrance is ${request.decisionId}: annual accounts are approved by one (PM-REG-011)"
        }
        if (approvals.findByEntranceIdAndYear(entranceId, request.year) != null) {
            throw AccountsConflict("this entrance's accounts for ${request.year} are already approved")
        }
        val budget = budgets.findByEntranceIdAndYear(entranceId, request.year)
        val lines = annualAccounts(yearOf(entranceId, request.year), budget?.let { json.readValue<List<BudgetLine>>(it.lines.json) })
        val basis = BasisJson.canonical(
            sortedMapOf(
                "entranceId" to entranceId.toString(), "decisionId" to request.decisionId, "year" to request.year,
                "budgetId" to budget?.id?.toString(), "lines" to lines,
            ),
        )
        val row = AnnualAccountsRow(
            UUID.randomUUID(), entranceId, request.decisionId, request.year, budget?.id, JsonbValue(json.writeValueAsString(lines)),
            JsonbValue(basis), BasisJson.hash(basis), CATALOGUE_VERSION, ENGINE_VERSION,
        )
        aggregates.insert(row)
        return view(row, lines, true)
    }

    /** Rule: PM-FEE-013 — the approved figures, and whether the year's postings still sum to them. */
    // Rule: PM-FEE-013, PM-REG-011
    @Transactional(readOnly = true)
    fun approved(entranceId: UUID, year: Int): AnnualAccountsView {
        require(year in 1..9999) { "annual accounts are of a calendar year, not $year" }
        val row = approvals.findByEntranceIdAndYear(entranceId, year)
            ?: throw NoSuchElementException("this entrance's accounts for $year are not approved")
        val lines: List<AccountsLine> = json.readValue(row.lines.json)
        val now = annualAccounts(yearOf(entranceId, year), null)
        val matches = lines.map { Triple(it.kind, it.incomeMinor, it.expenseMinor) } == now.map { Triple(it.kind, it.incomeMinor, it.expenseMinor) }
        return view(row, lines, matches)
    }

    private fun yearOf(entranceId: UUID, year: Int) =
        postings.findByEntranceIdAndValueDateBetween(entranceId, LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31))

    private fun view(row: AnnualAccountsRow, lines: List<AccountsLine>, matches: Boolean) =
        AnnualAccountsView(row.id, row.entranceId, row.year, row.decisionId, row.budgetId, lines, row.basisHash, matches)
}

/**
 * Rule: PM-REG-011 — the approval of an entrance's annual accounts: recorded by who keeps its accounts (PM-SEC-001),
 * read as the fund and the budget are — a report of the condominium with no person's debts in it.
 */
@RestController
@RequestMapping("/api/money/entrances/{entranceId}/annual-accounts")
class AnnualAccountsController(private val accounts: AnnualAccountsService, private val access: MoneyAccess, private val who: WhoAsks) {

    // Rule: PM-FEE-013, PM-REG-011
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun approve(@PathVariable entranceId: UUID, @RequestBody request: ApproveAccounts, signedIn: JwtAuthenticationToken?): AnnualAccountsView {
        access.keep(entranceId, who.of(signedIn))                                         // Rule: PM-SEC-001
        return accounts.approve(entranceId, request)
    }

    // Rule: PM-FEE-013, PM-REG-011
    @GetMapping("/{year}")
    fun approved(@PathVariable entranceId: UUID, @PathVariable year: Int, signedIn: JwtAuthenticationToken?): AnnualAccountsView {
        access.fund(entranceId, who.of(signedIn))                                         // Rule: PM-SEC-002
        return accounts.approved(entranceId, year)
    }

    /** No passed decision of the entrance, or a year that is not one or has not ended → 400. */
    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid approval"))

    /** No approval for that year → 404. */
    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not approved"))

    /** That year already approved, or the table's unique key on a raced one → 409. */
    @ExceptionHandler(AccountsConflict::class, DuplicateKeyException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: RuntimeException): Map<String, String> =
        mapOf("error" to ((e as? AccountsConflict)?.message ?: "this entrance's accounts for that year are already approved"))
}
