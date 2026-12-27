package zues.app.compliance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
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
import java.util.UUID

private const val RISK_REALM_IT = "https://id.example.test/realms/domuvai"

/**
 * The risk board on a real Postgres, PMC_STAFF derived as the application wires it (PM-PMC-011, PM-PMC-007): an officer
 * assigned to two of three entrances a firm manages sees those two only, the one with an overdue filing first; the
 * manager of an entrance, and anyone unassigned, is refused. Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.issuer-uri=$RISK_REALM_IT", "domuvai.auth.audience=domuvai-api", "domuvai.auth.mode=", "domuvai.auth.admins=operator-risk", "domuvai.deployment.mode=PROFESSIONAL"])
@AutoConfigureMockMvc
class RiskBoardIT {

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
    @Autowired lateinit var board: RiskBoardReading

    private fun admin() = jwt().jwt { it.subject("operator-risk").issuer(RISK_REALM_IT) }

    private class Firm(val entrance: UUID, val mandate: UUID)

    private fun entrance(): UUID {
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, 'ул. Риск 1')", it) }
        return UUID.randomUUID().also { jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'А', 'GA')", it, condominium) }
    }

    /** An entrance a firm manages 2026-01-01 … 2028-01-01. */
    private fun managed(firm: UUID, entrance: UUID = entrance()): Firm {
        val mandate = UUID.randomUUID().also {
            jdbc.update(
                "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref, delegation_decision_id) VALUES (?, ?, 'PMC', ?, '2026-01-01', '2028-01-01', 'Протокол № 1', 'decision')",
                it, entrance, firm,
            )
        }
        return Firm(entrance, mandate)
    }

    private fun party(entrance: UUID, name: String) = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.party (id, entrance_id, full_name) VALUES (?, ?, ?)", it, entrance, name) }

    private fun assign(f: Firm, person: UUID) = mvc.perform(
        post("/api/identity/entrances/${f.entrance}/staff-assignments").contentType(MediaType.APPLICATION_JSON)
            .content("""{"mandateId":"${f.mandate}","personId":"$person","validFrom":"2026-02-01","assignmentRef":"Заповед № 9"}""").with(admin()),
    ).andExpect(status().isOk)

    private fun overdueTask(entrance: UUID) = EntranceScope.within(EntranceScope.System("test: an overdue filing")) {
        jdbc.update(
            "INSERT INTO compliance.statutory_task (id, entrance_id, rule_id, subject, due_on, basis, basis_hash, law_version, engine_version, raised_at) " +
                "VALUES (?, ?, 'PM-MNT-005', 'passport', '2026-03-01', '{}', 'h', '1.9', '0.38.0', now())",
            UUID.randomUUID(), entrance,
        )
    }

    @Test
    fun `PM-PMC-011 an assigned officer sees only their entrances, the one with an overdue filing first`() {
        val first = entrance()
        val firm = party(first, "Управител ООД")
        val quiet = managed(firm, first)
        val late = managed(firm)
        val notMine = managed(firm)
        val officer = party(quiet.entrance, "Мария Иванова")
        assign(quiet, officer)
        assign(late, officer)
        assign(notMine, party(notMine.entrance, "Петър Петров"))
        overdueTask(late.entrance)

        val rows = board.of(Asking(null, officer)).rows
        assertThat(rows.map { it.entranceId }).containsExactly(late.entrance, quiet.entrance)
        assertThat(rows.first().overdueFilings.count).isEqualTo(1)
        assertThat(rows.first().overdueFilings.lawVersions).containsExactly("1.9")
        assertThat(rows.map { it.fundFloor.state }).containsOnly(FloorState.NOT_CHECKED)   // no tariff version in force to check
        assertThat(rows.map { it.arrears.overdueMinor }).containsOnly(0L)

        // the firm itself holds no role, nor does someone else's officer here
        assertThatThrownBy { board.of(Asking(null, firm)) }.isInstanceOf(RiskBoardForbidden::class.java)
        mvc.perform(get("/api/compliance/risk-board").with(admin())).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-PMC-011"))
    }
}
