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
import zues.app.registry.UnitForCharging
import zues.app.registry.Units
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.UUID

/** The fund projected against the passport's measures, with the collaborators mocked (PM-FUND-011). */
class FundAdequacyTest {

    private val entrance = UUID.randomUUID()
    private val json = jacksonObjectMapper()
    private val measures: FundMeasureRepository = mock { on { findByEntranceId(any()) } doReturn emptyList() }
    private val aggregates: JdbcAggregateTemplate = mock()
    private val fund: FundService = mock()
    private val versions: TariffVersionRepository = mock { on { findByEntranceId(any()) } doReturn emptyList() }
    private val units: Units = mock {
        on { entranceExists(any()) } doReturn true
        on { forEntrance(any(), any()) } doReturn listOf(
            UnitForCharging(UUID.randomUUID(), "1", "60.0000", false),
            UnitForCharging(UUID.randomUUID(), "2", "40.0000", false),
        )
    }
    private val clock = Clock.fixed(Instant.parse("2026-12-05T10:00:00Z"), ZoneOffset.UTC)   // Sofia: 2026-12-05
    private val service = FundAdequacies(measures, aggregates, fund, versions, units, json, clock)

    private fun measure(code: String, year: Int, cost: Long) = FundMeasureRow(
        UUID.randomUUID(), entrance, code, "Покрив $code", year, cost, "ТП, част 3, мярка $code", JsonbValue("{}"), "0".repeat(64), "v", "e",
    )

    private fun paid(code: String, amount: Long, status: DisbursementStatus = DisbursementStatus.PAID) =
        DisbursementView(UUID.randomUUID(), amount, "PASSPORT_MEASURE", "GA-1", code, null, null, status.name, LocalDate.of(2026, 10, 1))

    private fun fundHolding(available: Long, vararg disbursements: DisbursementView) =
        doReturn(FundView(entrance, "BG00", "Мария", available, 0, available, disbursements.toList())).whenever(fund).view(entrance)

    private fun fundTariff(from: String, totalMinor: Long, to: LocalDate? = null) = TariffVersionRow(
        UUID.randomUUID(), entrance, "GA-1", LocalDate.parse(from), to,
        JsonbValue(json.writeValueAsString(AdoptedTariff(listOf(AdoptedLine("REPAIR_FUND", "BY_IDEAL_PARTS", totalMinor = totalMinor)), emptyList()))),
    )

    @Test
    fun `PM-FUND-011 a year whose closing falls below zero is flagged underfunded by the gap, and the closing carries into the next`() {
        val years = projectAdequacy(1_000, YearMonth.of(2026, 11), { 100 }, listOf(MeasureRemaining("M", "Покрив", 2027, 2_500, 0, 2_500)))
        assertThat(years.map { listOf(it.year.toLong(), it.openingMinor, it.inflowMinor, it.measuresMinor, it.closingMinor, it.gapMinor) })
            .containsExactly(listOf(2026L, 1_000L, 200L, 0L, 1_200L, 0L), listOf(2027L, 1_200L, 1_200L, 2_500L, -100L, 100L))
        assertThat(years.map { it.underfunded }).containsExactly(false, true)
    }

    @Test
    fun `PM-FUND-011 measures planned for one year are summed, and an underfunded year can recover in the next`() {
        val years = projectAdequacy(0, YearMonth.of(2027, 1), { 100 }, listOf(
            MeasureRemaining("A", "Покрив", 2027, 1_000, 0, 1_000), MeasureRemaining("B", "Фасада", 2027, 500, 0, 500),
            MeasureRemaining("C", "Асансьор", 2029, 100, 0, 100),
        ))
        assertThat(years.map { it.year to it.closingMinor }).containsExactly(2027 to -300L, 2028 to 900L, 2029 to 2_000L)
        assertThat(years.map { it.underfunded }).containsExactly(true, false, false)
    }

    @Test
    fun `PM-FUND-011 a measure planned for a past year is still owed and falls in this year`() {
        val years = projectAdequacy(500, YearMonth.of(2026, 12), { 0 }, listOf(MeasureRemaining("M", "Покрив", 2024, 800, 0, 800)))
        assertThat(years).hasSize(1)
        assertThat(years[0].measuresMinor).isEqualTo(800)
        assertThat(years[0].gapMinor).isEqualTo(300)
    }

    @Test
    fun `PM-FUND-011 a measure's remaining cost is its estimate less the disbursements naming it, cancelled ones excepted, never below zero`() {
        val held = listOf(paid("M-1", 300), paid("M-1", 200, DisbursementStatus.COMMITTED), paid("M-1", 900, DisbursementStatus.CANCELLED), paid("M-2", 50))
        assertThat(remaining(measure("M-1", 2027, 1_000), held).let { it.disbursedMinor to it.remainingMinor }).isEqualTo(500L to 500L)
        assertThat(remaining(measure("M-2", 2027, 40), held).remainingMinor).isZero()
        val works = paid("M-1", 400).copy(purpose = "WORKS")
        assertThat(remaining(measure("M-1", 2027, 1_000), held + works).disbursedMinor).isEqualTo(500)
    }

    @Test
    fun `PM-FUND-011 the projection opens on the fund's available, adds the tariff's billed contribution and takes off the measures' remaining cost`() {
        fundHolding(50_000, paid("M-1", 30_000))
        whenever(measures.findByEntranceId(entrance)).thenReturn(listOf(measure("M-2", 2028, 300_000), measure("M-1", 2027, 100_000)))
        whenever(versions.findByEntranceId(entrance)).thenReturn(listOf(fundTariff("2026-01-01", 10_000)))

        val plan = service.project(entrance)

        assertThat(plan.from).isEqualTo("2026-12")
        assertThat(plan.unitsCounted).isEqualTo(2)
        assertThat(plan.measures.map { it.code to it.remainingMinor }).containsExactly("M-1" to 70_000L, "M-2" to 300_000L)
        assertThat(plan.years.map { it.year to it.closingMinor }).containsExactly(2026 to 60_000L, 2027 to 110_000L, 2028 to -70_000L)
        assertThat(plan.firstUnderfundedYear).isEqualTo(2028)
        assertThat(plan.largestGapMinor).isEqualTo(70_000)
        assertThat(plan.assumptions).isEqualTo(ADEQUACY_ASSUMPTIONS)
    }

    @Test
    fun `PM-FUND-011 a month with no tariff version in force brings nothing in`() {
        fundHolding(0)
        whenever(measures.findByEntranceId(entrance)).thenReturn(listOf(measure("M-1", 2027, 1)))
        whenever(versions.findByEntranceId(entrance)).thenReturn(listOf(fundTariff("2026-01-01", 10_000, to = LocalDate.of(2027, 3, 1))))
        assertThat(service.project(entrance).years.map { it.inflowMinor }).containsExactly(10_000L, 30_000L)   // Dec 2026; Jan–Mar 2027

        whenever(versions.findByEntranceId(entrance)).thenReturn(emptyList())
        assertThat(service.project(entrance).years.map { it.inflowMinor }).containsExactly(0L, 0L)
    }

    @Test
    fun `PM-FUND-011 an entrance with no plan and a fund in hand is not underfunded`() {
        fundHolding(1_000)
        val plan = service.project(entrance)
        assertThat(plan.years.map { it.year }).containsExactly(2026)
        assertThat(plan.firstUnderfundedYear).isNull()
        assertThat(plan.largestGapMinor).isZero()
    }

    @Test
    fun `PM-FUND-011 a measure is recorded with its basis and versions`() {
        val view = service.record(entrance, RecordMeasure("M-1", "Покрив", 2027, 100_000, "ТП, част 3"))
        val row = argumentCaptor<FundMeasureRow>().also { verify(aggregates).insert(it.capture()) }.firstValue
        assertThat(view.code).isEqualTo("M-1")
        assertThat(row.basis.json).contains("M-1").contains("100000").contains("EUR").contains("ТП, част 3")
        assertThat(row.basisHash).isEqualTo(BasisJson.hash(row.basis.json))
        assertThat(listOf(row.lawVersion, row.engineVersion)).containsExactly(CATALOGUE_VERSION, ENGINE_VERSION)
    }

    @Test
    fun `PM-FUND-011 a measure with a blank or padded code, no title, no passport reference, no year or no cost is refused, and nothing is stored`() {
        listOf(
            RecordMeasure(" M-1", "Покрив", 2027, 1, "ТП"), RecordMeasure("M-1", " ", 2027, 1, "ТП"), RecordMeasure("M-1", "Покрив", 2027, 1, ""),
            RecordMeasure("M-1", "Покрив", 0, 1, "ТП"), RecordMeasure("M-1", "Покрив", 2027, 0, "ТП"),
        ).forEach { assertThatThrownBy { service.record(entrance, it) }.isInstanceOf(IllegalArgumentException::class.java) }
        verify(aggregates, never()).insert(any<FundMeasureRow>())
    }

    @Test
    fun `PM-FUND-011 a second measure with a code the entrance already plans is a conflict, and one for no entrance is not found`() {
        whenever(measures.findByEntranceId(entrance)).thenReturn(listOf(measure("M-1", 2027, 1)))
        assertThatThrownBy { service.record(entrance, RecordMeasure("M-1", "Покрив", 2028, 5, "ТП")) }.isInstanceOf(MeasureConflict::class.java)
        whenever(units.entranceExists(entrance)).thenReturn(false)
        assertThatThrownBy { service.record(entrance, RecordMeasure("M-9", "Покрив", 2028, 5, "ТП")) }.isInstanceOf(NoSuchElementException::class.java)
        verify(aggregates, never()).insert(any<FundMeasureRow>())
    }

    @Test
    fun `PM-FUND-011 through the controller - recorded only by who keeps the accounts, read as the fund, 404 with no fund account`() {
        val refused: MoneyAccess = mock { on { keep(any<UUID>(), anyOrNull()) } doThrow MoneyWriteForbidden("PM-SEC-001") }
        val body = """{"code":"M-1","title":"Покрив","plannedYear":2027,"costMinor":100000,"passportReference":"ТП"}"""
        MockMvcBuilders.standaloneSetup(FundAdequacyController(service, refused, mock())).setControllerAdvice(MoneyRefusals()).build()
            .perform(post("/api/money/entrances/$entrance/fund/measures").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isForbidden)

        val access: MoneyAccess = mock()
        val mvc = MockMvcBuilders.standaloneSetup(FundAdequacyController(service, access, mock())).build()
        mvc.perform(post("/api/money/entrances/$entrance/fund/measures").contentType(MediaType.APPLICATION_JSON).content(body.replace("100000", "0")))
            .andExpect(status().isBadRequest)
        whenever(fund.view(entrance)).thenThrow(NoSuchElementException("no fund account"))
        mvc.perform(get("/api/money/entrances/$entrance/fund/adequacy")).andExpect(status().isNotFound)
        fundHolding(1_000)
        mvc.perform(get("/api/money/entrances/$entrance/fund/adequacy")).andExpect(status().isOk).andExpect(jsonPath("$.availableMinor").value(1_000))
        verify(access, times(2)).fund(any(), anyOrNull())
    }
}
