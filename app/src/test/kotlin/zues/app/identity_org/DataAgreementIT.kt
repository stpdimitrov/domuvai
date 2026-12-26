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
import org.testcontainers.junit.jupiter.Testcontainers
import java.util.UUID
import zues.app.SharedPostgres

private const val DPA_REALM_IT = "https://id.example.test/realms/domuvai"

/** The firm's data agreement and onboarding checklist over HTTP on a real Postgres (PM-SEC-006, PM-SEC-004). Docker-gated. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.issuer-uri=$DPA_REALM_IT", "domuvai.auth.audience=domuvai-api", "domuvai.auth.mode=", "domuvai.auth.admins=operator-pm", "domuvai.deployment.mode=PROFESSIONAL"])
@AutoConfigureMockMvc
class DataAgreementIT {

    companion object {
        @JvmStatic
        val postgres = SharedPostgres.database()

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,app,intake,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
        }
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var jdbc: JdbcTemplate

    private fun admin() = jwt().jwt { it.subject("operator-pm").issuer(DPA_REALM_IT) }
    private fun record(entrance: UUID, mandate: UUID, body: String) = mvc.perform(
        post("/api/identity/entrances/$entrance/mandates/$mandate/data-agreement").contentType(MediaType.APPLICATION_JSON).content(body).with(admin()),
    )
    private fun read(entrance: UUID) = mvc.perform(get("/api/identity/entrances/$entrance/mandates/firm-onboarding").with(admin())).andExpect(status().isOk)

    @Test
    fun `PM-SEC-006 the onboarding checklist's data agreement is stored, open until role and agreement are both present, and never changed`() {
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, ?)", it, "ул. Данни 1") }
        val entrance = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'А', 'GA')", it, condominium) }
        val firm = UUID.randomUUID().also {
            jdbc.update("INSERT INTO identity_org.management_mandate (id, entrance_id, body, valid_from, valid_to, delegation_decision_id) VALUES (?, ?, 'PMC', '2026-01-01', '2099-01-01', 'decision')", it, entrance)
        }
        read(entrance).andExpect(jsonPath("$.mandateId").value(firm.toString()))
            .andExpect(jsonPath("$.items[0].item").value("DATA_AGREEMENT")).andExpect(jsonPath("$.items[0].open").value(true))
            .andExpect(jsonPath("$.items[0].missing[0]").value("DATA_ROLE")).andExpect(jsonPath("$.items[0].missing[1]").value("AGREEMENT"))
        record(entrance, firm, "{}").andExpect(status().isBadRequest)
        record(entrance, firm, """{"role":"PROCESSOR"}""").andExpect(status().isOk).andExpect(jsonPath("$.role").value("PROCESSOR"))
        read(entrance).andExpect(jsonPath("$.items[0].open").value(true)).andExpect(jsonPath("$.items[0].missing[0]").value("AGREEMENT"))
        val document = UUID.randomUUID()
        record(entrance, firm, """{"role":"PROCESSOR","agreementDocumentId":"$document"}""").andExpect(status().isOk)
        read(entrance).andExpect(jsonPath("$.items[0].open").value(false)).andExpect(jsonPath("$.items[0].dataAgreement.agreementDocumentId").value(document.toString()))
        mvc.perform(
            post("/api/identity/entrances/$entrance/mandates/$firm/data-agreement").contentType(MediaType.APPLICATION_JSON).content("""{"role":"PROCESSOR"}""")
                .with(jwt().jwt { it.subject("stranger").issuer(DPA_REALM_IT) }),
        ).andExpect(status().isForbidden)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM identity_org.pm_data_agreement WHERE mandate_id = ? AND by_subject = 'operator-pm'", Long::class.java, firm)).isEqualTo(2)
        assertThatThrownBy { jdbc.update("UPDATE identity_org.pm_data_agreement SET data_role = 'CONTROLLER' WHERE mandate_id = ?", firm) }.isInstanceOf(DataAccessException::class.java)
        assertThatThrownBy { jdbc.update("DELETE FROM identity_org.pm_data_agreement WHERE mandate_id = ?", firm) }.isInstanceOf(DataAccessException::class.java)
    }
}
