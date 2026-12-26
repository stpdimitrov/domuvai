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
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.UUID

/** Monthly income and expense reports and the book, with the collaborators mocked. `MonthlyReportIT` proves the tables. */
class MonthlyReportTest {

    private val entrance = UUID.randomUUID()
    private val keeper = UUID.randomUUID()
    private val reports: MonthlyReportRepository = mock()
    private val postings: MonthlyReportPostingRepository = mock()
    private val journal: PostingRepository = mock()
    private val aggregates: JdbcAggregateTemplate = mock()
    private val json = jacksonObjectMapper()

    /** 30 Nov 2027 22:30 UTC is already 1 Dec 2027 in Sofia: November has ended there. */
    private val decemberInSofia = Clock.fixed(Instant.parse("2027-11-30T22:30:00Z"), ZoneOffset.UTC)
    private val service = service(decemberInSofia)
    private fun service(clock: Clock) = MonthlyReportService(reports, postings, journal, aggregates, json, clock)
    private val november = YearMonth.of(2027, 11)

    private fun leg(account: String, amountMinor: Long, on: String) =
        PostingRow(UUID.randomUUID(), entrance, UUID.randomUUID(), account, null, amountMinor, "EUR", LocalDate.parse(on))

    private val ledger = listOf(
        leg("BANK:OPERATING", 10_000, "2027-10-15"), leg("INCOME:MAINTENANCE", -10_000, "2027-10-15"),   // October: opens November
        leg("BANK:OPERATING", 4_000, "2027-11-01"), leg("INCOME:MAINTENANCE", -4_000, "2027-11-01"),
        leg("CASH", 500, "2027-11-30"), leg("INCOME:MANAGEMENT", -500, "2027-11-30"),
        leg("EXPENSE:REPAIR_FUND", 1_200, "2027-11-20"), leg("BANK:REPAIR_RENEWAL", -1_200, "2027-11-20"),
        leg("RECEIVABLE", 9_000, "2027-11-05"), leg("INCOME:REPAIR_FUND", -9_000, "2027-11-05"),
    )

    private fun stored() = argumentCaptor<MonthlyReportRow>().also { verify(aggregates).insert(it.capture()) }.firstValue

    private fun issued(figures: MonthlyFigures = monthlyFigures(november, ledger), on: String = "2027-12-01") = MonthlyReportRow(
        UUID.randomUUID(), entrance, "2027-11", JsonbValue(json.writeValueAsString(figures)), JsonbValue("{}"), "a".repeat(64), "v", "e", LocalDate.parse(on), keeper,
    )

    @Test
    fun `PM-REG-009 a month's report is its income and expense lines by account, their totals, and the money held at its start and end`() {
        val figures = monthlyFigures(november, ledger)
        assertThat(figures.income).containsExactly(
            ReportLine("INCOME:MAINTENANCE", 4_000), ReportLine("INCOME:MANAGEMENT", 500), ReportLine("INCOME:REPAIR_FUND", 9_000),
        )
        assertThat(figures.expense).containsExactly(ReportLine("EXPENSE:REPAIR_FUND", 1_200))
        assertThat(figures.incomeMinor to figures.expenseMinor).isEqualTo(13_500L to 1_200L)
        assertThat(figures.held).containsExactly(
            MoneyHeld("BANK:OPERATING", 10_000, 14_000), MoneyHeld("BANK:REPAIR_RENEWAL", 0, -1_200), MoneyHeld("CASH", 0, 500),
        )
        assertThatThrownBy { monthlyFigures(november, listOf(leg("CASH", 1, "2027-11-02").copy(currency = "BGN"))) }.hasMessageContaining("PM-FEE-016")
    }

    @Test
    fun `PM-REG-009 an ended month's report is archived frozen with its basis, hash stamp and versions, one per month`() {
        whenever(journal.findByEntranceIdAndValueDateLessThanEqual(entrance, LocalDate.of(2027, 11, 30))).thenReturn(ledger)
        val view = service.issue(entrance, november, keeper)
        val row = stored()
        assertThat(view.figures).isEqualTo(monthlyFigures(november, ledger))
        assertThat(row.basis.json).contains("PM-REG-009").contains("\"2027-11\"").contains("13500")
        assertThat(row.basisHash).isEqualTo(BasisJson.hash(row.basis.json)).isEqualTo(view.basisHash)
        assertThat(listOf(row.lawVersion, row.engineVersion)).containsExactly(CATALOGUE_VERSION, ENGINE_VERSION)
        assertThat(row.issuedOn to row.issuedBy).isEqualTo(LocalDate.of(2027, 12, 1) to keeper)
        whenever(reports.findByEntranceIdAndMonth(entrance, "2027-11")).thenReturn(row)
        assertThatThrownBy { service.issue(entrance, november, keeper) }.isInstanceOf(ReportConflict::class.java)
    }

    @Test
    fun `PM-REG-009 a month not yet ended in Sofia is not reported`() {
        val lastEvening = service(Clock.fixed(Instant.parse("2027-11-30T21:59:00Z"), ZoneOffset.UTC))
        listOf(november, YearMonth.of(2027, 12)).forEach {
            assertThatThrownBy { lastEvening.issue(entrance, it, keeper) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-REG-009")
        }
        verify(aggregates, never()).insert(any<MonthlyReportRow>())
    }

    @Test
    fun `PM-REG-009 the report stays frozen after a later posting dated into its month, which shows as not matching the ledger`() {
        val row = issued()
        whenever(reports.findByEntranceIdAndMonth(entrance, "2027-11")).thenReturn(row)
        whenever(journal.findByEntranceIdAndValueDateLessThanEqual(entrance, LocalDate.of(2027, 11, 30))).thenReturn(ledger)
        assertThat(service.read(entrance, november).matchesLedger).isTrue()
        whenever(journal.findByEntranceIdAndValueDateLessThanEqual(entrance, LocalDate.of(2027, 11, 30)))
            .thenReturn(ledger + leg("INCOME:MANAGEMENT", -1, "2027-11-29") + leg("CASH", 1, "2027-11-29"))
        val read = service.read(entrance, november)
        assertThat(read.matchesLedger).isFalse()
        assertThat(read.figures).isEqualTo(monthlyFigures(november, ledger))
        assertThatThrownBy { service.read(entrance, YearMonth.of(2027, 10)) }.isInstanceOf(NoSuchElementException::class.java)
    }

    @Test
    fun `PM-REG-009 a report is posted once, at a named place, on a day from its issue to today`() {
        val row = issued(on = "2027-12-01")
        whenever(reports.findByEntranceIdAndMonth(entrance, "2027-11")).thenReturn(row)
        val later = service(Clock.fixed(Instant.parse("2027-12-05T10:00:00Z"), ZoneOffset.UTC))
        for ((on, place) in listOf("2027-11-30" to "Входно табло", "2027-12-06" to "Входно табло", "2027-12-02" to "  ")) {
            assertThatThrownBy { later.post(entrance, november, PostReport(on, place), keeper) }.isInstanceOf(IllegalArgumentException::class.java)
        }
        verify(aggregates, never()).insert(any<MonthlyReportPostingRow>())
        later.post(entrance, november, PostReport("2027-12-02", " Входно табло "), keeper)
        val posting = argumentCaptor<MonthlyReportPostingRow>().also { verify(aggregates).insert(it.capture()) }.firstValue
        assertThat(listOf(posting.reportId, posting.postedOn, posting.place, posting.postedBy))
            .containsExactly(row.id, LocalDate.of(2027, 12, 2), "Входно табло", keeper)
        whenever(postings.findByReportId(row.id)).thenReturn(posting)
        assertThatThrownBy { later.post(entrance, november, PostReport("2027-12-03", "Табло"), keeper) }.isInstanceOf(ReportConflict::class.java)
        whenever(reports.findByEntranceId(entrance)).thenReturn(listOf(row))
        whenever(postings.findByEntranceId(entrance)).thenReturn(listOf(posting))
        assertThat(later.postedMonths(entrance)).containsExactly(november)
    }

    @Test
    fun `PM-REG-010 the book for a month equals the issued report's lines exactly, and a month with no report says so`() {
        whenever(journal.findByEntranceIdAndValueDateLessThanEqual(entrance, LocalDate.of(2027, 11, 30))).thenReturn(ledger)
        val view = service.issue(entrance, november, keeper)
        val row = stored()
        whenever(reports.findByEntranceId(entrance)).thenReturn(listOf(row))
        val book = service.book(entrance, YearMonth.of(2027, 10), november)
        assertThat(book.map { it.figures.month }).containsExactly("2027-10", "2027-11")
        assertThat(book[1].figures).isEqualTo(view.figures)
        assertThat(book[1].figures.income + book[1].figures.expense).isEqualTo(view.figures.income + view.figures.expense)
        assertThat(listOf(book[1].reportId, book[1].basisHash, book[1].matchesReport, book[1].posted)).containsExactly(row.id, row.basisHash, true, false)
        assertThat(book[0].reportId).isNull()
        assertThat(book[0].figures.income).containsExactly(ReportLine("INCOME:MAINTENANCE", 10_000))
        assertThatThrownBy { service.book(entrance, november, YearMonth.of(2027, 10)) }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `PM-REG-009 reports are issued and posted only by who keeps the accounts, and read as the fund is`() {
        val access: MoneyAccess = mock { on { keeper(any<UUID>(), anyOrNull()) } doThrow MoneyWriteForbidden("PM-SEC-001") }
        val mvc = MockMvcBuilders.standaloneSetup(MonthlyReportController(service, mock(), access, mock())).setControllerAdvice(MoneyRefusals()).build()
        val path = "/api/money/entrances/$entrance"
        mvc.perform(post("$path/monthly-reports/2027-11")).andExpect(status().isForbidden)
        mvc.perform(post("$path/monthly-reports/2027-11/posting").contentType(MediaType.APPLICATION_JSON).content("""{"postedOn":"2027-12-01","place":"Табло"}"""))
            .andExpect(status().isForbidden)
        verify(aggregates, never()).insert(any<Any>())
        mvc.perform(get("$path/monthly-reports/2027-11")).andExpect(status().isNotFound)
        mvc.perform(get("$path/monthly-reports/2027-13")).andExpect(status().isBadRequest)
        mvc.perform(get("$path/income-expense-book?from=2027-11&to=2027-11")).andExpect(status().isOk)
        verify(access, org.mockito.kotlin.times(3)).fund(eq(entrance), anyOrNull())
    }
}
