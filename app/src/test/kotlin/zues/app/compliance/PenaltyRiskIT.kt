package zues.app.compliance

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import zues.app.identity_org.Logins
import zues.app.registry.OwnershipService
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegisterParty
import zues.app.registry.RegistryService
import zues.kernel.toSofiaDate
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * The penalty risk register served from real PostgreSQL (PM-SYS-009): an overdue municipal filing reads as exposed under
 * чл. 55 and чл. 56, its range awaiting a value, for the controller; a login tied to no party is refused. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class PenaltyRiskIT {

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
    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var ownership: OwnershipService
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var logins: Logins

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    @Test
    fun `PM-SYS-009 the controller reads an overdue filing as exposed with its range awaiting a value, and a login tied to no party is refused`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 9", "Б", "GA")).entranceId
        ownership.registerParty(RegisterParty(entrance, "Петър Колев")).also {
            jdbc.update(
                "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), entrance, "CTL", it, today.minusMonths(1), today.plusMonths(11),
            )
            logins.tie(realm, "login-controller", it)
        }
        jdbc.update(
            "INSERT INTO compliance.statutory_task (id, entrance_id, rule_id, subject, due_on, basis, basis_hash, law_version, engine_version, raised_at) " +
                "VALUES (?, ?, ?, ?, ?, 'an overdue filing', 'h', '1.3', '0.12.0', ?)",
            UUID.randomUUID(), entrance, ComplianceSweep.REG_FILING, "it-filing", today.minusDays(10), Timestamp.from(Instant.now()),
        )

        mvc.perform(get("/api/compliance/entrances/$entrance/penalty-risks").with(jwt().jwt { it.subject("login-controller").issuer(realm) }))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.on").value(today.toString()))
            .andExpect(jsonPath("$.obligations[4].ruleId").value(ComplianceSweep.REG_FILING))
            .andExpect(jsonPath("$.obligations[4].overdue").value(true))
            .andExpect(jsonPath("$.obligations[4].exposure").value("AWAITING_VALUE"))
            .andExpect(jsonPath("$.obligations[4].provisions[0]").value("чл. 55 ЗУЕС"))
            .andExpect(jsonPath("$.obligations[4].note").value(PENALTY_VERIFY_NOTE))
            .andExpect(jsonPath("$.obligations[0].exposure").value("NOT_OVERDUE"))
        mvc.perform(get("/api/compliance/entrances/$entrance/penalty-risks").with(jwt().jwt { it.subject("login-stranger").issuer(realm) }))
            .andExpect(status().isForbidden)
    }
}
