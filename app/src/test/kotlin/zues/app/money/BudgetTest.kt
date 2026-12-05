package zues.app.money

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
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
import java.time.LocalDate
import java.util.UUID

/** Recording a budget and reading it against the ledger, with the collaborators mocked. `BudgetIT` proves the table. */
class BudgetTest {

    private val entrance = UUID.randomUUID()
    private val budgets: BudgetRepository = mock()
    private val postings: PostingRepository = mock()
    private val aggregates: JdbcAggregateTemplate = mock()
    private val decisions: GaDecisions = mock { on { passed(any(), any()) } doReturn true }
    private val json = jacksonObjectMapper()
    private val service = Budgets(budgets, postings, aggregates, decisions, json)

    private val lines = listOf(
        BudgetLine("REPAIR_FUND", 120_000, 50_000),
        BudgetLine("MANAGEMENT", 60_000, 60_000),
        BudgetLine("MAINTENANCE", 240_000, 230_000),
    )

    private fun stored() = argumentCaptor<BudgetRow>().also { verify(aggregates).insert(it.capture()) }.firstValue

    private fun leg(account: String, amountMinor: Long, unit: UUID? = null) =
        PostingRow(UUID.randomUUID(), entrance, UUID.randomUUID(), account, unit, amountMinor, "EUR", LocalDate.of(2027, 3, 1))

    @Test
    fun `PM-FEE-013 a budget is recorded for a year under a passed decision, one line per charge kind, with its basis and versions`() {
        val view = service.record(entrance, RecordBudget("GA-2027-1", 2027, lines))
        val row = stored()
        assertThat(row.decisionId).isEqualTo("GA-2027-1")
        assertThat(row.year).isEqualTo(2027)
        assertThat(view.lines.map { it.kind }).containsExactly("MANAGEMENT", "MAINTENANCE", "REPAIR_FUND")
        assertThat(row.basis.json).contains("GA-2027-1").contains("2027").contains("240000")
        assertThat(row.basisHash).isEqualTo(BasisJson.hash(row.basis.json))
        assertThat(listOf(row.lawVersion, row.engineVersion)).containsExactly(CATALOGUE_VERSION, ENGINE_VERSION)
        verify(decisions).passed(entrance, "GA-2027-1")
    }

    @Test
    fun `PM-FEE-013 the same budget yields the same basis whatever order its lines came in`() {
        service.record(entrance, RecordBudget("GA-2027-1", 2027, lines))
        service.record(entrance, RecordBudget("GA-2027-1", 2027, lines.reversed()))
        val rows = argumentCaptor<BudgetRow>().also { verify(aggregates, times(2)).insert(it.capture()) }.allValues
        assertThat(rows[0].basisHash).isEqualTo(rows[1].basisHash)
    }

    @Test
    fun `PM-FEE-013 a budget on no passed decision of the entrance is refused naming the rule, and nothing is stored`() {
        whenever(decisions.passed(entrance, "GA-none")).thenReturn(false)
        assertThatThrownBy { service.record(entrance, RecordBudget("GA-none", 2027, lines)) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("GA-none").hasMessageContaining("PM-FEE-013")
        verify(aggregates, never()).insert(any<BudgetRow>())
    }

    @Test
    fun `PM-FEE-013 a budget missing a charge kind, repeating one, naming another, with a negative amount or no year is refused`() {
        val bad = listOf(
            RecordBudget("GA-1", 2027, lines.drop(1)),
            RecordBudget("GA-1", 2027, lines + lines[0]),
            RecordBudget("GA-1", 2027, lines.drop(1) + BudgetLine("CONCIERGE", 1, 1)),
            RecordBudget("GA-1", 2027, lines.drop(1) + BudgetLine("REPAIR_FUND", -1, 0)),
            RecordBudget("GA-1", 2027, lines.drop(1) + BudgetLine("REPAIR_FUND", 0, -1)),
            RecordBudget("GA-1", 0, lines),
        )
        bad.forEach { assertThatThrownBy { service.record(entrance, it) }.isInstanceOf(IllegalArgumentException::class.java) }
        verify(aggregates, never()).insert(any<BudgetRow>())
    }

    @Test
    fun `PM-FEE-013 one budget per entrance per year — a second is refused`() {
        whenever(budgets.findByEntranceIdAndYear(entrance, 2027)).thenReturn(mock())
        assertThatThrownBy { service.record(entrance, RecordBudget("GA-2027-2", 2027, lines)) }.isInstanceOf(BudgetConflict::class.java)
        verify(aggregates, never()).insert(any<BudgetRow>())
    }

    @Test
    fun `PM-FEE-013 actual income is what the kind's income account was credited, actual expense what its expense account was debited`() {
        val held = listOf(
            leg("RECEIVABLE", 25_000, unit = UUID.randomUUID()), leg("INCOME:MAINTENANCE", -20_000), leg("INCOME:REPAIR_FUND", -5_000),
            leg("INCOME:MAINTENANCE", -3_000), leg("BANK:OPERATING", 8_000),
            leg("EXPENSE:REPAIR_FUND", 70_000), leg("BANK:REPAIR_RENEWAL", -70_000),
        )
        val report = budgetVsActual(service.record(entrance, RecordBudget("GA-1", 2027, lines)).lines, held)
        assertThat(report).containsExactly(
            BudgetVsActualLine("MANAGEMENT", 60_000, 0, -60_000, 60_000, 0, -60_000, expensesRecorded = false),
            BudgetVsActualLine("MAINTENANCE", 240_000, 23_000, -217_000, 230_000, 0, -230_000, expensesRecorded = false),
            BudgetVsActualLine("REPAIR_FUND", 120_000, 5_000, -115_000, 50_000, 70_000, 20_000, expensesRecorded = true),
        )
    }

    @Test
    fun `PM-FEE-016 a posting not in EUR stops the budget read rather than be summed with EUR`() {
        assertThatThrownBy { budgetVsActual(lines, listOf(leg("INCOME:MAINTENANCE", -1).copy(currency = "BGN"))) }
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("PM-FEE-016")
    }

    @Test
    fun `PM-FEE-013 the report reads the postings dated in the budget's calendar year, and a year with no budget is not found`() {
        whenever(budgets.findByEntranceIdAndYear(entrance, 2027)).thenReturn(
            BudgetRow(UUID.randomUUID(), entrance, "GA-1", 2027, JsonbValue(json.writeValueAsString(lines)), JsonbValue("{}"), "0".repeat(64), "v", "e"),
        )
        whenever(postings.findByEntranceIdAndValueDateBetween(any(), any(), any())).thenReturn(listOf(leg("INCOME:MANAGEMENT", -100)))
        val report = service.vsActual(entrance, 2027)
        verify(postings).findByEntranceIdAndValueDateBetween(entrance, LocalDate.of(2027, 1, 1), LocalDate.of(2027, 12, 31))
        assertThat(report.decisionId).isEqualTo("GA-1")
        assertThat(report.lines.first { it.kind == "MANAGEMENT" }.actualIncomeMinor).isEqualTo(100)
        assertThatThrownBy { service.vsActual(entrance, 2028) }.isInstanceOf(NoSuchElementException::class.java)
        assertThatThrownBy { service.vsActual(entrance, 1_000_000_000) }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `PM-FEE-013 a budget is recorded only by who keeps the accounts, and read as the fund is`() {
        val access: MoneyAccess = mock { on { keep(any<UUID>(), org.mockito.kotlin.anyOrNull()) } doThrow MoneyWriteForbidden("PM-SEC-001") }
        val mvc = MockMvcBuilders.standaloneSetup(BudgetController(service, access, mock())).setControllerAdvice(MoneyRefusals()).build()
        val path = "/api/money/entrances/$entrance/budgets"
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(RecordBudget("GA-1", 2027, lines))))
            .andExpect(status().isForbidden)
        verify(aggregates, never()).insert(any<BudgetRow>())
        mvc.perform(get("$path/2030/vs-actual")).andExpect(status().isNotFound)
        verify(access).fund(org.mockito.kotlin.eq(entrance), org.mockito.kotlin.anyOrNull())
    }

    @Test
    fun `PM-FEE-013 through the controller, a malformed budget answers 400, a second for the year 409 and a year with none 404`() {
        val mvc = MockMvcBuilders.standaloneSetup(BudgetController(service, mock(), mock())).build()
        val path = "/api/money/entrances/$entrance/budgets"
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("""{"decisionId":"GA-1","year":2027,"lines":[]}"""))
            .andExpect(status().isBadRequest).andExpect(jsonPath("$.error").exists())
        whenever(budgets.findByEntranceIdAndYear(entrance, 2027)).thenReturn(mock())
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(RecordBudget("GA-1", 2027, lines))))
            .andExpect(status().isConflict)
        mvc.perform(get("$path/2030/vs-actual")).andExpect(status().isNotFound)
    }
}
