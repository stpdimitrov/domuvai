package zues.app.money

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import zues.app.assembly.GaDecisions
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** Approving a year's accounts, with the collaborators mocked. `AnnualAccountsIT` proves the table. */
class AnnualAccountsTest {

    private val entrance = UUID.randomUUID()
    private val approvals: AnnualAccountsRepository = mock()
    private val budgets: BudgetRepository = mock()
    private val postings: PostingRepository = mock()
    private val aggregates: JdbcAggregateTemplate = mock()
    private val decisions: GaDecisions = mock { on { passed(any(), any()) } doReturn true }
    private val json = jacksonObjectMapper()

    /** 31 Dec 2027 23:30 UTC is already 1 Jan 2028 in Sofia: 2027 has ended there. */
    private val newYearInSofia = Clock.fixed(Instant.parse("2027-12-31T23:30:00Z"), ZoneOffset.UTC)
    private val service = service(newYearInSofia)
    private fun service(clock: Clock) = AnnualAccountsService(approvals, budgets, postings, aggregates, decisions, json, clock)

    private val budgetLines = listOf(
        BudgetLine("MANAGEMENT", 60_000, 60_000), BudgetLine("MAINTENANCE", 240_000, 230_000), BudgetLine("REPAIR_FUND", 120_000, 50_000),
    )
    private val budget = BudgetRow(UUID.randomUUID(), entrance, "GA-B", 2027, JsonbValue(json.writeValueAsString(budgetLines)), JsonbValue("{}"), "0".repeat(64), "v", "e")

    private fun leg(account: String, amountMinor: Long) =
        PostingRow(UUID.randomUUID(), entrance, UUID.randomUUID(), account, null, amountMinor, "EUR", LocalDate.of(2027, 6, 1))

    private val year = listOf(
        leg("INCOME:MAINTENANCE", -20_000), leg("INCOME:REPAIR_FUND", -5_000), leg("RECEIVABLE", 25_000),
        leg("EXPENSE:REPAIR_FUND", 7_000), leg("BANK:REPAIR_RENEWAL", -7_000),
    )

    private fun stored() = argumentCaptor<AnnualAccountsRow>().also { verify(aggregates).insert(it.capture()) }.firstValue

    @Test
    fun `PM-FEE-013 a year's accounts are its postings per charge kind, beside the budget where one is recorded`() {
        assertThat(annualAccounts(year, budgetLines)).containsExactly(
            AccountsLine("MANAGEMENT", 0, 0, false, 60_000, 60_000),
            AccountsLine("MAINTENANCE", 20_000, 0, false, 240_000, 230_000),
            AccountsLine("REPAIR_FUND", 5_000, 7_000, true, 120_000, 50_000),
        )
        assertThat(annualAccounts(year, null).map { it.budgetIncomeMinor to it.budgetExpenseMinor }).containsOnly(null to null)
    }

    @Test
    fun `PM-FEE-016 a posting not in EUR stops the accounts rather than be summed with EUR`() {
        assertThatThrownBy { annualAccounts(listOf(leg("INCOME:MAINTENANCE", -1).copy(currency = "BGN")), null) }
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("PM-FEE-016")
    }

    @Test
    fun `PM-FEE-013 an income or expense of no charge kind stops the accounts rather than be left out of them`() {
        assertThatThrownBy { annualAccounts(listOf(leg("EXPENSE:CONCIERGE", 1)), null) }
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("EXPENSE:CONCIERGE")
    }

    @Test
    fun `PM-REG-011 approval is recorded as the passed decision that approved the year, with the frozen figures, basis and versions`() {
        whenever(budgets.findByEntranceIdAndYear(entrance, 2027)).thenReturn(budget)
        whenever(postings.findByEntranceIdAndValueDateBetween(entrance, LocalDate.of(2027, 1, 1), LocalDate.of(2027, 12, 31))).thenReturn(year)
        val view = service.approve(entrance, ApproveAccounts("GA-2028-1", 2027))
        val row = stored()
        assertThat(row.decisionId).isEqualTo("GA-2028-1")
        assertThat(row.budgetId).isEqualTo(budget.id)
        assertThat(view.lines).isEqualTo(annualAccounts(year, budgetLines))
        assertThat(row.lines.json).contains("20000").contains("7000")
        assertThat(row.basis.json).contains("GA-2028-1").contains(budget.id.toString()).contains("20000")
        assertThat(row.basisHash).isEqualTo(BasisJson.hash(row.basis.json)).isEqualTo(view.basisHash)
        assertThat(listOf(row.lawVersion, row.engineVersion)).containsExactly(CATALOGUE_VERSION, ENGINE_VERSION)
        assertThat(view.matchesLedger).isTrue()
        verify(decisions).passed(entrance, "GA-2028-1")
    }

    @Test
    fun `PM-FEE-013 a year with no recorded budget is still approved, its budget columns empty`() {
        val view = service.approve(entrance, ApproveAccounts("GA-2028-1", 2027))
        assertThat(view.budgetId).isNull()
        assertThat(stored().budgetId).isNull()
        assertThat(view.lines.map { it.budgetIncomeMinor }).containsOnlyNulls()
    }

    @Test
    fun `PM-REG-011 no passed GA decision of the entrance, no approval — refused naming the rule, nothing stored`() {
        whenever(decisions.passed(entrance, "GA-none")).thenReturn(false)
        assertThatThrownBy { service.approve(entrance, ApproveAccounts("GA-none", 2027)) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("GA-none").hasMessageContaining("PM-REG-011")
        verify(aggregates, never()).insert(any<AnnualAccountsRow>())
    }

    @Test
    fun `PM-REG-011 a year not yet ended in Sofia, or not a year, is refused`() {
        val lastEveningInSofia = service(Clock.fixed(Instant.parse("2027-12-31T21:59:00Z"), ZoneOffset.UTC))
        listOf(2027, 2028).forEach {
            assertThatThrownBy { lastEveningInSofia.approve(entrance, ApproveAccounts("GA-1", it)) }.isInstanceOf(IllegalArgumentException::class.java)
        }
        assertThatThrownBy { service.approve(entrance, ApproveAccounts("GA-1", 0)) }.isInstanceOf(IllegalArgumentException::class.java)
        verify(aggregates, never()).insert(any<AnnualAccountsRow>())
        service.approve(entrance, ApproveAccounts("GA-1", 2027))                                  // just past midnight in Sofia: ended
        verify(aggregates).insert(any<AnnualAccountsRow>())
    }

    @Test
    fun `PM-REG-011 one approval per entrance per year — a second is refused`() {
        whenever(approvals.findByEntranceIdAndYear(entrance, 2027)).thenReturn(mock())
        assertThatThrownBy { service.approve(entrance, ApproveAccounts("GA-2", 2027)) }.isInstanceOf(AccountsConflict::class.java)
        verify(aggregates, never()).insert(any<AnnualAccountsRow>())
    }

    @Test
    fun `PM-FEE-013 the approved figures are read as frozen, and a posting dated into the year since shows as not matching`() {
        val lines = annualAccounts(year, null)
        whenever(approvals.findByEntranceIdAndYear(entrance, 2027)).thenReturn(
            AnnualAccountsRow(UUID.randomUUID(), entrance, "GA-1", 2027, null, JsonbValue(json.writeValueAsString(lines)), JsonbValue("{}"), "a".repeat(64), "v", "e"),
        )
        whenever(postings.findByEntranceIdAndValueDateBetween(entrance, LocalDate.of(2027, 1, 1), LocalDate.of(2027, 12, 31))).thenReturn(year)
        assertThat(service.approved(entrance, 2027).matchesLedger).isTrue()
        whenever(postings.findByEntranceIdAndValueDateBetween(entrance, LocalDate.of(2027, 1, 1), LocalDate.of(2027, 12, 31)))
            .thenReturn(year + leg("INCOME:MANAGEMENT", -1))
        val read = service.approved(entrance, 2027)
        assertThat(read.matchesLedger).isFalse()
        assertThat(read.lines).isEqualTo(lines)
        assertThatThrownBy { service.approved(entrance, 2026) }.isInstanceOf(NoSuchElementException::class.java)
    }

    @Test
    fun `PM-REG-011 accounts are approved only by who keeps them, and read as the fund is`() {
        val access: MoneyAccess = mock { on { keep(any<UUID>(), anyOrNull()) } doThrow MoneyWriteForbidden("PM-SEC-001") }
        val mvc = MockMvcBuilders.standaloneSetup(AnnualAccountsController(service, access, mock())).setControllerAdvice(MoneyRefusals()).build()
        val path = "/api/money/entrances/$entrance/annual-accounts"
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(ApproveAccounts("GA-1", 2027))))
            .andExpect(status().isForbidden)
        verify(aggregates, never()).insert(any<AnnualAccountsRow>())
        mvc.perform(get("$path/2026")).andExpect(status().isNotFound)
        verify(access).fund(eq(entrance), anyOrNull())
    }

    @Test
    fun `PM-REG-011 through the controller, an unended year answers 400, a second approval 409 and none 404`() {
        val mvc = MockMvcBuilders.standaloneSetup(AnnualAccountsController(service, mock(), mock())).build()
        val path = "/api/money/entrances/$entrance/annual-accounts"
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(ApproveAccounts("GA-1", 2028))))
            .andExpect(status().isBadRequest).andExpect(jsonPath("$.error").exists())
        whenever(approvals.findByEntranceIdAndYear(entrance, 2027)).thenReturn(mock())
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(ApproveAccounts("GA-1", 2027))))
            .andExpect(status().isConflict)
        mvc.perform(get("$path/2026")).andExpect(status().isNotFound)
    }
}
