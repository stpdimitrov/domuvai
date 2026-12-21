package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.springframework.test.context.bean.override.mockito.MockitoBean
import zues.app.assembly.GaDecisions
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.util.UUID

/**
 * A certificate of outstanding obligations against real PostgreSQL (PM-DEBT-007): bill a unit, issue its certificate, pay
 * the debt, and read the certificate back with the figure it was issued with — append-only, pinned, every issue and read
 * logged. Docker-gated — runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class ObligationCertificateIT {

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
    @MockitoBean lateinit var decisions: GaDecisions     // the assembly's port: the tariff a run bills cites a decision it answers as passed (PM-FEE-012)

    @BeforeEach
    fun everyCitedDecisionPassed() { whenever(decisions.passed(any(), any())).thenReturn(true) }

    private fun created(path: String, body: String, field: String) = UUID.fromString(
        json.readTree(
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated).andReturn().response.contentAsString,
        ).get(field).asText(),
    )

    @Test
    fun `PM-DEBT-007 the figure is frozen at issue and certificate generation is logged`() {
        val entranceId = created("/api/registry/entrances", """{"address":"ул. Раковски 1","label":"А","managementForm":"GA"}""", "entranceId")
        val unitId = UUID.fromString(
            json.readTree(
                mvc.perform(
                    post("/api/registry/entrances/$entranceId/units").contentType(MediaType.APPLICATION_JSON)
                        .content("""{"units":[{"designation":"ап. 1","unitType":"FLAT","idealParts":"100.0000","separateEntrance":false}]}"""),
                ).andExpect(status().isCreated).andReturn().response.contentAsString,
            ).get("unitIds")[0].asText(),
        )
        mvc.perform(
            post("/api/money/entrances/$entranceId/charge-runs").contentType(MediaType.APPLICATION_JSON).content(
                json.writeValueAsString(
                    tariffs.adopted(entranceId, period = "2026-04", legalDate = "2026-04-01", lines = listOf(AdoptedLine("MANAGEMENT", "BY_IDEAL_PARTS", totalMinor = 10_000))),
                ),
            ),
        ).andExpect(status().isCreated)

        val path = "/api/money/entrances/$entranceId/units/$unitId/obligation-certificates"
        val issued = json.readTree(
            mvc.perform(post(path).header("Idempotency-Key", "c-1")).andExpect(status().isCreated)
                .andExpect(jsonPath("$.totalMinor").value(10_000)).andExpect(jsonPath("$.netMinor").value(10_000))
                .andExpect(jsonPath("$.issuedAt").isNotEmpty).andReturn().response.contentAsString,
        )
        val id = issued.get("certificateId").asText()
        mvc.perform(post(path).header("Idempotency-Key", "c-1")).andExpect(status().isCreated).andExpect(jsonPath("$.certificateId").value(id))
        mvc.perform(post("/api/money/entrances/$entranceId/units/${UUID.randomUUID()}/obligation-certificates").header("Idempotency-Key", "c-2"))
            .andExpect(status().isNotFound)

        // the debt is paid after the issue: the certificate keeps its figure
        mvc.perform(
            post("/api/money/entrances/$entranceId/payments").header("Idempotency-Key", "p-1").contentType(MediaType.APPLICATION_JSON)
                .content("""{"unitId":"$unitId","amountMinor":10000,"valueDate":"2026-05-20","receivedInto":"CASH"}"""),
        ).andExpect(status().isCreated)
        mvc.perform(get("$path/$id")).andExpect(status().isOk)
            .andExpect(jsonPath("$.totalMinor").value(10_000)).andExpect(jsonPath("$.issuedOn").value(issued.get("issuedOn").asText()))
        mvc.perform(get(path)).andExpect(jsonPath("$[0].certificateId").value(id)).andExpect(jsonPath("$[0].netMinor").value(10_000))
        mvc.perform(get("$path/${UUID.randomUUID()}")).andExpect(status().isNotFound)

        // append-only: an issued figure is never rewritten nor removed, nor is its log
        assertEquals(0, jdbc.update("UPDATE money.obligation_certificate SET total_minor = 0 WHERE id = ?::uuid", id))
        assertEquals(0, jdbc.update("DELETE FROM money.obligation_certificate WHERE id = ?::uuid", id))
        assertEquals(0, jdbc.update("DELETE FROM money.obligation_certificate_log WHERE unit_id = ?::uuid", unitId))
        // logged: the issue, the retried issue served again, and the two reads — sign-in switched off, so OPEN and nobody
        val acts = jdbc.queryForList("SELECT act FROM money.obligation_certificate_log WHERE unit_id = ?::uuid ORDER BY at, act", String::class.java, unitId)
        assertEquals(listOf("ISSUE", "READ", "READ", "READ"), acts)
        assertEquals(listOf("OPEN"), jdbc.queryForList("SELECT DISTINCT rule_id FROM money.obligation_certificate_log WHERE unit_id = ?::uuid", String::class.java, unitId))
        // ADR-001: the basis re-derives its hash, and the law and engine are pinned
        val pinned = jdbc.queryForMap("SELECT basis::text AS basis, basis_hash, law_version, engine_version FROM money.obligation_certificate WHERE id = ?::uuid", id)
        @Suppress("UNCHECKED_CAST")
        val basis = json.readValue(pinned["basis"].toString(), Map::class.java) as Map<String, Any?>
        assertEquals("PM-DEBT-007", basis["rule"])
        assertEquals(BasisJson.hash(pinned["basis"] as String), pinned["basis_hash"])   // as stored, not re-canonicalised (FEE-15, PM-LAW-007)
        assertEquals(CATALOGUE_VERSION, pinned["law_version"])
        assertEquals(ENGINE_VERSION, pinned["engine_version"])
    }
}
