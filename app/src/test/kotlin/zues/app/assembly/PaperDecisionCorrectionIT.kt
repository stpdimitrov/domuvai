package zues.app.assembly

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
import org.testcontainers.junit.jupiter.Testcontainers
import java.util.UUID
import zues.app.SharedPostgres
import org.springframework.test.context.bean.override.mockito.MockitoBean
import zues.app.money.FundFloors

/**
 * A mis-recorded paper decision corrected on a real Postgres, sign-in switched off as the demo runs (#398): what was
 * issued on it stays as issued, and the published reads answer the correction in its place. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class PaperDecisionCorrectionIT {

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
    @Autowired lateinit var decisions: GaDecisions
    @MockitoBean lateinit var floors: FundFloors     // not this IT's subject: no fund floor is checked (PM-FUND-002) — TariffVersionIT checks the law's

    private fun send(path: String, body: String) = mvc.perform(post(path).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content(body))
    private fun idOf(path: String, body: String, field: String = "id"): String =
        json.readTree(send(path, body).andExpect(status().isCreated).andReturn().response.contentAsString).get(field).asText()

    private val protocol = """{"item":{"itemType":"RUNNING_COST_SPLIT","forParts":"60"},"decisionText":"Вноска за поддръжка 100 евро","protocolDate":"2026-03-12","protocolRef":"Протокол 1","archiveLocation":"Папка","custodian":"Мария Иванова"}"""

    @Test
    fun `PM-FEE-012 a correction leaves an issued charge run as issued, and the tariff basis read follows it`() {
        val entrance = UUID.fromString(idOf("/api/registry/entrances", """{"address":"ул. Раковски 1","label":"А","managementForm":"GA"}""", "entranceId"))
        send("/api/registry/entrances/$entrance/units", """{"units":[{"designation":"ап. 1","unitType":"FLAT","idealParts":"100.0000","separateEntrance":false}]}""").andExpect(status().isCreated)
        val wrong = idOf("/api/assembly/entrances/$entrance/paper-decisions", protocol)
        idOf("/api/money/entrances/$entrance/tariff-versions", """{"decisionId":"$wrong","validFrom":"2026-05","lines":[{"stream":"MAINTENANCE","key":"BY_IDEAL_PARTS","totalMinor":10000}]}""")
        val run = idOf("/api/money/entrances/$entrance/charge-runs", """{"period":"2026-05","legalDate":"2026-05-01"}""", "chargeRunId")
        val issued = jdbc.queryForMap("SELECT * FROM money.charge_run WHERE id = ?::uuid", run)

        val right = idOf("/api/assembly/entrances/$entrance/paper-decisions/$wrong/corrections", """{"reason":"сумата е 120 евро","decision":${protocol.replace("100", "120")}}""")

        assertThat(jdbc.queryForMap("SELECT * FROM money.charge_run WHERE id = ?::uuid", run)).isEqualTo(issued)   // as issued: not reissued, not voided
        assertThat(issued["basis"].toString()).contains(wrong)
        assertThat(decisions.passed(entrance, wrong)).isTrue()
        assertThat(decisions.supersededBy(entrance, wrong)).isEqualTo(right)                                      // the basis says it was superseded
        assertThat(decisions.announcement(entrance, wrong)?.decisionId).isEqualTo(right)
        assertThat(decisions.announcement(entrance, wrong)?.text).isEqualTo("Вноска за поддръжка 120 евро")
        assertThat(decisions.supersededBy(entrance, right)).isNull()

        mvc.perform(get("/api/assembly/entrances/$entrance/paper-decisions")).andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].id").value(right)).andExpect(jsonPath("$[0].supersedes").value(wrong))
        mvc.perform(get("/api/assembly/entrances/$entrance/paper-decisions?withSuperseded=true")).andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(2)).andExpect(jsonPath("$[?(@.id == '$wrong')].supersededBy").value(right))
    }
}
