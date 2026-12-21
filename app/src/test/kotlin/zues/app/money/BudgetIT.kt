package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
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
import java.util.UUID

/** Budgets over real rows, through the real `GaDecisions` port and the real ledger (PM-FEE-013). [BudgetTest] has the rest. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class BudgetIT {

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
    @Autowired lateinit var jdbc: JdbcTemplate

    private fun send(path: String, body: String) = mvc.perform(post(path).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content(body))

    private fun entrance(): UUID {
        val made = send("/api/registry/entrances", """{"address":"ул. Раковски 1","label":"А","managementForm":"GA"}""")
            .andExpect(status().isCreated).andReturn().response.contentAsString
        return UUID.fromString(json.readTree(made).get("entranceId").asText())
    }

    private fun paperDecision(entrance: UUID): String {
        val recorded = send(
            "/api/assembly/entrances/$entrance/paper-decisions",
            """{"decisionText":"Вноска за поддръжка","protocolDate":"2026-11-10","protocolRef":"Протокол 1","archiveLocation":"Папка","custodian":"Мария Иванова"}""",
        ).andExpect(status().isCreated).andReturn().response.contentAsString
        return json.readTree(recorded).get("id").asText()
    }

    private val lines = """[{"kind":"MANAGEMENT","incomeMinor":60000,"expenseMinor":60000},{"kind":"MAINTENANCE","incomeMinor":240000,"expenseMinor":230000},{"kind":"REPAIR_FUND","incomeMinor":120000,"expenseMinor":50000}]"""

    private fun record(entrance: UUID, decisionId: String, year: Int = 2027) =
        send("/api/money/entrances/$entrance/budgets", """{"decisionId":"$decisionId","year":$year,"lines":$lines}""")

    /** One balanced journal, in one statement so its deferred balance check runs on a whole journal. */
    private fun income(entrance: UUID, stream: String, amountMinor: Long, on: String) {
        val journal = UUID.randomUUID()
        jdbc.update(
            "INSERT INTO money.posting (id, entrance_id, journal_id, account, amount_minor, value_date, acting_user_issuer, acting_user_id) VALUES (?, ?, ?, 'BANK:OPERATING', ?, ?::date, 'https://id.example.test', 'fixture'), (?, ?, ?, ?, ?, ?::date, 'https://id.example.test', 'fixture')",
            UUID.randomUUID(), entrance, journal, amountMinor, on, UUID.randomUUID(), entrance, journal, "INCOME:$stream", -amountMinor, on,
        )
    }

    @Test
    fun `PM-FEE-013 a budget adopted on a paper decision reads against the year's postings only, and a second for the year is refused`() {
        val entrance = entrance()
        val decision = paperDecision(entrance)
        record(entrance, decision).andExpect(status().isCreated)
        record(entrance, decision).andExpect(status().isConflict)
        income(entrance, "MAINTENANCE", 23_000, "2027-06-30")
        income(entrance, "MAINTENANCE", 999, "2028-01-01")                                 // the next year's: not this budget's actual
        income(entrance(), "MAINTENANCE", 777, "2027-06-30")                      // another entrance's: never read here

        mvc.perform(get("/api/money/entrances/$entrance/budgets/2027/vs-actual")).andExpect(status().isOk)
            .andExpect(jsonPath("$.decisionId").value(decision))
            .andExpect(jsonPath("$.lines[1].kind").value("MAINTENANCE"))
            .andExpect(jsonPath("$.lines[1].actualIncomeMinor").value(23000))
            .andExpect(jsonPath("$.lines[1].incomeVarianceMinor").value(-217000))
        mvc.perform(get("/api/money/entrances/$entrance/budgets/2028/vs-actual")).andExpect(status().isNotFound)
    }

    @Test
    fun `PM-FEE-013 a budget on a made-up id or another entrance's decision is refused, and a stored one keeps its basis and is never altered`() {
        val entrance = entrance()
        for (cited in listOf("GA-2027-1", paperDecision(entrance()))) {
            assertThat(record(entrance, cited).andExpect(status().isBadRequest).andReturn().response.contentAsString).contains("PM-FEE-013")
        }
        record(entrance, paperDecision(entrance)).andExpect(status().isCreated)
        jdbc.update("UPDATE money.budget SET year = 2030 WHERE entrance_id = ?", entrance)
        jdbc.update("DELETE FROM money.budget WHERE entrance_id = ?", entrance)
        org.assertj.core.api.Assertions.assertThatThrownBy { jdbc.execute("TRUNCATE money.budget CASCADE") }.hasMessageContaining("is not emptied")   // past the annual accounts that cite it: refused all the same
        val row = jdbc.queryForMap("SELECT year, basis_hash, law_version, engine_version FROM money.budget WHERE entrance_id = ?", entrance)
        assertThat(row["year"]).isEqualTo(2027)
        assertThat(row["basis_hash"] as String).matches("[0-9a-f]{64}")
        assertThat(listOf(row["law_version"], row["engine_version"])).containsExactly(zues.law.CATALOGUE_VERSION, zues.law.ENGINE_VERSION)
    }
}
