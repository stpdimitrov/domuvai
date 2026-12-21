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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import java.util.UUID

/** Passport measures over real rows (PM-FUND-011). [FundAdequacyTest] has the projection. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class FundMeasureIT {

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

    private fun measure(entrance: UUID, code: String) =
        send("/api/money/entrances/$entrance/fund/measures", """{"code":"$code","title":"Покрив","plannedYear":2028,"costMinor":1500000,"passportReference":"ТП, част 3, т. 2"}""")

    @Test
    fun `PM-FUND-011 a measure is stored with its basis, one per code, for a registered entrance only, and is never altered`() {
        val made = send("/api/registry/entrances", """{"address":"ул. Раковски 1","label":"А","managementForm":"GA"}""")
            .andExpect(status().isCreated).andReturn().response.contentAsString
        val entrance = UUID.fromString(json.readTree(made).get("entranceId").asText())

        measure(entrance, "M-1").andExpect(status().isCreated)
        measure(entrance, "M-1").andExpect(status().isConflict)
        measure(UUID.randomUUID(), "M-1").andExpect(status().isNotFound)

        jdbc.update("UPDATE money.fund_measure SET cost_minor = 1 WHERE entrance_id = ?", entrance)
        jdbc.update("DELETE FROM money.fund_measure WHERE entrance_id = ?", entrance)
        assertThatThrownBy { jdbc.execute("TRUNCATE money.fund_measure") }.hasMessageContaining("is not emptied")
        val row = jdbc.queryForMap("SELECT cost_minor, planned_year, basis_hash, law_version, engine_version FROM money.fund_measure WHERE entrance_id = ?", entrance)
        assertThat(row["cost_minor"]).isEqualTo(1_500_000L)
        assertThat(row["planned_year"]).isEqualTo(2028)
        assertThat(row["basis_hash"] as String).matches("[0-9a-f]{64}")
        assertThat(listOf(row["law_version"], row["engine_version"])).containsExactly(zues.law.CATALOGUE_VERSION, zues.law.ENGINE_VERSION)
    }
}
