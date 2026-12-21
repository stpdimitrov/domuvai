package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import zues.app.assembly.GaDecisions
import zues.app.evidence.Documents
import zues.app.evidence.StoreDocument
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.util.UUID

/**
 * Staged dunning against real PostgreSQL (PM-DEBT-009): bill a unit, escalate its debt step by step on stored evidence,
 * and read the complete history back — append-only, pinned, and shown on the arrears. Docker-gated — runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class DunningIT {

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
    @Autowired lateinit var documents: Documents
    @MockitoBean lateinit var decisions: GaDecisions

    private fun created(path: String, body: String, field: String) = UUID.fromString(
        json.readTree(
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated).andReturn().response.contentAsString,
        ).get(field).asText(),
    )

    @Test
    fun `PM-DEBT-009 the court packet shows a complete escalation history, each step evidenced and timestamped`() {
        val entranceId = created("/api/registry/entrances", """{"address":"ул. Раковски 1","label":"А","managementForm":"GA"}""", "entranceId")
        val unitId = UUID.fromString(
            json.readTree(
                mvc.perform(
                    post("/api/registry/entrances/$entranceId/units").contentType(MediaType.APPLICATION_JSON)
                        .content("""{"units":[{"designation":"ап. 1","unitType":"FLAT","idealParts":"100.0000","separateEntrance":false}]}"""),
                ).andExpect(status().isCreated).andReturn().response.contentAsString,
            ).get("unitIds")[0].asText(),
        )
        whenever(decisions.passed(eq(entranceId), eq("GA-2026-1"))).thenReturn(true)   // the decision the run's tariff cites (PM-FEE-012)
        mvc.perform(
            post("/api/money/entrances/$entranceId/charge-runs").contentType(MediaType.APPLICATION_JSON).content(
                json.writeValueAsString(
                    tariffs.adopted(entranceId, period = "2026-04", legalDate = "2026-04-01", lines = listOf(AdoptedLine("MANAGEMENT", "BY_IDEAL_PARTS", totalMinor = 10_000))),
                ),
            ),
        ).andExpect(status().isCreated)
        val author = created("/api/registry/parties", """{"entranceId":"$entranceId","fullName":"Мария Иванова"}""", "partyId")
        val notice = documents.store(StoreDocument(entranceId, "unit:$unitId", "NOTICE", "application/pdf", "покана".toByteArray(), author)).id
        whenever(decisions.passed(eq(entranceId), eq("GA-3"))).thenReturn(true)

        fun step(key: String, step: String, day: String, evidence: String) = mvc.perform(
            post("/api/money/entrances/$entranceId/dunning-steps").header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content("""{"unitId":"$unitId","step":"$step","stepDate":"$day",$evidence}"""),
        )
        val doc = "\"documentId\":\"$notice\""
        step("d-0", "FORMAL_NOTICE", "2026-05-10", doc).andExpect(status().isConflict)             // no reminder yet
        val first = json.readTree(step("d-1", "REMINDER", "2026-05-10", doc).andExpect(status().isCreated).andReturn().response.contentAsString)
        step("d-1", "REMINDER", "2026-05-10", doc).andExpect(status().isCreated).andExpect(jsonPath("$.stepId").value(first.get("stepId").asText()))
        step("d-2", "FORMAL_NOTICE", "2026-06-10", "\"documentId\":\"${UUID.randomUUID()}\"").andExpect(status().isBadRequest)
        step("d-3", "FORMAL_NOTICE", "2026-06-10", doc).andExpect(status().isCreated)
        step("d-4", "DECISION", "2026-07-10", "\"decisionId\":\"GA-9\"").andExpect(status().isBadRequest)
        step("d-5", "DECISION", "2026-07-10", "\"decisionId\":\"GA-3\"").andExpect(status().isCreated)
        step("d-6", "ART_410", "2026-08-10", doc).andExpect(status().isCreated)

        mvc.perform(get("/api/money/entrances/$entranceId/units/$unitId/dunning-steps"))
            .andExpect(jsonPath("$.length()").value(4))
            .andExpect(jsonPath("$[0].step").value("REMINDER"))
            .andExpect(jsonPath("$[1].step").value("FORMAL_NOTICE"))
            .andExpect(jsonPath("$[2].decisionId").value("GA-3"))
            .andExpect(jsonPath("$[3].step").value("ART_410"))
            .andExpect(jsonPath("$[3].stepDate").value("2026-08-10"))
            .andExpect(jsonPath("$[3].documentId").value(notice.toString()))
            .andExpect(jsonPath("$[3].recordedAt").isNotEmpty)
        mvc.perform(get("/api/money/entrances/$entranceId/arrears").param("asOf", "2026-08-10"))
            .andExpect(jsonPath("$.units[0].dunningStep").value("ART_410"))

        val id = first.get("stepId").asText()
        // append-only: a recorded step is never rewritten nor removed
        assertEquals(0, jdbc.update("UPDATE money.dunning_step SET step_date = '2026-01-01' WHERE id = ?::uuid", id))
        assertEquals(0, jdbc.update("DELETE FROM money.dunning_step WHERE id = ?::uuid", id))
        // ADR-001: the basis re-derives its hash, and the law and engine are pinned
        val pinned = jdbc.queryForMap("SELECT basis::text AS basis, basis_hash, law_version, engine_version FROM money.dunning_step WHERE id = ?::uuid", id)
        @Suppress("UNCHECKED_CAST")
        val basis = json.readValue(pinned["basis"].toString(), Map::class.java) as Map<String, Any?>
        assertEquals("PM-DEBT-009", basis["rule"])
        assertEquals(BasisJson.hash(pinned["basis"] as String), pinned["basis_hash"])   // as stored, not re-canonicalised (FEE-15, PM-LAW-007)
        assertEquals(CATALOGUE_VERSION, pinned["law_version"])
        assertEquals(ENGINE_VERSION, pinned["engine_version"])
    }
}
