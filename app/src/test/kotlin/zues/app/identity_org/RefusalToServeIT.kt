package zues.app.identity_org

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataAccessException
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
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

private const val REFUSAL_REALM_IT = "https://id.example.test/realms/domuvai"

/** Refusals to serve over HTTP on a real Postgres, one administrator named (PM-GOV-009, PM-SEC-004). Docker-gated. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.issuer-uri=$REFUSAL_REALM_IT", "domuvai.auth.audience=domuvai-api", "domuvai.auth.mode=", "domuvai.auth.admins=operator-r"])
@AutoConfigureMockMvc
class RefusalToServeIT {

    companion object {
        @Container
        @JvmStatic
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer(DockerImageName.parse("postgres:16"))

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,app,intake,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username", postgres::getUsername)
            registry.add("spring.datasource.password", postgres::getPassword)
        }
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var jdbc: JdbcTemplate

    private fun admin() = jwt().jwt { it.subject("operator-r").issuer(REFUSAL_REALM_IT) }
    private fun send(entrance: UUID, party: UUID, reason: String) = mvc.perform(
        post("/api/identity/entrances/$entrance/mandates/refusals").contentType(MediaType.APPLICATION_JSON)
            .content("""{"partyId":"$party","on":"2025-03-01","protocolRef":"Протокол № 2","reason":"$reason"}""").with(admin()),
    )

    @Test
    fun `PM-GOV-009 a refusal is stored only on a statutory ground, read beside the mandates, and never changed or removed`() {
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, ?)", it, "ул. Отказ 1") }
        val entrance = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'А', 'GA')", it, condominium) }
        val party = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.party (id, entrance_id, full_name) VALUES (?, ?, 'Иван Петров')", it, entrance) }

        send(entrance, party, "TOO_BUSY").andExpect(status().isBadRequest).andExpect(jsonPath("$.rule").value("PM-GOV-009"))
        send(entrance, party, "LASTING_ILLNESS").andExpect(status().isOk).andExpect(jsonPath("$.reason").value("LASTING_ILLNESS"))
        mvc.perform(get("/api/identity/entrances/$entrance/mandates/refusals").with(admin())).andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].partyId").value(party.toString())).andExpect(jsonPath("$[0].protocolRef").value("Протокол № 2"))
        assertThat(jdbc.queryForObject("SELECT by_subject FROM identity_org.board_service_refusal WHERE entrance_id = ?", String::class.java, entrance)).isEqualTo("operator-r")

        assertThatThrownBy { jdbc.update("UPDATE identity_org.board_service_refusal SET reason = 'PROLONGED_ABSENCE' WHERE entrance_id = ?", entrance) }.isInstanceOf(DataAccessException::class.java)
        assertThatThrownBy { jdbc.update("DELETE FROM identity_org.board_service_refusal WHERE entrance_id = ?", entrance) }.isInstanceOf(DataAccessException::class.java)
        assertThatThrownBy {
            jdbc.update("INSERT INTO identity_org.board_service_refusal (id, entrance_id, party_id, on_day, protocol_ref, reason, at) VALUES (?, ?, ?, current_date, 'П', 'TOO_BUSY', now())", UUID.randomUUID(), entrance, party)
        }.isInstanceOf(DataAccessException::class.java)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM identity_org.board_service_refusal WHERE entrance_id = ?", Long::class.java, entrance)).isEqualTo(1)
    }
}
