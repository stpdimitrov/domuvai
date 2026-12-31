package zues.app.money

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import zues.app.assembly.GaDecisions
import zues.app.registry.ClauseAnswer
import zues.app.registry.ClauseInForce
import zues.app.registry.ClosedComplexContracts
import zues.app.registry.ContractClauseSubject
import zues.app.registry.NoClauseReason
import zues.app.registry.UnitForCharging
import zues.app.registry.Units
import zues.law.CATALOGUE_VERSION
import zues.law.Constant
import zues.law.ENGINE_VERSION
import zues.law.FUND_FLOOR_SHARE_PCT
import zues.law.MINIMUM_WAGE_MINOR
import zues.law.constantOn
import zues.law.majorityRuleOn
import zues.law.fundFloorOn
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/** The pure [inForce], and recording with the collaborators mocked. `TariffVersionIT` proves the table and the real port. */
class TariffVersionTest {

    private val entrance = UUID.randomUUID()
    private val versions: TariffVersionRepository = mock()
    private val aggregates: JdbcAggregateTemplate = mock()
    private val split = majorityRuleOn(RUNNING_COST_SPLIT, "2026-01-01").id                // the law row's id, never typed
    private val decisions: GaDecisions = mock {
        on { passed(any(), any()) } doReturn true
        on { itemType(any(), any()) } doReturn RUNNING_COST_SPLIT                       // every cited decision carried the split (PM-FEE-003)
        on { itemMajority(any(), any()) } doReturn split
    }
    private val units: Units = mock {
        on { forEntrance(any(), any()) } doReturn listOf(
            UnitForCharging(UUID.randomUUID(), "1", "60.0000", false),
            UnitForCharging(UUID.randomUUID(), "2", "40.0000", false),
        )
    }
    private val floors: FundFloors = mock()                                             // no floor unless a test holds one: the law's own is LawTest's
    private val contracts: ClosedComplexContracts = mock()                              // no clause in force unless a test holds one
    private val tariffs = TariffVersions(versions, aggregates, decisions, jacksonObjectMapper(), units, floors, contracts)

    /** A floor of 6.21: 1% of a test minimum wage of 620.01, up to the cent. A test figure, never the law's (TODO(legal): PM-FUND-002). */
    private fun floorInForce() = whenever(floors.on(any())).thenReturn(
        fundFloorOn("2027-01-01", listOf(Constant(MINIMUM_WAGE_MINOR, "62001", "2026-01-01", "a test figure", false), constantOn(FUND_FLOOR_SHARE_PCT, "2027-01-01"))),
    )

    private fun fund(totalMinor: Long) = maintenance + AdoptedLine("REPAIR_FUND", "BY_IDEAL_PARTS", totalMinor = totalMinor)
    private fun stored() = argumentCaptor<TariffVersionRow>().also { verify(aggregates).insert(it.capture()) }.firstValue

    private fun row(from: String, to: String? = null) = TariffVersionRow(
        UUID.randomUUID(), entrance, "GA-$from", YearMonth.parse(from).atDay(1), to?.let { YearMonth.parse(it).atEndOfMonth() }, JsonbValue("{}"),
    )

    private val maintenance = listOf(AdoptedLine("MAINTENANCE", "BY_IDEAL_PARTS", totalMinor = 10_000))

    @Test
    fun `PM-FEE-012 the version in force for a month is the one begun latest by then, and a later one ends the earlier`() {
        val first = row("2026-01")
        val second = row("2026-06")
        val all = listOf(second, first)
        assertThat(inForce(all, YearMonth.parse("2025-12"))).isNull()
        assertThat(inForce(all, YearMonth.parse("2026-01"))).isEqualTo(first)
        assertThat(inForce(all, YearMonth.parse("2026-05"))).isEqualTo(first)
        assertThat(inForce(all, YearMonth.parse("2026-06"))).isEqualTo(second)
        assertThat(inForce(all, YearMonth.parse("2030-01"))).isEqualTo(second)
    }

    @Test
    fun `PM-FEE-012 a version is in force through its last month and not after, nor does the earlier one come back`() {
        val first = row("2026-01")
        val second = row("2026-06", to = "2026-08")
        val all = listOf(first, second)
        assertThat(inForce(all, YearMonth.parse("2026-08"))).isEqualTo(second)
        assertThat(inForce(all, YearMonth.parse("2026-09"))).isNull()
    }

    @Test
    fun `PM-FEE-012 every tariff version carries protocol_id and validity dates`() {
        val view = tariffs.record(entrance, RecordTariffVersion("GA-2027-1", "2027-01", "2027-06", maintenance, listOf(MeteredPrice("WATER", 230))))
        val stored = argumentCaptor<TariffVersionRow>().also { verify(aggregates).insert(it.capture()) }.firstValue
        assertThat(stored.decisionId).isEqualTo("GA-2027-1")
        assertThat(stored.validFrom).isEqualTo(LocalDate.of(2027, 1, 1))
        assertThat(stored.validTo).isEqualTo(LocalDate.of(2027, 6, 30))
        assertThat(view.decisionId).isEqualTo("GA-2027-1")
        assertThat(view.validFrom).isEqualTo("2027-01")
        assertThat(view.validTo).isEqualTo("2027-06")
        assertThat(view.lines).isEqualTo(maintenance)
        assertThat(view.consumption).containsExactly(MeteredPrice("WATER", 230))
        verify(decisions).passed(entrance, "GA-2027-1")
    }

    @Test
    fun `PM-FEE-006 a version before the repeal keeps the decided share, and a later one or one with no per-person line is refused`() {
        val perPerson = listOf(AdoptedLine("MANAGEMENT", "PER_PERSON", rateMinor = 500))
        val view = tariffs.record(entrance, RecordTariffVersion("GA-2023-1", "2023-01", "2023-08", perPerson, absentShare = "0.50"))
        assertThat(view.absentShare).isEqualTo("0.5")
        assertThat(stored().basis!!.json).contains("\"absentShare\":\"0.5\"")
        for (request in listOf(
            RecordTariffVersion("GA-2023-2", "2023-10", "2023-12", perPerson, absentShare = "0.5"),
            RecordTariffVersion("GA-2023-2", "2023-02", "2023-08", maintenance, absentShare = "0.5"),
            RecordTariffVersion("GA-2023-2", "2023-03", lines = perPerson, absentShare = "0.5"),             // open-ended
            RecordTariffVersion("GA-2023-2", "2023-04", "2023-09", perPerson, absentShare = "0.5"),          // ends past the repeal
        )) {
            assertThatThrownBy { tariffs.record(entrance, request) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-FEE-006")
        }
    }

    @Test
    fun `PM-FEE-012 a version on no passed decision of the entrance is refused naming the rule, and nothing is stored`() {
        whenever(decisions.passed(entrance, "GA-none")).thenReturn(false)
        assertThatThrownBy { tariffs.record(entrance, RecordTariffVersion("GA-none", "2027-01", lines = maintenance)) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("GA-none").hasMessageContaining("PM-FEE-012")
        verify(aggregates, never()).insert(any<TariffVersionRow>())
    }

    @Test
    fun `PM-FEE-012 a version on a decision a correction superseded is refused naming the correction, and nothing is stored`() {
        whenever(decisions.supersededBy(entrance, "GA-wrong")).thenReturn("GA-right")
        assertThatThrownBy { tariffs.record(entrance, RecordTariffVersion("GA-wrong", "2027-01", lines = maintenance)) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("superseded by its correction GA-right").hasMessageContaining("PM-FEE-012")
        verify(aggregates, never()).insert(any<TariffVersionRow>())
    }

    @Test
    fun `PM-FEE-012 a recorded version whose decision was corrected is read as recorded, naming the correction`() {
        val recorded = versionRow(entrance, "2026-01", decisionId = "GA-wrong", lines = maintenance)
        whenever(versions.findByEntranceId(entrance)).thenReturn(listOf(recorded, versionRow(entrance, "2026-06", lines = maintenance)))
        whenever(decisions.supersededBy(entrance, "GA-wrong")).thenReturn("GA-right")
        val read = tariffs.list(entrance, null)
        assertThat(read.single { it.id == recorded.id }).extracting({ it.decisionId }, { it.basisSupersededBy }).containsExactly("GA-wrong", "GA-right")
        assertThat(read.single { it.id != recorded.id }.basisSupersededBy).isNull()         // its decision stands
    }

    @Test
    fun `PM-FEE-012 two versions of an entrance beginning in the same month are refused`() {
        whenever(versions.findByEntranceId(entrance)).thenReturn(listOf(row("2027-01")))
        assertThatThrownBy { tariffs.record(entrance, RecordTariffVersion("GA-2027-2", "2027-01", lines = maintenance)) }
            .isInstanceOf(TariffVersionConflict::class.java)
        verify(aggregates, never()).insert(any<TariffVersionRow>())
    }

    @Test
    fun `PM-FEE-012 a version ending before it begins, on a malformed month, or with a malformed line is refused`() {
        val bad = listOf(
            RecordTariffVersion("GA-1", "2027-03", "2027-02", maintenance),
            RecordTariffVersion("GA-1", "2027-1-01", lines = maintenance),
            RecordTariffVersion("GA-1", "2027-01"),
            RecordTariffVersion("GA-1", "2027-01", lines = listOf(AdoptedLine("MAINTENANCE", "METERED", rateMinor = 1))),
            RecordTariffVersion("GA-1", "2027-01", lines = listOf(AdoptedLine("MAINTENANCE", "PER_UNIT", rateMinor = 1, totalMinor = 1))),
            RecordTariffVersion("GA-1", "2027-01", lines = listOf(AdoptedLine("MAINTENANCE", "PER_UNIT", rateMinor = -1))),
            RecordTariffVersion("GA-1", "2027-01", lines = listOf(AdoptedLine("REPAIR_FUND", "PER_UNIT", rateMinor = 1, item = "CONCIERGE"))),
            RecordTariffVersion("GA-1", "2027-01", consumption = listOf(MeteredPrice("CONCIERGE", 1))),
        )
        for (request in bad) {
            assertThatThrownBy { tariffs.record(entrance, request) }.isInstanceOf(IllegalArgumentException::class.java)
        }
        verify(aggregates, never()).insert(any<TariffVersionRow>())
    }

    @Test
    fun `PM-FUND-002 a fund contribution that leaves a unit below the floor is refused, with the floor and the contribution that meets it shown`() {
        floorInForce()
        val refused = assertThrows<FundBelowFloor> { tariffs.record(entrance, RecordTariffVersion("GA-2027-1", "2027-01", lines = fund(1_500))) }.shown
        assertThat(refused["floorMinor"]).isEqualTo(621L)                               // 1% of 620.01, up
        assertThat(refused["unit"]).isEqualTo("2")                                      // the smallest share decides
        assertThat(refused["unitChargeMinor"]).isEqualTo(600L)                          // 40% of 15.00
        assertThat(refused["entranceContributionMinor"]).isEqualTo(1_553L)              // 6.21 / 40% = 15.525, up
        assertThat(refused["legalDate"]).isEqualTo("2027-01-01")
        verify(floors).on(LocalDate.of(2027, 1, 1))                                     // the version's first day, not the clock's
        assertThrows<FundBelowFloor> { tariffs.record(entrance, RecordTariffVersion("GA-2027-1", "2027-01", lines = maintenance)) }   // no fund line pays nothing
        verify(aggregates, never()).insert(any<TariffVersionRow>())
    }

    @Test
    fun `PM-FUND-002 a fund contribution at the floor is recorded, and its basis names the floor, the wage and the versions`() {
        floorInForce()
        tariffs.record(entrance, RecordTariffVersion("GA-2027-1", "2027-01", lines = fund(1_553)))   // unit 2 pays 6.21, the floor exactly
        val row = stored()
        assertThat(row.basis!!.json).contains("\"checked\":true", "\"floorMinor\":621", "\"value\":\"62001\"", "\"unitsChecked\":2")
        assertThat(row.basisHash).isEqualTo(BasisJson.hash(row.basis!!.json))
        assertThat(listOf(row.lawVersion, row.engineVersion)).containsExactly(CATALOGUE_VERSION, ENGINE_VERSION)
    }

    @Test
    fun `PM-FUND-002 with no minimum wage in force the version is recorded, and its basis says the floor was not checked`() {
        tariffs.record(entrance, RecordTariffVersion("GA-2027-1", "2027-01", lines = maintenance))
        assertThat(stored().basis!!.json).contains("\"checked\":false", FLOOR_NOT_CHECKED)
        verify(units, never()).forEntrance(any(), any())                               // nothing is read that nothing checks
    }

    @Test
    fun `PM-FUND-002 the refusal answers 400 with the computed floor in its body`() {
        floorInForce()
        MockMvcBuilders.standaloneSetup(TariffVersionController(tariffs, mock(), mock())).build()
            .perform(
                post("/api/money/entrances/$entrance/tariff-versions").contentType(MediaType.APPLICATION_JSON)
                    .content("""{"decisionId":"GA-2027-1","validFrom":"2027-01","lines":[{"stream":"REPAIR_FUND","key":"BY_IDEAL_PARTS","totalMinor":1500}]}"""),
            )
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.floorMinor").value(621)).andExpect(jsonPath("$.entranceContributionMinor").value(1553))
            .andExpect(jsonPath("$.rule").value("PM-FUND-002"))
    }

    @Test
    fun `PM-FEE-003 a key other than per person on a decision not shown to carry the split at its majority is refused naming the rule, and nothing is stored`() {
        val controller = MockMvcBuilders.standaloneSetup(TariffVersionController(tariffs, mock(), mock())).build()
        for ((type, met) in listOf(null to null, "GENERAL" to majorityRuleOn("GENERAL", "2026-01-01").id, RUNNING_COST_SPLIT to null)) {     // untyped; another type; typed with no parts stated
            whenever(decisions.itemType(any(), any())).thenReturn(type)
            whenever(decisions.itemMajority(any(), any())).thenReturn(met)
            for (key in listOf("BY_IDEAL_PARTS", "PER_UNIT")) {
                controller.perform(
                    post("/api/money/entrances/$entrance/tariff-versions").contentType(MediaType.APPLICATION_JSON)
                        .content("""{"decisionId":"GA-2027-1","validFrom":"2027-01","lines":[{"stream":"MANAGEMENT","key":"$key","totalMinor":1500}]}"""),
                ).andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-FEE-003"))
            }
        }
        verify(aggregates, never()).insert(any<TariffVersionRow>())
    }

    @Test
    fun `PM-FEE-003 the key decision is the one cited apart, else the version's own, and the basis keeps it with the majority it met`() {
        tariffs.record(entrance, RecordTariffVersion("GA-2027-1", "2027-01", lines = maintenance, keyDecisionId = "GA-2027-2"))
        verify(decisions).itemMajority(entrance, "GA-2027-2")
        assertThat(stored().basis!!.json).contains("\"splitKey\":{\"decisionId\":\"GA-2027-2\",\"majorityRuleId\":\"$split\"}")
        whenever(decisions.supersededBy(any(), eq("GA-2027-2"))).thenReturn("GA-2027-3")                  // a key decision a correction superseded
        assertThatThrownBy { tariffs.record(entrance, RecordTariffVersion("GA-2027-1", "2027-02", lines = maintenance, keyDecisionId = "GA-2027-2")) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("GA-2027-3").hasMessageContaining("PM-FEE-003")
    }

    @Test
    fun `PM-FEE-002 per-person management and maintenance, and the fund by its parts, ask no key decision`() {
        whenever(decisions.itemType(any(), any())).thenReturn(null)
        tariffs.record(
            entrance,
            RecordTariffVersion("GA-2027-1", "2027-01", lines = listOf(AdoptedLine("MANAGEMENT", "PER_PERSON", rateMinor = 600), AdoptedLine("REPAIR_FUND", "BY_IDEAL_PARTS", totalMinor = 6_000))),
        )
        assertThat(stored().basis!!.json).doesNotContain("splitKey")
        assertThatThrownBy { tariffs.record(entrance, RecordTariffVersion("GA-2027-1", "2027-02", lines = listOf(AdoptedLine("MANAGEMENT", "PER_PERSON", rateMinor = 600)), keyDecisionId = "GA-2027-2")) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-FEE-002")      // a key decision cited for no key is not kept silently
    }

    @Test
    fun `PM-FEE-002 a version begun before the law bound the split to a majority is recorded with no key decision`() {
        whenever(decisions.itemType(any(), any())).thenReturn(null)
        val before = YearMonth.from(LocalDate.parse(split.substringAfter('@')).minusMonths(1)).toString()
        tariffs.record(entrance, RecordTariffVersion("GA-2023-1", before, lines = maintenance))
        assertThat(stored().basis!!.json).doesNotContain("splitKey")
    }

    // --- PM-FEE-010: each business unit's multiple is the version's, under its decision ---

    private val shop = UUID.randomUUID()
    private val flat = UUID.randomUUID()
    private val corner = UUID.randomUUID()
    private val min = zues.law.numberOn("BUSINESS_USE_MULTIPLIER_MIN", "2027-01-01").toInt()   // read, never typed
    private val max = zues.law.numberOn("BUSINESS_USE_MULTIPLIER_MAX", "2027-01-01").toInt()

    private fun withShop() = whenever(units.forEntrance(eq(entrance), any())).thenReturn(
        listOf(
            UnitForCharging(shop, "магазин", "40.0000", separateEntrance = false, businessUse = true),
            UnitForCharging(flat, "ап. 1", "30.0000", separateEntrance = false),
            UnitForCharging(corner, "ъглов магазин", "30.0000", separateEntrance = true, businessUse = true),
        ),
    )
    private fun multiples(vararg m: Pair<UUID, Int>) = m.map { (unit, multiple) -> UnitMultiple(unit.toString(), multiple) }

    @Test
    fun `PM-FEE-010 a version keeps each business unit's multiple under its own decision, in its row and its basis`() {
        withShop()
        val view = tariffs.record(entrance, RecordTariffVersion("GA-2027-1", "2027-01", lines = maintenance, businessMultiples = multiples(shop to max)))
        assertThat(view.businessMultiples).containsExactly(UnitMultiple(shop.toString(), max))
        val row = stored()
        assertThat(jacksonObjectMapper().readTree(row.lines.json).get("businessMultiples").single().get("multiple").asInt()).isEqualTo(max)
        val basis = jacksonObjectMapper().readTree(row.basis!!.json)
        assertThat(basis.get("businessMultiples").single().get("unitId").asText()).isEqualTo(shop.toString())   // PM-FEE-014: kept to reproduce
        assertThat(basis.get("decisionId").asText()).isEqualTo("GA-2027-1")
    }

    @Test
    fun `PM-FEE-010 a multiple outside the law's range is refused, and nothing is stored`() {
        withShop()
        for (outside in listOf(min - 1, max + 1)) {
            assertThatThrownBy { tariffs.record(entrance, RecordTariffVersion("GA-2027-1", "2027-01", lines = maintenance, businessMultiples = multiples(shop to outside))) }
                .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("statutory range").hasMessageContaining("PM-FEE-010")
        }
        verify(aggregates, never()).insert(any<TariffVersionRow>())
    }

    @Test
    fun `PM-FEE-010 a multiple no unit would pay is refused — a flat, a separate street entrance, no unit of the entrance, twice, or nothing it multiplies`() {
        withShop()
        val fundOnly = listOf(AdoptedLine("REPAIR_FUND", "BY_IDEAL_PARTS", totalMinor = 10_000))
        val refused = listOf(
            maintenance to multiples(flat to min) to "ап. 1",
            maintenance to multiples(corner to min) to "ъглов магазин",
            maintenance to multiples(UUID.randomUUID() to min) to "not a unit of this entrance",
            maintenance to multiples(shop to min, shop to max) to "once per version",
            fundOnly to multiples(shop to min) to "management and maintenance only",
        )
        for ((given, says) in refused) {
            assertThatThrownBy { tariffs.record(entrance, RecordTariffVersion("GA-2027-1", "2027-01", lines = given.first, businessMultiples = given.second)) }
                .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining(says).hasMessageContaining("PM-FEE-010")
        }
        verify(aggregates, never()).insert(any<TariffVersionRow>())
    }

    // --- PM-FEE-012 / PM-ORG-006: a closed complex's version may rest on its registered contract's clause (catalogue v1.10,
    // the owner's assumption A3, released without legal sign-off — not counsel's answer) ---

    private val contractId = UUID.randomUUID()
    private val hash = "ab".repeat(32)

    private fun clauseInForce() = whenever(contracts.clauseInForce(eq(entrance), any(), eq("чл. 7"))).thenReturn(
        ClauseAnswer(ClauseInForce(UUID.randomUUID(), "чл. 7", ContractClauseSubject.CHARGE_AMOUNT, contractId, hash), null),
    )

    @Test
    fun `PM-FEE-012 a closed complex with a registered contract in force on the first day rests its version on a clause and the contract's hash`() {
        clauseInForce()
        val view = tariffs.record(entrance, RecordTariffVersion(validFrom = "2027-01", lines = listOf(AdoptedLine("MAINTENANCE", "PER_PERSON", rateMinor = 500)), contractClause = " чл. 7 "))
        verify(contracts).clauseInForce(entrance, LocalDate.of(2027, 1, 1), "чл. 7")      // the version's first day, as registry answers it
        verify(decisions, never()).passed(any(), any())
        val row = stored()
        assertThat(row.decisionId).isNull()
        assertThat(listOf(row.contractClauseRef, row.contractId, row.contractHash)).containsExactly("чл. 7", contractId, hash)
        val basis = jacksonObjectMapper().readTree(row.basis!!.json)
        assertThat(basis.get("contractClause").get("contractHash").asText()).isEqualTo(hash)
        assertThat(basis.get("contractClause").get("clauseRef").asText()).isEqualTo("чл. 7")
        assertThat(row.basisHash).isEqualTo(BasisJson.hash(row.basis!!.json))
        assertThat(view.decisionId).isNull()
        assertThat(view.contractClause).isEqualTo(ContractClauseBasis("чл. 7", contractId, hash))
        assertThat(view.basisRef()).isEqualTo("contract:$contractId#чл. 7").isEqualTo(row.basisRef())   // what each charge line names
    }

    @Test
    fun `PM-FEE-012 a clause basis is refused for an ordinary entrance, a contract not in force or not registered on the first day, or with a decision beside it`() {
        for (reason in NoClauseReason.entries) {
            whenever(contracts.clauseInForce(any(), any(), any())).thenReturn(ClauseAnswer(null, reason))
            assertThatThrownBy { tariffs.record(entrance, RecordTariffVersion(validFrom = "2027-01", lines = maintenance, contractClause = "чл. 7")) }
                .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining(reason.name).hasMessageContaining("PM-FEE-012")
        }
        clauseInForce()
        for (request in listOf(
            RecordTariffVersion("GA-2027-1", "2027-01", lines = maintenance, contractClause = "чл. 7"),   // both
            RecordTariffVersion(validFrom = "2027-01", lines = maintenance),                              // neither
        )) {
            assertThatThrownBy { tariffs.record(entrance, request) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("exactly one")
        }
        verify(aggregates, never()).insert(any<TariffVersionRow>())
    }

    @Test
    fun `PM-ORG-006 the statutory charge rules still bind a closed complex's version on a contract clause — keys, absence, business multiple, fund floor`() {
        clauseInForce()
        withShop()
        val onClause = RecordTariffVersion(validFrom = "2027-01", lines = maintenance, contractClause = "чл. 7")
        assertThrows<SplitKeyNotCarried> { tariffs.record(entrance, onClause) }            // BY_IDEAL_PARTS maintenance: no split decision cited
        val perPerson = listOf(AdoptedLine("MAINTENANCE", "PER_PERSON", rateMinor = 500))
        assertThatThrownBy { tariffs.record(entrance, onClause.copy(validFrom = "2023-01", validTo = "2023-08", lines = perPerson, absentShare = "0.5")) }
            .hasMessageContaining("PM-FEE-006")
        assertThatThrownBy { tariffs.record(entrance, onClause.copy(lines = perPerson, businessMultiples = multiples(shop to max))) }
            .hasMessageContaining("PM-FEE-010")
        floorInForce()
        assertThrows<FundBelowFloor> { tariffs.record(entrance, onClause.copy(lines = perPerson + AdoptedLine("REPAIR_FUND", "BY_IDEAL_PARTS", totalMinor = 1_500))) }
        verify(aggregates, never()).insert(any<TariffVersionRow>())

        whenever(floors.on(any())).thenReturn(null)
        tariffs.record(entrance, onClause.copy(keyDecisionId = "GA-2026-9"))               // a key carried by a GA decision is kept with it
        assertThat(jacksonObjectMapper().readTree(stored().basis!!.json).get("splitKey").get("decisionId").asText()).isEqualTo("GA-2026-9")
    }
}
