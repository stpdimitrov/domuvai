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

private const val PM_REALM_IT = "https://id.example.test/realms/domuvai"

/** The firm's register entry over HTTP on a real Postgres, one administrator named (PM-PMC-001, PM-SEC-004). Docker-gated. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.issuer-uri=$PM_REALM_IT", "domuvai.auth.audience=domuvai-api", "domuvai.auth.mode=", "domuvai.auth.admins=operator-pm", "domuvai.deployment.mode=PROFESSIONAL"])
@AutoConfigureMockMvc
class PmRegistrationIT {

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
    @Autowired lateinit var registrations: PmRegistrationEntries

    private fun admin() = jwt().jwt { it.subject("operator-pm").issuer(PM_REALM_IT) }
    private fun record(entrance: UUID, mandate: UUID, until: String) = mvc.perform(
        post("/api/identity/entrances/$entrance/mandates/$mandate/pm-registration").contentType(MediaType.APPLICATION_JSON)
            .content("""{"traderEik":"131234567","registerNo":"ПУ-0042","validUntil":"$until"}""").with(admin()),
    )
    private fun read(entrance: UUID, on: String) = mvc.perform(get("/api/identity/entrances/$entrance/mandates/pm-registration?on=$on").with(admin())).andExpect(status().isOk)

    @Test
    fun `PM-PMC-001 the firm's register entry is stored, read VALID to its last day then EXPIRED, MISSING before any, absent for a self-managed entrance, and never changed`() {
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, ?)", it, "ул. Търговец 1") }
        // two entrances of one building: each its own label, as the registry keeps them (entrance_condominium_id_label_key)
        fun anEntrance(label: String) = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, ?, 'GA')", it, condominium, label) }
        val managed = anEntrance("А")
        val selfManaged = anEntrance("Б")
        // the firm's own mandate, written here as it rests on its delegation decision (PM-PMC-004; MandateAdministrationIT records one through the api)
        val firm = UUID.randomUUID().also {
            jdbc.update("INSERT INTO identity_org.management_mandate (id, entrance_id, body, valid_from, valid_to, delegation_decision_id) VALUES (?, ?, 'PMC', '2026-01-01', '2027-01-01', 'decision')", it, managed)
        }

        read(managed, "2026-03-01").andExpect(jsonPath("$.pmRegistration").value("MISSING")).andExpect(jsonPath("$.mandateId").value(firm.toString()))
        read(selfManaged, "2026-03-01").andExpect(jsonPath("$.on").value("2026-03-01")).andExpect(jsonPath("$.pmRegistration").doesNotExist())

        record(managed, firm, "2026-06-30").andExpect(status().isOk).andExpect(jsonPath("$.registerNo").value("ПУ-0042"))
        read(managed, "2026-06-30").andExpect(jsonPath("$.pmRegistration").value("VALID")).andExpect(jsonPath("$.entry.traderEik").value("131234567"))
        read(managed, "2026-07-01").andExpect(jsonPath("$.pmRegistration").value("EXPIRED"))
        record(managed, firm, "2031-06-30").andExpect(status().isOk)                       // renewed: the later entry supersedes
        read(managed, "2026-07-01").andExpect(jsonPath("$.pmRegistration").value("VALID")).andExpect(jsonPath("$.entry.validUntil").value("2031-06-30"))
        assertThat(jdbc.queryForObject("SELECT count(*) FROM identity_org.pm_registration WHERE mandate_id = ? AND by_subject = 'operator-pm'", Long::class.java, firm)).isEqualTo(2)

        assertThatThrownBy { jdbc.update("UPDATE identity_org.pm_registration SET valid_until = '2040-01-01' WHERE mandate_id = ?", firm) }.isInstanceOf(DataAccessException::class.java)
        assertThatThrownBy { jdbc.update("DELETE FROM identity_org.pm_registration WHERE mandate_id = ?", firm) }.isInstanceOf(DataAccessException::class.java)
        assertThatThrownBy {
            jdbc.update("INSERT INTO identity_org.pm_registration (id, entrance_id, mandate_id, trader_eik, register_no, valid_until, at) VALUES (?, ?, ?, '12', 'П', current_date, now())", UUID.randomUUID(), managed, firm)
        }.isInstanceOf(DataAccessException::class.java)
    }

    @Test
    fun `PM-PMC-002 the sweep's read gives each firm's mandate its latest entry, absence where none, and no other office`() {
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, ?)", it, "ул. Търговец 2") }
        val entrance = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'Б', 'GA')", it, condominium) }
        fun firm(from: String, to: String) = UUID.randomUUID().also {
            jdbc.update("INSERT INTO identity_org.management_mandate (id, entrance_id, body, valid_from, valid_to, delegation_decision_id) VALUES (?, ?, 'PMC', ?::date, ?::date, 'decision')", it, entrance, from, to)
        }
        val earlier = firm("2024-01-01", "2026-01-01")
        val current = firm("2026-01-01", "2028-01-01")
        jdbc.update("INSERT INTO identity_org.management_mandate (id, entrance_id, body, valid_from, valid_to) VALUES (?, ?, 'CTL', '2026-01-01', '2028-01-01')", UUID.randomUUID(), entrance)

        record(entrance, current, "2026-06-30").andExpect(status().isOk)
        record(entrance, current, "2031-06-30").andExpect(status().isOk)                    // renewed: the later entry stands

        val listed = registrations.standingOf(entrance).associateBy { it.mandateId }
        assertThat(listed.keys).containsExactlyInAnyOrder(earlier, current)
        assertThat(listed.getValue(earlier).entry).isNull()
        assertThat(listed.getValue(current).entry!!.validUntil).isEqualTo(java.time.LocalDate.parse("2031-06-30"))
    }

    @Test
    fun `PM-PMC-003 the firm's insurance is stored, a gap read NON_COMPLIANT, a correction supersedes, never changed`() {
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, ?)", it, "ул. Търговец 3") }
        val entrance = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'В', 'GA')", it, condominium) }
        val firm = UUID.randomUUID().also {
            jdbc.update("INSERT INTO identity_org.management_mandate (id, entrance_id, body, valid_from, valid_to, delegation_decision_id) VALUES (?, ?, 'PMC', '2026-01-01', '2028-01-01', 'decision')", it, entrance)
        }
        mvc.perform(
            post("/api/identity/entrances/$entrance/mandates/$firm/pm-registration").contentType(MediaType.APPLICATION_JSON)
                .content("""{"traderEik":"131234567","registerNo":"ПУ-0042","validUntil":"2031-01-01","receivedOn":"2026-03-02"}""").with(admin()),
        ).andExpect(status().isOk).andExpect(jsonPath("$.receivedOn").value("2026-03-02"))
        fun insure(body: String) = mvc.perform(
            post("/api/identity/entrances/$entrance/mandates/$firm/pm-insurance").contentType(MediaType.APPLICATION_JSON).content(body).with(admin()),
        )
        val first = insure("""{"insurer":"ЗК Пример","policyNo":"ПО-1","coverFrom":"2026-03-10","coverTo":"2026-09-30","concludedOn":"2026-03-10"}""")
            .andExpect(status().isOk).andReturn().response.contentAsString.let { Regex("\"policyId\":\"([^\"]+)\"").find(it)!!.groupValues[1] }
        read(entrance, "2026-03-18").andExpect(jsonPath("$.insurance.status").value("NON_COMPLIANT")).andExpect(jsonPath("$.insurance.breaches[0]").value("LATE_SUBMISSION"))
        insure("""{"insurer":"ЗК Пример","policyNo":"ПО-1","coverFrom":"2026-03-10","coverTo":"2026-09-30","concludedOn":"2026-03-10","submittedOn":"2026-03-16","supersedes":"$first"}""")
            .andExpect(status().isOk)
        read(entrance, "2026-03-18").andExpect(jsonPath("$.insurance.status").value("COMPLIANT"))
        read(entrance, "2026-10-01").andExpect(jsonPath("$.insurance.status").value("NON_COMPLIANT")).andExpect(jsonPath("$.insurance.breaches[0]").value("GAP"))
        insure("""{"insurer":"ЗК Пример","policyNo":"ПО-1","coverFrom":"2026-03-10","coverTo":"2026-09-30","concludedOn":"2026-03-10","supersedes":"$first"}""")
            .andExpect(status().isBadRequest)                                                // a record already superseded
        assertThat(registrations.standingOf(entrance).single().insuranceOn(java.time.LocalDate.parse("2026-03-18")).status).isEqualTo(InsuranceStatus.COMPLIANT)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM identity_org.pm_insurance WHERE mandate_id = ? AND by_subject = 'operator-pm'", Long::class.java, firm)).isEqualTo(2)
        assertThatThrownBy { jdbc.update("UPDATE identity_org.pm_insurance SET cover_to = '2040-01-01' WHERE mandate_id = ?", firm) }.isInstanceOf(DataAccessException::class.java)
        assertThatThrownBy { jdbc.update("DELETE FROM identity_org.pm_insurance WHERE mandate_id = ?", firm) }.isInstanceOf(DataAccessException::class.java)
    }
}
