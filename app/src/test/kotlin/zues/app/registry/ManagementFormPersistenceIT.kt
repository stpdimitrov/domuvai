package zues.app.registry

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
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName

/** The management forms end to end against real PostgreSQL: HTTP → service → the table. Docker-gated. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class ManagementFormPersistenceIT {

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

    private fun register(form: String) = mvc.perform(
        post("/api/registry/entrances").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(RegisterEntranceRequest("ул. Раковски 1", form, form))),
    ).andReturn().response

    private fun stored() = listOf("registry.condominium", "registry.entrance")
        .map { jdbc.queryForObject("SELECT count(*) FROM $it", Long::class.java) }

    @Test
    fun `PM-GOV-001 each of the four forms is stored and read back, and a fifth is a 400 with nothing stored`() {
        val forms = listOf("GA", "ASSOCIATION", "GA+ASSOCIATION", "CLOSED_COMPLEX")
        forms.forEach { assertThat(register(it).status).isEqualTo(201) }      // each entrance is labelled with its form

        val listed = json.readTree(mvc.perform(get("/api/registry/entrances")).andReturn().response.contentAsByteArray)
        assertThat(listed.map { it["label"].asText() to it["managementForm"].asText() })
            .containsExactlyInAnyOrderElementsOf(forms.map { it to it })

        val before = stored()
        val refused = register("COOPERATIVE")

        assertThat(refused.status).isEqualTo(400)
        assertThat(json.readTree(refused.contentAsByteArray)["error"].asText())
            .isEqualTo("PM-GOV-001: managementForm must be one of GA, ASSOCIATION, GA+ASSOCIATION, CLOSED_COMPLEX")
        assertThat(stored()).isEqualTo(before)
    }
}
