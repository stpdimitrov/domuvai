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
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.app.policy.Role
import java.time.LocalDate
import java.util.UUID

private const val POWERS_REALM_IT = "https://id.example.test/realms/domuvai"

/**
 * The firm's delegated-powers checklist over HTTP on a real Postgres, with the law's own delegable list — the
 * recommended answer to #957, held from the catalogue's legal baseline (PM-PMC-017): an act held back, or not yet
 * delegable, is refused onto a checklist; an act on the list is recorded, and a firm's staff member, wired as the
 * application wires the policy, then holds it — and nothing else. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.issuer-uri=$POWERS_REALM_IT", "domuvai.auth.audience=domuvai-api", "domuvai.auth.mode=", "domuvai.auth.admins=operator-powers", "domuvai.deployment.mode=PROFESSIONAL"])
@AutoConfigureMockMvc
class DelegatedPowersIT {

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
    @Autowired lateinit var policy: Policy

    private fun admin() = jwt().jwt { it.subject("operator-powers").issuer(POWERS_REALM_IT) }

    private fun checklist(entrance: UUID, mandate: UUID, from: String, powers: String, as_: org.springframework.test.web.servlet.request.RequestPostProcessor = admin()) = mvc.perform(
        post("/api/identity/entrances/$entrance/mandates/$mandate/delegated-powers").contentType(MediaType.APPLICATION_JSON)
            .content("""{"inForceFrom":"$from","powers":[$powers],"decisionRef":"Решение № 4"}""").with(as_),
    )

    /** An entrance a firm manages, with one officer assigned there from 2026-02-01: (entrance, mandate, officer). */
    private fun firmEntrance(): Triple<UUID, UUID, UUID> {
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, 'ул. Делегат 1')", it) }
        val entrance = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'А', 'GA')", it, condominium) }
        fun party(name: String) = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.party (id, entrance_id, full_name) VALUES (?, ?, ?)", it, entrance, name) }
        val firm = party("Управител ООД")
        val officer = party("Мария Иванова")
        val mandate = UUID.randomUUID().also {
            jdbc.update(
                "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref, delegation_decision_id) VALUES (?, ?, 'PMC', ?, '2026-01-01', '2028-01-01', 'Протокол № 1', 'decision')",
                it, entrance, firm,
            )
        }
        mvc.perform(
            post("/api/identity/entrances/$entrance/staff-assignments").contentType(MediaType.APPLICATION_JSON)
                .content("""{"mandateId":"$mandate","personId":"$officer","validFrom":"2026-02-01","assignmentRef":"Заповед № 7"}""").with(admin()),
        ).andExpect(status().isOk)
        return Triple(entrance, mandate, officer)
    }

    @Test
    fun `PM-PMC-017 a checklist naming an act held back is refused naming the rule — and a firm's staff member with none delegated is refused every action`() {
        val (entrance, mandate, officer) = firmEntrance()

        // keeping the accounts issues the чл. 410 packet — a claim against third parties: it stays with the chair
        checklist(entrance, mandate, "2026-09-03", "\"READ_FUND\",\"KEEP_ACCOUNTS\"").andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.rule").value("PM-PMC-017")).andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("KEEP_ACCOUNTS: a claim against third parties")))
        checklist(entrance, mandate, "2026-03-01", "\"READ_FUND\"").andExpect(status().isBadRequest).andExpect(jsonPath("$.rule").value("PM-PMC-017"))   // before the law holds it
        checklist(entrance, mandate, "2026-09-03", "\"TIE_LOGIN\"").andExpect(status().isBadRequest).andExpect(jsonPath("$.rule").value("PM-PMC-017"))   // the administrator's, never staff's
        checklist(entrance, mandate, "2026-09-03", "\"READ_FUND\"", jwt().jwt { it.subject("someone").issuer(POWERS_REALM_IT) }).andExpect(status().isForbidden)
        checklist(entrance, mandate, "2026-03-01", "").andExpect(status().isOk).andExpect(jsonPath("$.powers").isEmpty)
        checklist(entrance, mandate, "2026-03-01", "").andExpect(status().isConflict)                 // a change is a new checklist from a later day
        mvc.perform(get("/api/identity/entrances/$entrance/mandates/delegated-powers").with(admin())).andExpect(status().isOk).andExpect(jsonPath("$[0].mandateId").value(mandate.toString()))

        val staff = Asking(null, officer)
        assertThat(policy.rolesOf(staff, entrance, LocalDate.parse("2026-10-01"))).containsExactly(Held(Role.PMC_STAFF, entrance))
        for (action in Action.entries) assertThat(policy.decide(staff, action, Resource.OfEntrance(entrance), LocalDate.parse("2026-10-01")).allowed).describedAs("$action").isFalse()

        EntranceScope.within(EntranceScope.System("test: tampering")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM identity_org.delegated_powers WHERE entrance_id = ?", Long::class.java, entrance)).isEqualTo(1)
            assertThat(jdbc.queryForObject("SELECT count(*) FROM identity_org.mandate_act WHERE entrance_id = ? AND act = 'RECORD_REFUSED'", Long::class.java, entrance)).isEqualTo(1)
            assertThatThrownBy { jdbc.update("UPDATE identity_org.delegated_powers SET powers = ARRAY['READ_FUND'] WHERE entrance_id = ?", entrance) }.isInstanceOf(DataAccessException::class.java)
            assertThatThrownBy { jdbc.update("DELETE FROM identity_org.delegated_powers WHERE entrance_id = ?", entrance) }.isInstanceOf(DataAccessException::class.java)
        }
    }

    @Test
    fun `PM-PMC-005 a checklist naming the risk board is recorded — and the staff member then reads the risk board, and only what it delegates`() {
        val (entrance, mandate, officer) = firmEntrance()
        checklist(entrance, mandate, "2026-09-03", "\"READ_RISK_BOARD\",\"READ_FUND\"").andExpect(status().isOk)
            .andExpect(jsonPath("$.powers[0]").value("READ_RISK_BOARD")).andExpect(jsonPath("$.powers[1]").value("READ_FUND"))

        val staff = Asking(null, officer)
        val here = Resource.OfEntrance(entrance)
        assertThat(policy.decide(staff, Action.READ_RISK_BOARD, here, LocalDate.parse("2026-10-01")).allowed).isTrue()
        assertThat(policy.decide(staff, Action.READ_FUND, here, LocalDate.parse("2026-10-01")).allowed).isTrue()
        assertThat(policy.decide(staff, Action.READ_RISK_BOARD, here, LocalDate.parse("2026-09-02")).allowed).describedAs("before the checklist").isFalse()
        for (action in Action.entries - setOf(Action.READ_RISK_BOARD, Action.READ_FUND))
            assertThat(policy.decide(staff, action, here, LocalDate.parse("2026-10-01")).allowed).describedAs("$action is not on the checklist").isFalse()
        assertThat(policy.decide(staff, Action.READ_RISK_BOARD, Resource.OfEntrance(UUID.randomUUID()), LocalDate.parse("2026-10-01")).allowed).describedAs("another entrance").isFalse()
    }
}
