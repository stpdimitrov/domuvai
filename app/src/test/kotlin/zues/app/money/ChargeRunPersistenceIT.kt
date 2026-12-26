package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import java.util.UUID
import zues.app.SharedPostgres
import zues.app.assembly.GaDecisions

/**
 * Money persistence against real PostgreSQL: compute from registry units → store the jsonb
 * basis and the charge lines → prove they are immutable (PM-FEE-015). Exercises the jsonb
 * converter and the FKs, which cannot run without Docker. `disabledWithoutDocker` skips it
 * locally; it runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class ChargeRunPersistenceIT {

    companion object {
        @JvmStatic
        val postgres = SharedPostgres.database()

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,app,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
        }
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var json: ObjectMapper
    @Autowired lateinit var tariffs: TariffVersions
    @Autowired lateinit var chargeRuns: ChargeRunRepository
    @Autowired lateinit var chargeLines: ChargeLineRepository
    @Autowired lateinit var jdbc: JdbcTemplate
    @MockitoBean lateinit var decisions: GaDecisions
    @MockitoBean lateinit var floors: FundFloors     // not this IT's subject: no fund floor is checked (PM-FUND-002) — TariffVersionIT checks the law's

    @BeforeEach
    fun everyCitedDecisionPassed() { whenever(decisions.passed(any(), any())).thenReturn(true); decisions.carriesSplitKeys() }

    private fun runRequest(entranceId: UUID) = tariffs.adopted(
        entranceId, period = "2026-05", legalDate = "2026-05-01",
        lines = listOf(AdoptedLine("MAINTENANCE", "BY_IDEAL_PARTS", totalMinor = 10_000)),
    )

    private fun createEntrance(): UUID {
        val body = """{"address":"ул. Раковски 1","label":"А","managementForm":"GA"}"""
        val response = mvc.perform(
            post("/api/registry/entrances").contentType(MediaType.APPLICATION_JSON).content(body),
        ).andExpect(status().isCreated).andReturn().response.contentAsString
        return UUID.fromString(json.readTree(response).get("entranceId").asText())
    }

    private fun registerUnits(entranceId: UUID) {
        val body = """
            {"units":[
              {"designation":"ап. 1","unitType":"FLAT","idealParts":"60.0000","separateEntrance":false},
              {"designation":"ап. 2","unitType":"FLAT","idealParts":"40.0000","separateEntrance":false}
            ]}
        """.trimIndent()
        mvc.perform(
            post("/api/registry/entrances/$entranceId/units").contentType(MediaType.APPLICATION_JSON).content(body),
        ).andExpect(status().isCreated)
    }

    private fun issueRun(entranceId: UUID): UUID {
        val response = mvc.perform(
            post("/api/money/entrances/$entranceId/charge-runs")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(runRequest(entranceId))),
        ).andExpect(status().isCreated).andReturn().response.contentAsString
        return UUID.fromString(json.readTree(response).get("chargeRunId").asText())
    }

    @Test
    fun `issuing a run stores the basis and one typed line per unit`() {
        val entranceId = createEntrance().also { registerUnits(it) }
        val runId = issueRun(entranceId)

        val run = chargeRuns.findById(runId).orElseThrow()
        assertThat(run.basisHash).isNotBlank()
        assertThat(run.basis.json).contains("MAINTENANCE")   // the jsonb round-tripped
        assertThat(run.status).isEqualTo("COMPLETE")

        val lines = chargeLines.findByChargeRunId(runId)
        assertThat(lines).hasSize(2)
        assertThat(lines.map { it.component }).containsOnly("MAINTENANCE")
        assertThat(lines.sumOf { it.amountMinor }).isEqualTo(10_000)
    }

    @Test
    fun `PM-FEE-011 PM-FEE-003 a concierge line is stored as a second maintenance line, and every line names its decision`() {
        val entranceId = createEntrance().also { registerUnits(it) }
        val withConcierge = tariffs.adopted(
            entranceId, period = "2026-06", legalDate = "2026-06-01", decisionId = "GA-2026-2",
            lines = listOf(
                AdoptedLine("MAINTENANCE", "BY_IDEAL_PARTS", totalMinor = 10_000),
                AdoptedLine("MAINTENANCE", "BY_IDEAL_PARTS", totalMinor = 5_000, item = "CONCIERGE"),
            ),
        )
        val response = mvc.perform(
            post("/api/money/entrances/$entranceId/charge-runs")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(withConcierge)),
        ).andExpect(status().isCreated).andReturn().response.contentAsString
        val lines = chargeLines.findByChargeRunId(UUID.fromString(json.readTree(response).get("chargeRunId").asText()))

        assertThat(lines).hasSize(4)                                             // two per unit, one of them the concierge
        assertThat(lines.map { it.component }).containsOnly("MAINTENANCE")
        assertThat(lines.filter { it.item == "CONCIERGE" }.sumOf { it.amountMinor }).isEqualTo(5_000)
        assertThat(lines.map { it.decisionId }).containsOnly("GA-2026-2")              // the version's decision, on every line
    }

    @Test
    fun `PM-FEE-011 PM-FEE-003 the schema refuses a concierge line outside maintenance, and a new line without its decision`() {
        val entranceId = createEntrance().also { registerUnits(it) }
        val line = chargeLines.findByChargeRunId(issueRun(entranceId)).first()
        fun insert(component: String, item: String?, decision: String?) = jdbc.update(
            "INSERT INTO charge_line (id, entrance_id, charge_run_id, unit_id, component, allocation_key, quantity, " +
                "amount_minor, currency, derivation, item, decision_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'EUR', 'probe', ?, ?)",
            UUID.randomUUID(), line.entranceId, line.chargeRunId, line.unitId, component, line.allocationKey, line.quantity, 1L, item, decision,
        )
        assertThatThrownBy { insert("REPAIR_FUND", "CONCIERGE", "GA-2026-1") }.isInstanceOf(DataIntegrityViolationException::class.java)
        assertThatThrownBy { insert("MANAGEMENT", null, null) }.isInstanceOf(DataIntegrityViolationException::class.java)
        assertThat(insert("MANAGEMENT", null, "GA-2026-9")).isEqualTo(1)       // the same row with its decision is stored
    }

    @Test
    fun `PM-FEE-017 a metered line is stored as a maintenance line marked METERED, its quantity the reading`() {
        val entranceId = createEntrance()
        val body = """{"units":[{"designation":"ап. 1","unitType":"FLAT","idealParts":"60.0000","separateEntrance":false},""" +
            """{"designation":"ап. 2","unitType":"FLAT","idealParts":"40.0000","separateEntrance":false}]}"""
        val unitIds = json.readTree(
            mvc.perform(post("/api/registry/entrances/$entranceId/units").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated).andReturn().response.contentAsString,
        ).get("unitIds").map { it.asText() }
        val metered = tariffs.adopted(
            entranceId, period = "2026-07", legalDate = "2026-07-01", decisionId = "GA-2026-9",
            lines = listOf(AdoptedLine("MAINTENANCE", "BY_IDEAL_PARTS", totalMinor = 10_000)),
            consumption = listOf(MeteredPrice("WATER", 230)),
            readings = listOf(ReadingRequest(unitIds[0], "WATER", "12.345"), ReadingRequest(unitIds[1], "WATER", "0.500")),
        )
        val response = mvc.perform(
            post("/api/money/entrances/$entranceId/charge-runs").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(metered)),
        ).andExpect(status().isCreated).andReturn().response.contentAsString
        val runId = UUID.fromString(json.readTree(response).get("chargeRunId").asText())

        val water = chargeLines.findByChargeRunId(runId).single { it.item == "WATER" && it.unitId.toString() == unitIds[0] }
        assertThat(listOf(water.component, water.allocationKey, water.decisionId)).containsExactly("MAINTENANCE", "METERED", "GA-2026-9")
        assertThat(water.quantity).isEqualByComparingTo("12.345")
        assertThat(water.amountMinor).isEqualTo(2_839)
        assertThat(chargeRuns.findById(runId).orElseThrow().basis.json).contains("readingsThousandths")

        val unread = metered.copy(period = "2026-08", legalDate = "2026-08-01", readings = listOf(ReadingRequest(unitIds[0], "WATER", "1")))
        mvc.perform(
            post("/api/money/entrances/$entranceId/charge-runs").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(unread)),
        ).andExpect(status().isBadRequest)                                                    // a meter unread: the period stays open
        assertThat(chargeRuns.existsByEntranceIdAndPeriod(entranceId, "2026-08")).isFalse()
    }

    @Test
    fun `PM-FEE-017 the schema keeps METERED for metered items, and metered items for METERED`() {
        val entranceId = createEntrance().also { registerUnits(it) }
        val line = chargeLines.findByChargeRunId(issueRun(entranceId)).first()
        fun insert(component: String, key: String, item: String?) = jdbc.update(
            "INSERT INTO charge_line (id, entrance_id, charge_run_id, unit_id, component, allocation_key, quantity, " +
                "amount_minor, currency, derivation, item, decision_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'EUR', 'probe', ?, 'GA-2026-9')",
            UUID.randomUUID(), line.entranceId, line.chargeRunId, line.unitId, component, key, line.quantity, 1L, item,
        )
        assertThatThrownBy { insert("MAINTENANCE", "METERED", null) }
            .isInstanceOf(DataIntegrityViolationException::class.java).hasMessageContaining("charge_line_metered_is_consumption")
        assertThatThrownBy { insert("MAINTENANCE", "METERED", "CONCIERGE") }
            .isInstanceOf(DataIntegrityViolationException::class.java).hasMessageContaining("charge_line_metered_is_consumption")
        assertThatThrownBy { insert("MAINTENANCE", "PER_UNIT", "WATER") }
            .isInstanceOf(DataIntegrityViolationException::class.java).hasMessageContaining("charge_line_metered_is_consumption")
        assertThatThrownBy { insert("MANAGEMENT", "METERED", "WATER") }
            .isInstanceOf(DataIntegrityViolationException::class.java).hasMessageContaining("charge_line_item_is_maintenance")
        assertThat(insert("MAINTENANCE", "METERED", "HEATING")).isEqualTo(1)       // a metered maintenance line is stored
    }

    @Test
    fun `PM-FEE-015 an issued charge line cannot be updated`() {
        val entranceId = createEntrance().also { registerUnits(it) }
        val line = chargeLines.findByChargeRunId(issueRun(entranceId)).first()

        jdbc.update("UPDATE charge_line SET amount_minor = 999999 WHERE id = ?", line.id)

        assertThat(chargeLines.findById(line.id).orElseThrow().amountMinor).isEqualTo(line.amountMinor)
    }

    @Test
    fun `a second run for the same period is refused`() {
        val entranceId = createEntrance().also { registerUnits(it) }
        issueRun(entranceId)

        mvc.perform(
            post("/api/money/entrances/$entranceId/charge-runs")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(runRequest(entranceId))),
        ).andExpect(status().isConflict)
    }

    @Test
    fun `PM-FEE-010 the stored run charges the multiple to business through the common parts only, and a run without it is refused`() {
        val entranceId = createEntrance()
        val body = """{"units":[
            {"designation":"магазин 1","unitType":"FLAT","idealParts":"40.0000","businessUse":true},
            {"designation":"магазин 2","unitType":"FLAT","idealParts":"30.0000","businessUse":true,"separateEntrance":true},
            {"designation":"ап. 1","unitType":"FLAT","idealParts":"30.0000","separateEntrance":true}]}"""
        val (shop, corner, door) = json.readTree(
            mvc.perform(post("/api/registry/entrances/$entranceId/units").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated).andReturn().response.contentAsString,
        ).get("unitIds").map { it.asText() }
        val multiple = zues.law.numberOn("BUSINESS_USE_MULTIPLIER_MAX", "2026-08-01").toInt()
        fun run(period: String, multiples: List<UnitMultiple>) = post("/api/money/entrances/$entranceId/charge-runs").contentType(MediaType.APPLICATION_JSON).content(
            json.writeValueAsString(
                tariffs.adopted(
                    entranceId, period = period, legalDate = "$period-01", businessMultiples = multiples,
                    lines = listOf(AdoptedLine("MAINTENANCE", "PER_UNIT", rateMinor = 1_000)), decisionId = "GA-2026-7",
                ),
            ),
        )

        val response = mvc.perform(run("2026-08", listOf(UnitMultiple(shop, multiple)))).andExpect(status().isCreated).andReturn().response.contentAsString
        val runId = UUID.fromString(json.readTree(response).get("chargeRunId").asText())
        val charged = chargeLines.findByChargeRunId(runId).associate { it.unitId.toString() to it.amountMinor }
        assertThat(charged).isEqualTo(mapOf(shop to 1_000L * multiple, corner to 1_000L, door to 1_000L))
        mvc.perform(run("2026-07", emptyList())).andExpect(status().isBadRequest)       // a version that sets no figure for the shop

        // the basis records what the engine was given: who paid the multiple, and the figure — so the run reproduces
        val basis = json.readTree(chargeRuns.findById(runId).orElseThrow().basis.json)
        assertThat(basis.get("units").associate { it.get("unitId").asText() to it.get("businessUse").asBoolean() })
            .isEqualTo(mapOf(shop to true, corner to false, door to false))
        assertThat(basis.get("units").single { it.get("unitId").asText() == shop }.get("businessMultiple").asInt()).isEqualTo(multiple)   // per unit (PM-FEE-014)
        assertThat(basis.get("tariff").get("businessMultiplierDecisionId").asText()).isEqualTo("GA-2026-7")   // the version's decision, that chose it (PM-FEE-010)
    }
}
