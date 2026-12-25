package zues.app.compliance

import org.assertj.core.api.Assertions.assertThat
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
import zues.app.SharedPostgres
import zues.app.identity_org.Logins
import zues.app.registry.OwnershipService
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegisterParty
import zues.app.registry.RegistryService
import zues.kernel.toSofiaDate
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** The compliance calendar's owners, evidence and portfolio read, over HTTP against real PostgreSQL. Docker-gated. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class ObligationsIT {

    companion object {
        @JvmStatic
        val postgres = SharedPostgres.database()

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,intake,app,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
        }
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var ownership: OwnershipService
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var logins: Logins

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))
    private fun signedIn(login: String) = jwt().jwt { it.subject(login).issuer(realm) }

    /** An entrance with its manager signed in as [login] and one task overdue by a day. */
    private fun managed(login: String): Pair<UUID, UUID> {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 9", "Б", "GA")).entranceId
        val manager = ownership.registerParty(RegisterParty(entrance, "Мария Иванова"))
        jdbc.update(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, 'BM', ?, ?, ?)",
            UUID.randomUUID(), entrance, manager, today.minusMonths(1), today.plusMonths(11),
        )
        logins.tie(realm, login, manager)
        val task = UUID.randomUUID()
        jdbc.update(
            "INSERT INTO compliance.statutory_task (id, entrance_id, rule_id, subject, due_on, basis, basis_hash, law_version, engine_version, raised_at) " +
                "VALUES (?, ?, 'PM-GA-001', '2026', ?, 'x', repeat('0', 64), 'x', 'x', now())",
            task, entrance, today.minusDays(1),
        )
        return entrance to task
    }

    @Test
    fun `PM-MNT-006 overdue obligations across the caller's entrances only, each with its owner, reassigned append-only`() {
        val login = "manager-${UUID.randomUUID()}"
        val (mine, task) = managed(login)
        val (other, otherTask) = managed("other-${UUID.randomUUID()}")

        mvc.perform(get("/api/compliance/obligations/overdue").with(signedIn(login)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].entranceId").value(mine.toString()))
            .andExpect(jsonPath("$[0].owner").value("BM"))
        mvc.perform(get("/api/compliance/entrances/$other/obligations").with(signedIn(login))).andExpect(status().isForbidden)

        mvc.perform(
            post("/api/compliance/entrances/$mine/obligations/$task/records").with(signedIn(login))
                .contentType(MediaType.APPLICATION_JSON).content("""{"owner":"CSH"}"""),
        ).andExpect(status().isCreated).andExpect(jsonPath("$.owner").value("CSH"))
        mvc.perform(
            post("/api/compliance/entrances/$mine/obligations/$task/records").with(signedIn(login))
                .contentType(MediaType.APPLICATION_JSON).content("""{"documentId":"${UUID.randomUUID()}"}"""),
        ).andExpect(status().isBadRequest)
        mvc.perform(
            post("/api/compliance/entrances/$mine/obligations/$otherTask/records").with(signedIn(login))
                .contentType(MediaType.APPLICATION_JSON).content("""{"owner":"CSH"}"""),
        ).andExpect(status().isNotFound)
        assertThat(jdbc.update("UPDATE compliance.obligation_record SET owner_role = 'BM' WHERE task_id = ?", task)).isZero()
    }
}
