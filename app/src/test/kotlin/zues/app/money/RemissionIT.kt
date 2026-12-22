package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import zues.app.assembly.GaDecisions
import zues.app.assembly.RemissionMark
import zues.app.assembly.RemittedUnit
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.util.UUID

/**
 * Remissions against real PostgreSQL (PM-DEBT-010): bill a unit for April and May, remit part of it under a GA decision,
 * and see the journal, the statement and the arrears show a remission — never a payment. Docker-gated — runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class RemissionIT {

    companion object {
        @Container
        @JvmStatic
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer(DockerImageName.parse("postgres:16"))

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,app,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username", postgres::getUsername)
            registry.add("spring.datasource.password", postgres::getPassword)
        }
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var json: ObjectMapper
    @Autowired lateinit var tariffs: TariffVersions
    @Autowired lateinit var jdbc: JdbcTemplate
    @MockitoBean lateinit var decisions: GaDecisions

    @BeforeEach
    fun everyDecisionButGa9Passed() {
        whenever(decisions.passed(any(), any())).thenReturn(true)
        whenever(decisions.passed(any(), eq("GA-9"))).thenReturn(false)
    }

    /** An entrance with ап. 1 (60%) and ап. 2 (40%), each billed for April and May, GA-7 remitting ап. 1; returns (entrance, ап. 1). */
    private fun billedUnit(ceilingMinor: Long? = null): Pair<UUID, UUID> {
        val entrance = mvc.perform(
            post("/api/registry/entrances").contentType(MediaType.APPLICATION_JSON)
                .content("""{"address":"ул. Раковски 1","label":"А","managementForm":"GA"}"""),
        ).andExpect(status().isCreated).andReturn().response.contentAsString
        val entranceId = UUID.fromString(json.readTree(entrance).get("entranceId").asText())
        val units = mvc.perform(
            post("/api/registry/entrances/$entranceId/units").contentType(MediaType.APPLICATION_JSON).content(
                """{"units":[
                     {"designation":"ап. 1","unitType":"FLAT","idealParts":"60.0000","separateEntrance":false},
                     {"designation":"ап. 2","unitType":"FLAT","idealParts":"40.0000","separateEntrance":false}
                   ]}""",
            ),
        ).andExpect(status().isCreated).andReturn().response.contentAsString
        // ап. 1 owes 18000 for each period: 60% of 10000 management + 20000 maintenance
        listOf("2026-04", "2026-05").forEach { period ->
            mvc.perform(
                post("/api/money/entrances/$entranceId/charge-runs").contentType(MediaType.APPLICATION_JSON).content(
                    json.writeValueAsString(
                        tariffs.adopted(entranceId, 
                            period = period, legalDate = "$period-01",
                            lines = listOf(
                                AdoptedLine("MANAGEMENT", "BY_IDEAL_PARTS", totalMinor = 10_000),
                                AdoptedLine("MAINTENANCE", "BY_IDEAL_PARTS", totalMinor = 20_000),
                            ),
                        ),
                    ),
                ),
            ).andExpect(status().isCreated)
        }
        val unitId = UUID.fromString(json.readTree(units).get("unitIds")[0].asText())
        whenever(decisions.remission(eq(entranceId), eq("GA-7"))).thenReturn(RemissionMark(listOf(RemittedUnit(unitId, ceilingMinor)), "GA-7"))
        return entranceId to unitId
    }

    private fun remit(entranceId: UUID, key: String, unitId: UUID, amountMinor: Long, decisionId: String = "GA-7"): ResultActions = mvc.perform(
        post("/api/money/entrances/$entranceId/remissions").header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
            .content("""{"unitId":"$unitId","amountMinor":$amountMinor,"valueDate":"2026-06-10","decisionId":"$decisionId"}"""),
    )

    @Test
    fun `PM-DEBT-010 a remission under a passed decision lowers the debt and is shown as a remission, not a payment`() {
        val (entranceId, unitId) = billedUnit()
        val id = json.readTree(
            remit(entranceId, "r-1", unitId, 20_000).andExpect(status().isCreated)
                .andExpect(jsonPath("$.allocation[0].debtDate").value("2026-04-01"))
                .andExpect(jsonPath("$.allocation[0].amountMinor").value(18_000))
                .andExpect(jsonPath("$.allocation[1].amountMinor").value(2_000))
                .andReturn().response.contentAsString,
        ).get("remissionId").asText()
        remit(entranceId, "r-1", unitId, 20_000).andExpect(status().isCreated).andExpect(jsonPath("$.remissionId").value(id))

        mvc.perform(get("/api/money/units/$unitId/statement"))
            .andExpect(jsonPath("$.balanceMinor").value(16_000))
            .andExpect(jsonPath("$.remissions[0].amountMinor").value(20_000))
            .andExpect(jsonPath("$.remissions[0].decisionId").value("GA-7"))
        mvc.perform(get("/api/money/units/$unitId/arrears").param("asOf", "2026-06-10"))
            .andExpect(jsonPath("$.totalMinor").value(16_000))
            .andExpect(jsonPath("$.remittedMinor").value(20_000))
            .andExpect(jsonPath("$.advanceMinor").value(0))
        mvc.perform(get("/api/money/entrances/$entranceId/journal").param("from", "2026-06-10").param("to", "2026-06-10"))
            .andExpect(jsonPath("$.journals[0].source").value("REMISSION"))
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM money.payment WHERE unit_id = ?::uuid", Int::class.java, unitId.toString()))
        // append-only: a recorded remission is never rewritten nor removed
        assertEquals(0, jdbc.update("UPDATE money.remission SET amount_minor = 1 WHERE id = ?::uuid", id))
        assertEquals(0, jdbc.update("DELETE FROM money.remission WHERE id = ?::uuid", id))
        // ADR-001: the basis cites the decision, its hash re-derives, and the law and engine are pinned
        val pinned = jdbc.queryForMap("SELECT basis::text AS basis, basis_hash, law_version, engine_version FROM money.remission WHERE id = ?::uuid", id)
        @Suppress("UNCHECKED_CAST")
        val basis = json.readValue(pinned["basis"].toString(), Map::class.java) as Map<String, Any?>
        assertEquals("GA-7", basis["decisionId"])
        assertEquals(BasisJson.hash(pinned["basis"] as String), pinned["basis_hash"])   // as stored, not re-canonicalised (FEE-15, PM-LAW-007)
        assertEquals(CATALOGUE_VERSION, pinned["law_version"])
        assertEquals(ENGINE_VERSION, pinned["engine_version"])
    }

    @Test
    fun `PM-DEBT-010 no passed decision, or more than is owed, and nothing is remitted`() {
        val (entranceId, unitId) = billedUnit()
        remit(entranceId, "r-1", unitId, 1_000, decisionId = "GA-9").andExpect(status().isBadRequest)
        remit(entranceId, "r-2", unitId, 36_001).andExpect(status().isConflict)
        mvc.perform(get("/api/money/units/$unitId/statement")).andExpect(jsonPath("$.balanceMinor").value(36_000))
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM money.remission WHERE unit_id = ?::uuid", Int::class.java, unitId.toString()))
    }

    @Test
    fun `PM-DEBT-010 a decision remits only the units its mark names, and within the ceiling it voted`() {
        val (entranceId, unitId) = billedUnit(ceilingMinor = 10_000)
        val other = UUID.fromString(jdbc.queryForObject("SELECT id::text FROM registry.unit WHERE entrance_id = ?::uuid AND id <> ?::uuid", String::class.java, entranceId.toString(), unitId.toString()))
        remit(entranceId, "r-1", other, 1_000).andExpect(status().isBadRequest)                    // ап. 2 is not remitted by GA-7
        remit(entranceId, "r-2", unitId, 6_000).andExpect(status().isCreated)
        remit(entranceId, "r-3", unitId, 4_001).andExpect(status().isConflict)                       // 10 001 would pass the ceiling
        remit(entranceId, "r-4", unitId, 4_000).andExpect(status().isCreated)
        assertEquals(10_000L, jdbc.queryForObject("SELECT sum(amount_minor) FROM money.remission WHERE unit_id = ?::uuid", Long::class.java, unitId.toString()))
    }
}
