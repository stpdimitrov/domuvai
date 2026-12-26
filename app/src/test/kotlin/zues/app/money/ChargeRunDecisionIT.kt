package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import java.util.UUID
import zues.app.SharedPostgres
import org.springframework.test.context.bean.override.mockito.MockitoBean

/**
 * The issue through the real port, over real rows: a run bills the tariff version in force for its period, recorded on a
 * decision `assembly` stores for the entrance (PM-FEE-012). TariffVersionIT has the recording; a stored run's rows are
 * ChargeRunPersistenceIT's.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class ChargeRunDecisionIT {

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
    @Autowired lateinit var chargeRuns: ChargeRunRepository
    @Autowired lateinit var jdbc: JdbcTemplate
    @MockitoBean lateinit var floors: FundFloors     // not this IT's subject: no fund floor is checked (PM-FUND-002) — TariffVersionIT checks the law's

    /** Each write under a fresh `Idempotency-Key`, which the keyed ones (a paper decision among them) require (PM-SYS-014); the others ignore it. */
    private fun send(path: String, body: String) = mvc.perform(post(path).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content(body))

    private fun entrance(): UUID {
        val made = send("/api/registry/entrances", """{"address":"ул. Раковски 1","label":"А","managementForm":"GA"}""")
            .andExpect(status().isCreated).andReturn().response.contentAsString
        val entrance = UUID.fromString(json.readTree(made).get("entranceId").asText())
        send(
            "/api/registry/entrances/$entrance/units",
            """{"units":[{"designation":"ап. 1","unitType":"FLAT","idealParts":"100.0000","separateEntrance":false}]}""",
        ).andExpect(status().isCreated)
        return entrance
    }

    private fun paperDecision(entrance: UUID): String {
        val recorded = send(
            "/api/assembly/entrances/$entrance/paper-decisions",
            """{"item":{"itemType":"RUNNING_COST_SPLIT","forParts":"60"},"decisionText":"Вноска за поддръжка","protocolDate":"2026-03-12","protocolRef":"Протокол 1","archiveLocation":"Папка","custodian":"Мария Иванова"}""",
        ).andExpect(status().isCreated).andReturn().response.contentAsString
        return json.readTree(recorded).get("id").asText()
    }

    private fun adopt(entrance: UUID, decisionId: String, from: String, totalMinor: Long, to: String? = null): String = json.readTree(
        send(
            "/api/money/entrances/$entrance/tariff-versions",
            json.writeValueAsString(RecordTariffVersion(decisionId, from, to, listOf(AdoptedLine("MAINTENANCE", "BY_IDEAL_PARTS", totalMinor = totalMinor)))),
        ).andExpect(status().isCreated).andReturn().response.contentAsString,
    ).get("id").asText()

    /** A run of [period] whose body also carries lines of its own, as an older client sent them: they bill nothing. */
    private fun issue(entrance: UUID, period: String) = send(
        "/api/money/entrances/$entrance/charge-runs",
        """{"period":"$period","legalDate":"$period-01","lines":[{"stream":"MAINTENANCE","key":"BY_IDEAL_PARTS","decisionId":"made-up","totalMinor":99999}]}""",
    )

    private fun billed(entrance: UUID, period: String): Long =
        json.readTree(issue(entrance, period).andExpect(status().isCreated).andReturn().response.contentAsString).get("totalMinor").asLong()

    @Test
    fun `PM-FEE-012 an issued run bills the version in force on a paper decision, not the caller's lines, and its basis names the version and its decision`() {
        val entrance = entrance()
        val decision = paperDecision(entrance)
        val version = adopt(entrance, decision, "2026-05", 10_000)
        val issued = json.readTree(issue(entrance, "2026-05").andExpect(status().isCreated).andReturn().response.contentAsString)
        assertThat(issued.get("totalMinor").asLong()).isEqualTo(10_000)
        val basis = chargeRuns.findById(UUID.fromString(issued.get("chargeRunId").asText())).orElseThrow().basis.json
        val tariff = json.readTree(basis).get("tariff")                                // read as JSON: the stored jsonb spaces it its own way
        assertThat(tariff.get("versionId").asText()).isEqualTo(version)
        assertThat(tariff.get("lines").map { it.get("decisionId").asText() }).containsExactly(decision)
        assertThat(basis).doesNotContain("made-up")
    }

    @Test
    fun `PM-FEE-012 a period with no version in force is refused and nothing is posted`() {
        val entrance = entrance()
        for (path in listOf("/api/money/entrances/$entrance/charge-runs/preview", "/api/money/entrances/$entrance/charge-runs")) {
            val refused = send(path, """{"period":"2026-05","legalDate":"2026-05-01"}""").andExpect(status().isBadRequest).andReturn().response.contentAsString
            assertThat(refused).contains("2026-05").contains("PM-FEE-012")
        }
        assertThat(chargeRuns.existsByEntranceIdAndPeriod(entrance, "2026-05")).isFalse()
    }

    @Test
    fun `PM-FEE-012 a run after a newer version begins bills the newer one, and a version whose validTo has passed is not used`() {
        val entrance = entrance()
        val decision = paperDecision(entrance)
        adopt(entrance, decision, "2026-01", 10_000, to = "2026-02")
        adopt(entrance, decision, "2026-04", 12_000)
        assertThat(billed(entrance, "2026-02")).isEqualTo(10_000)                                // its last month
        issue(entrance, "2026-03").andExpect(status().isBadRequest)                            // ended, and nothing falls back to it
        assertThat(chargeRuns.existsByEntranceIdAndPeriod(entrance, "2026-03")).isFalse()
        assertThat(billed(entrance, "2026-04")).isEqualTo(12_000)
    }

    @Test
    fun `PM-SEC-004 a correction leaves the issued run's rows as issued, the reads name it, and nothing new is billed on the superseded decision`() {
        val entrance = entrance()
        val wrong = paperDecision(entrance)
        adopt(entrance, wrong, "2026-05", 10_000)
        val run = json.readTree(issue(entrance, "2026-05").andExpect(status().isCreated).andReturn().response.contentAsString).get("chargeRunId").asText()
        val header = jdbc.queryForMap("SELECT * FROM money.charge_run WHERE id = ?::uuid", run)
        val lines = jdbc.queryForList("SELECT * FROM money.charge_line WHERE charge_run_id = ?::uuid ORDER BY id", run)
        val right = json.readTree(
            send(
                "/api/assembly/entrances/$entrance/paper-decisions/$wrong/corrections",
                """{"reason":"сумата е 120 евро","decision":{"item":{"itemType":"RUNNING_COST_SPLIT","forParts":"60"},"decisionText":"Вноска за поддръжка 120","protocolDate":"2026-03-12","protocolRef":"Протокол 1","archiveLocation":"Папка","custodian":"Мария Иванова"}}""",
            ).andExpect(status().isCreated).andReturn().response.contentAsString,
        ).get("id").asText()

        assertThat(jdbc.queryForMap("SELECT * FROM money.charge_run WHERE id = ?::uuid", run)).isEqualTo(header)                        // not reissued, not voided
        assertThat(jdbc.queryForList("SELECT * FROM money.charge_line WHERE charge_run_id = ?::uuid ORDER BY id", run)).isEqualTo(lines)
        mvc.perform(get("/api/money/entrances/$entrance/charge-runs")).andExpect(status().isOk)
            .andExpect(jsonPath("$[0].chargeRunId").value(run)).andExpect(jsonPath("$[0].basisSupersededBy").value(right))
        mvc.perform(get("/api/money/entrances/$entrance/tariff-versions")).andExpect(status().isOk)
            .andExpect(jsonPath("$[0].decisionId").value(wrong)).andExpect(jsonPath("$[0].basisSupersededBy").value(right))

        val refused = issue(entrance, "2026-06").andExpect(status().isBadRequest).andReturn().response.contentAsString     // the old version is still in force
        assertThat(refused).contains(wrong).contains(right).contains("PM-FEE-012")
        assertThat(chargeRuns.existsByEntranceIdAndPeriod(entrance, "2026-06")).isFalse()
        val again = send(
            "/api/money/entrances/$entrance/tariff-versions",
            json.writeValueAsString(RecordTariffVersion(wrong, "2026-06", lines = listOf(AdoptedLine("MAINTENANCE", "BY_IDEAL_PARTS", totalMinor = 12_000)))),
        ).andExpect(status().isBadRequest).andReturn().response.contentAsString
        assertThat(again).contains(right).contains("PM-FEE-012")
        adopt(entrance, right, "2026-06", 12_000)
        assertThat(billed(entrance, "2026-06")).isEqualTo(12_000)                                                                    // billed on the correction
    }
}
