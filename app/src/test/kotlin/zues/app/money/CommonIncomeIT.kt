package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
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
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.SharedPostgres
import zues.app.assembly.GaDecisions
import java.util.UUID

/**
 * The common parts' income and its uses against real PostgreSQL (PM-FEE-020): credited to the entrance's own ledger,
 * spent only under a passed GA decision and never past what it earned, the records never rewritten. Docker-gated — runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class CommonIncomeIT {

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
    @Autowired lateinit var jdbc: JdbcTemplate
    @MockitoBean lateinit var decisions: GaDecisions

    private fun entrance(): UUID {
        val body = mvc.perform(
            post("/api/registry/entrances").contentType(MediaType.APPLICATION_JSON)
                .content("""{"address":"ул. Шипка 5","label":"А","managementForm":"GA"}"""),
        ).andExpect(status().isCreated).andReturn().response.contentAsString
        return UUID.fromString(json.readTree(body).get("entranceId").asText())
    }

    private fun send(path: String, key: String, body: String): ResultActions =
        mvc.perform(post(path).header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(body))

    private fun account(entranceId: UUID, account: String): Long = jdbc.queryForObject(
        "SELECT COALESCE(sum(amount_minor),0) FROM money.posting WHERE entrance_id = ? AND account = ?", Long::class.java, entranceId, account,
    )!!

    @Test
    fun `PM-FEE-020 letting income is credited to the entrance's ledger and spent only under a passed GA decision`() {
        val entranceId = entrance()
        whenever(decisions.passed(eq(entranceId), any())).thenReturn(false)
        whenever(decisions.passed(entranceId, "GA-7")).thenReturn(true)
        val incomes = "/api/money/entrances/$entranceId/common-income"
        val letting = """{"kind":"LETTING","amountMinor":12000,"valueDate":"2026-05-02","receivedInto":"OPERATING","contractRef":"Договор 4/2026"}"""
        val incomeId = json.readTree(
            send(incomes, "i-1", letting).andExpect(status().isCreated).andExpect(jsonPath("$.unspentMinor").value(12_000)).andReturn().response.contentAsString,
        ).get("id").asText()
        send(incomes, "i-1", letting).andExpect(status().isCreated).andExpect(jsonPath("$.id").value(incomeId))     // a retry posts nothing more
        send(incomes, "i-2", """{"kind":"ADVERTISING","amountMinor":500,"valueDate":"2026-05-02","receivedInto":"OPERATING"}""").andExpect(status().isBadRequest)
        assertEquals(listOf(12_000L, -12_000L), listOf(account(entranceId, "BANK:OPERATING"), account(entranceId, "INCOME:COMMON_PARTS")))

        val use = { key: String, decision: String, amount: Long ->
            send("$incomes/uses", key, """{"amountMinor":$amount,"valueDate":"2026-05-10","paidFrom":"OPERATING","decisionId":"$decision","purpose":"боя на входа"}""")
        }
        use("u-1", "GA-9", 1_000).andExpect(status().isBadRequest)                                                   // no passed decision
        use("u-2", "GA-7", 12_001).andExpect(status().isConflict)                                                    // past what it earned
        use("u-3", "GA-7", 12_000).andExpect(status().isCreated).andExpect(jsonPath("$.unspentMinor").value(0))
        assertEquals(listOf(0L, 12_000L), listOf(account(entranceId, "BANK:OPERATING"), account(entranceId, "EXPENSE:COMMON_PARTS")))

        mvc.perform(get("/api/money/entrances/$entranceId/journal").param("from", "2026-05-02").param("to", "2026-05-02"))
            .andExpect(status().isOk).andExpect(jsonPath("$.journals[0].source").value("COMMON_INCOME"))
        mvc.perform(get(incomes))
            .andExpect(status().isOk).andExpect(jsonPath("$.entries.length()").value(2))
            .andExpect(jsonPath("$.entries[0].type").value("USE")).andExpect(jsonPath("$.entries[0].decisionId").value("GA-7"))
            .andExpect(jsonPath("$.entries[1].id").value(incomeId)).andExpect(jsonPath("$.entries[1].contractRef").value("Договор 4/2026"))
        val listed = json.readTree(mvc.perform(get(incomes)).andReturn().response.contentAsString).get("entries")
        listed.forEach { assertEquals(BasisJson.hash(it.get("basis").asText()), it.get("basisHash").asText()) }
        mvc.perform(get("/api/money/entrances/${entrance()}/common-income")).andExpect(status().isOk).andExpect(jsonPath("$.entries.length()").value(0))
        assertEquals(0, jdbc.update("UPDATE money.common_income SET amount_minor = 1 WHERE id = ?::uuid", incomeId))
        assertEquals(0, jdbc.update("DELETE FROM money.common_income WHERE id = ?::uuid", incomeId))
        assertEquals(
            1,
            jdbc.queryForObject(
                "SELECT count(*) FROM money.common_income WHERE id = ?::uuid AND basis_hash <> '' AND law_version <> '' AND engine_version <> ''",
                Int::class.java, incomeId,
            ),
        )
    }
}
