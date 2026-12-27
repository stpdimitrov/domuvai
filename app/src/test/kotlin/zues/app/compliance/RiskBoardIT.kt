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
import zues.app.identity_org.Deployment
import zues.app.identity_org.MandateStanding
import zues.app.money.ArrearsService
import zues.app.money.FundFloors
import zues.app.money.TariffVersions
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Role
import zues.app.policy.RoleSource
import zues.app.registry.RegistryService
import zues.app.registry.Units
import java.time.Clock
import java.util.UUID

private const val RISK_REALM_IT = "https://id.example.test/realms/domuvai"

/**
 * The risk board on a real Postgres, PMC_STAFF derived as the application wires it (PM-PMC-011, PM-PMC-007): with the
 * board delegated, an officer assigned to two of three entrances a firm manages sees those two only, the one with an
 * overdue filing first, each with its own debt; undelegated, and for anyone unassigned, it is refused. Docker-gated — skips locally, runs in CI.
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
    @Autowired lateinit var policy: Policy
    @Autowired lateinit var sweep: ComplianceSweep
    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var mandates: MandateStanding
    @Autowired lateinit var tariffs: TariffVersions
    @Autowired lateinit var floors: FundFloors
    @Autowired lateinit var units: Units
    @Autowired lateinit var arrears: ArrearsService
    @Autowired lateinit var deployment: Deployment
    @Autowired lateinit var clock: Clock

    /**
     * The board as it reads once a firm's checklist delegates it and the law marks it delegable — which the law's own
     * list does not yet (PM-PMC-017): the application's roles, PMC_STAFF given the one power, every module's real read.
     */
    private fun delegatedBoard(): RiskBoardReading {
        val delegated = RoleSource { who, entrance, day ->
            policy.rolesOf(who, entrance, day).mapTo(mutableSetOf()) { if (it.role == Role.PMC_STAFF) it.copy(powers = it.powers + Action.READ_RISK_BOARD.name) else it }
        }
        return RiskBoardReading(sweep, registry, mandates, tariffs, floors, units, arrears, deployment, Policy(listOf(delegated)), clock)
    }

    /** A unit owing [minor] since 2026-06-01 — a receivable leg and its income leg, one journal. */
    private fun owing(entrance: UUID, minor: Long) = EntranceScope.within(EntranceScope.System("test: a debt")) {
        val unit = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.unit (id, entrance_id, designation, unit_type, ideal_parts_pct) VALUES (?, ?, 'ап. 1', 'APARTMENT', 100)", it, entrance) }
        val journal = UUID.randomUUID()
        jdbc.update(
            "INSERT INTO money.posting (id, entrance_id, journal_id, account, unit_id, amount_minor, value_date, acting_user_issuer, acting_user_id) VALUES " +
                "(?, ?, ?, 'RECEIVABLE', ?, ?, '2026-06-01', 'https://id.example.test', 'fixture'), (?, ?, ?, 'INCOME:MAINTENANCE', NULL, ?, '2026-06-01', 'https://id.example.test', 'fixture')",
            UUID.randomUUID(), entrance, journal, unit, minor, UUID.randomUUID(), entrance, journal, -minor,
        )
    }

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

        owing(late.entrance, 5_000)
        owing(notMine.entrance, 7_000)

        // the law delegates nothing yet (PM-PMC-017): as wired, the assigned officer is refused until a checklist can delegate the board
        assertThatThrownBy { board.of(Asking(null, officer)) }.isInstanceOf(RiskBoardForbidden::class.java)

        val rows = delegatedBoard().of(Asking(null, officer)).rows
        assertThat(rows.map { it.entranceId }).containsExactly(late.entrance, quiet.entrance)
        assertThat(rows.map { it.entranceId }).doesNotContain(notMine.entrance)
        assertThat(rows.first().overdueFilings!!.count).isEqualTo(1)
        assertThat(rows.first().overdueFilings!!.lawVersions).containsExactly("1.9")
        assertThat(rows.map { it.fundFloor!!.state }).containsOnly(FloorState.NOT_CHECKED)   // no tariff version in force to check
        assertThat(rows.map { it.arrears!!.dueMinor }).describedAs("each entrance its own debt; the unassigned one's never read").containsExactly(5_000L, 0L)
        assertThat(rows.flatMap { it.unknown }).isEmpty()

        // the firm itself holds no role, nor does someone else's officer here
        assertThatThrownBy { delegatedBoard().of(Asking(null, firm)) }.isInstanceOf(RiskBoardForbidden::class.java)
        mvc.perform(get("/api/compliance/risk-board").with(admin())).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-PMC-011"))
    }
}
