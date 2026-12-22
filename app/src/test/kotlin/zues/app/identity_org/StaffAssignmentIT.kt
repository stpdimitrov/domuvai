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
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Policy
import zues.app.policy.Role
import java.time.LocalDate
import java.util.UUID

private const val STAFF_REALM_IT = "https://id.example.test/realms/domuvai"

/**
 * A firm's staff assignment over HTTP on a real Postgres (ADR-002 amendment 2026-12-22): recorded and ended by the
 * administrator, kept as it was, on the record, isolated per entrance — and PMC_STAFF derived from it by the policy as
 * the application wires it. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.issuer-uri=$STAFF_REALM_IT", "domuvai.auth.audience=domuvai-api", "domuvai.auth.mode=", "domuvai.auth.admins=operator-staff", "domuvai.deployment.mode=PROFESSIONAL"])
@AutoConfigureMockMvc
class StaffAssignmentIT {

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

    private fun admin() = jwt().jwt { it.subject("operator-staff").issuer(STAFF_REALM_IT) }
    private fun stranger() = jwt().jwt { it.subject("not-an-operator").issuer(STAFF_REALM_IT) }

    private class Firm(val entrance: UUID, val firm: UUID, val mandate: UUID)

    /** An entrance whose firm's mandate runs 2026-01-01 … 2028-01-01. */
    private fun managed(): Firm {
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, 'ул. Портфейл 1')", it) }
        val entrance = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'А', 'GA')", it, condominium) }
        val firm = party(entrance, "Управител ООД")
        val mandate = UUID.randomUUID().also {
            jdbc.update(
                "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref, delegation_decision_id) VALUES (?, ?, 'PMC', ?, '2026-01-01', '2028-01-01', 'Протокол № 1', 'decision')",
                it, entrance, firm,
            )
        }
        return Firm(entrance, firm, mandate)
    }

    private fun party(entrance: UUID, name: String) = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.party (id, entrance_id, full_name) VALUES (?, ?, ?)", it, entrance, name) }

    private fun record(f: Firm, person: UUID, as_: org.springframework.test.web.servlet.request.RequestPostProcessor = admin()) = mvc.perform(
        post("/api/identity/entrances/${f.entrance}/staff-assignments").contentType(MediaType.APPLICATION_JSON)
            .content("""{"mandateId":"${f.mandate}","personId":"$person","validFrom":"2026-02-01","assignmentRef":"Заповед № 7"}""").with(as_),
    )

    private fun staffOf(person: UUID, entrance: UUID, on: String) = policy.rolesOf(Asking(null, person), entrance, LocalDate.parse(on))

    private fun acts(entrance: UUID, act: String) = EntranceScope.within(EntranceScope.System("test: the record")) {
        jdbc.queryForObject("SELECT count(*) FROM identity_org.staff_assignment_act WHERE entrance_id = ? AND act = ?", Long::class.java, entrance, act)!!
    }

    @Test
    fun `PM-PMC-007 an officer assigned to entrance A holds PMC_STAFF in A only, and A's scope reads none of B's assignments`() {
        val a = managed()
        val b = managed()
        val officer = party(a.entrance, "Мария Иванова")
        record(a, officer).andExpect(status().isOk)
        record(b, party(b.entrance, "Петър Петров")).andExpect(status().isOk)

        assertThat(staffOf(officer, a.entrance, "2026-06-01")).containsExactly(Held(Role.PMC_STAFF, a.entrance))
        assertThat(staffOf(officer, b.entrance, "2026-06-01")).isEmpty()
        assertThat(staffOf(officer, a.entrance, "2026-01-31")).describedAs("before the assignment").isEmpty()
        assertThat(staffOf(officer, a.entrance, "2028-01-01")).describedAs("the firm's contract over").isEmpty()

        EntranceScope.within(EntranceScope.of(a.entrance)) {
            assertThat(jdbc.queryForList("SELECT DISTINCT entrance_id FROM identity_org.staff_assignment", UUID::class.java)).containsExactly(a.entrance)
            assertThat(jdbc.queryForList("SELECT DISTINCT entrance_id FROM identity_org.staff_assignment_act", UUID::class.java)).containsExactly(a.entrance)
        }
        // the firm itself is never its own staff
        record(a, a.firm).andExpect(status().isBadRequest)
        // the administrator records, and reads no assignment: that is the manager's, the board's and the controller's
        mvc.perform(get("/api/identity/entrances/${a.entrance}/staff-assignments").with(admin())).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-PMC-007"))
    }

    @Test
    fun `PM-PMC-007 an ended assignment removes the role from the next day, and its end is recorded once`() {
        val f = managed()
        val officer = party(f.entrance, "Иван Георгиев")
        val id = record(f, officer).andExpect(status().isOk).andReturn().response.contentAsString.substringAfter("\"assignmentId\":\"").substringBefore('"')
        val end = { on: String -> mvc.perform(post("/api/identity/entrances/${f.entrance}/staff-assignments/$id/end").contentType(MediaType.APPLICATION_JSON).content("""{"on":"$on","reference":"Заповед № 9"}""").with(admin())) }
        end("2026-06-02").andExpect(status().isOk)
        assertThat(staffOf(officer, f.entrance, "2026-06-01")).containsExactly(Held(Role.PMC_STAFF, f.entrance))
        assertThat(staffOf(officer, f.entrance, "2026-06-02")).isEmpty()
        end("2026-06-03").andExpect(status().isConflict)
        assertThat(acts(f.entrance, "ENDED")).isEqualTo(1)
    }

    @Test
    fun `PM-SEC-004 an assignment and its record cannot be changed or removed, and a refused attempt is an entry that stays`() {
        val f = managed()
        val officer = party(f.entrance, "Елена Димова")
        record(f, officer, stranger()).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-PMC-007"))
        assertThat(acts(f.entrance, "RECORD_REFUSED")).isEqualTo(1)
        record(f, officer).andExpect(status().isOk)
        assertThat(acts(f.entrance, "RECORDED")).isEqualTo(1)
        EntranceScope.within(EntranceScope.System("test: tampering")) {
            assertThatThrownBy { jdbc.update("UPDATE identity_org.staff_assignment SET valid_from = '2026-01-15' WHERE entrance_id = ?", f.entrance) }.isInstanceOf(DataAccessException::class.java)
            assertThatThrownBy { jdbc.update("DELETE FROM identity_org.staff_assignment WHERE entrance_id = ?", f.entrance) }.isInstanceOf(DataAccessException::class.java)
            assertThatThrownBy { jdbc.update("UPDATE identity_org.staff_assignment_act SET act = 'ENDED' WHERE entrance_id = ?", f.entrance) }.isInstanceOf(DataAccessException::class.java)
            assertThatThrownBy { jdbc.update("DELETE FROM identity_org.staff_assignment_act WHERE entrance_id = ?", f.entrance) }.isInstanceOf(DataAccessException::class.java)
        }
        assertThat(acts(f.entrance, "RECORDED") + acts(f.entrance, "RECORD_REFUSED")).isEqualTo(2)
    }
}
