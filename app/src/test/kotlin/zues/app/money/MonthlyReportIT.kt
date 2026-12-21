package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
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
import zues.kernel.toSofiaDate
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/** Monthly reports over real rows and the real journal (PM-REG-009, PM-REG-010). [MonthlyReportTest] has the rest. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class MonthlyReportIT {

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
    @Autowired lateinit var monthly: MonthlyReports

    private val today = LocalDate.parse(toSofiaDate(Instant.now()))
    private val lastMonth = YearMonth.from(today).minusMonths(1)

    private fun entrance(): UUID {
        val made = mvc.perform(
            post("/api/registry/entrances").header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                .content("""{"address":"ул. Раковски 1","label":"А","managementForm":"GA"}"""),
        ).andExpect(status().isCreated).andReturn().response.contentAsString
        return UUID.fromString(json.readTree(made).get("entranceId").asText())
    }

    /** One balanced journal, in one statement so its deferred balance check runs on a whole journal. */
    private fun income(entrance: UUID, amountMinor: Long, on: LocalDate) {
        val journal = UUID.randomUUID()
        jdbc.update(
            "INSERT INTO money.posting (id, entrance_id, journal_id, account, amount_minor, value_date, acting_user_issuer, acting_user_id) VALUES (?, ?, ?, 'BANK:OPERATING', ?, ?, 'https://id.example.test', 'fixture'), (?, ?, ?, 'INCOME:MAINTENANCE', ?, ?, 'https://id.example.test', 'fixture')",
            UUID.randomUUID(), entrance, journal, amountMinor, on, UUID.randomUUID(), entrance, journal, -amountMinor, on,
        )
    }

    @Test
    fun `PM-REG-009 an ended month's report is archived once, frozen after a later posting, posted once, and equal to the book`() {
        val entrance = entrance()
        income(entrance, 23_000, lastMonth.atDay(10))
        income(entrance(), 777, lastMonth.atDay(10))                                         // another entrance's: never read here
        val path = "/api/money/entrances/$entrance/monthly-reports/$lastMonth"
        mvc.perform(post(path)).andExpect(status().isCreated)
            .andExpect(jsonPath("$.figures.incomeMinor").value(23000)).andExpect(jsonPath("$.basisHash").isString)
        mvc.perform(post(path)).andExpect(status().isConflict)
        mvc.perform(post("/api/money/entrances/$entrance/monthly-reports/${YearMonth.from(today)}")).andExpect(status().isBadRequest)
        income(entrance, 1, lastMonth.atEndOfMonth())
        mvc.perform(get(path)).andExpect(status().isOk)
            .andExpect(jsonPath("$.figures.incomeMinor").value(23000)).andExpect(jsonPath("$.matchesLedger").value(false))
        assertThat(monthly.postedMonths(entrance)).isEmpty()
        val posting = """{"postedOn":"$today","place":"Табло на входа"}"""
        mvc.perform(post("$path/posting").contentType(MediaType.APPLICATION_JSON).content(posting)).andExpect(status().isCreated)
            .andExpect(jsonPath("$.posting.place").value("Табло на входа"))
        mvc.perform(post("$path/posting").contentType(MediaType.APPLICATION_JSON).content(posting)).andExpect(status().isConflict)
        assertThat(monthly.postedMonths(entrance)).containsExactly(lastMonth)
        mvc.perform(get("/api/money/entrances/$entrance/income-expense-book?from=$lastMonth&to=$lastMonth")).andExpect(status().isOk)
            .andExpect(jsonPath("$[0].figures.incomeMinor").value(23001)).andExpect(jsonPath("$[0].matchesReport").value(false))
            .andExpect(jsonPath("$[0].posted").value(true))
    }

    @Test
    fun `PM-REG-010 the book equals the issued report, and a report and its posting are never altered nor emptied`() {
        val entrance = entrance()
        income(entrance, 5_000, lastMonth.atDay(1))
        val issued = mvc.perform(post("/api/money/entrances/$entrance/monthly-reports/$lastMonth")).andExpect(status().isCreated).andReturn().response.contentAsString
        val book = mvc.perform(get("/api/money/entrances/$entrance/income-expense-book?from=$lastMonth&to=$lastMonth"))
            .andExpect(status().isOk).andReturn().response.contentAsString
        assertThat(json.readTree(book)[0].get("figures")).isEqualTo(json.readTree(issued).get("figures"))
        assertThat(json.readTree(book)[0].get("matchesReport").asBoolean()).isTrue()
        mvc.perform(post("/api/money/entrances/$entrance/monthly-reports/$lastMonth/posting").contentType(MediaType.APPLICATION_JSON)
            .content("""{"postedOn":"$today","place":"Табло"}""")).andExpect(status().isCreated)
        assertThat(jdbc.update("UPDATE money.monthly_report SET month = '2000-01' WHERE entrance_id = ?", entrance)).isZero()
        assertThat(jdbc.update("DELETE FROM money.monthly_report_posting WHERE entrance_id = ?", entrance)).isZero()
        assertThatThrownBy { jdbc.execute("TRUNCATE money.monthly_report_posting") }.hasMessageContaining("not emptied")
        val row = jdbc.queryForMap("SELECT basis_hash, law_version, engine_version FROM money.monthly_report WHERE entrance_id = ?", entrance)
        assertThat(row["basis_hash"] as String).matches("[0-9a-f]{64}")
        assertThat(listOf(row["law_version"], row["engine_version"])).containsExactly(zues.law.CATALOGUE_VERSION, zues.law.ENGINE_VERSION)
    }
}
