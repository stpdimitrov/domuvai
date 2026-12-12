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
import zues.app.registry.AssignTitle
import zues.app.registry.OwnershipService
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegisterParty
import zues.app.registry.RegisterUnit
import zues.app.registry.RegistryService
import zues.kernel.toSofiaDate
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * The records-of-processing register served through the real policy (PM-SEC-005): its controller reads every category with
 * its purposes, each waiting on counsel for its legal basis; an owner is refused. Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class ProcessingRegisterIT {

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
    fun `PM-SEC-005 the controller reads each data category with its purposes and no basis chosen, and an owner is refused`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 9", "А", "GA")).entranceId
        val (flat) = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000")))
        val owner = ownership.registerParty(RegisterParty(entrance, "Иван Петров")).also { logins.tie(realm, "login-owner", it) }
        ownership.assignTitle(entrance, flat, AssignTitle(owner, "OWN", validFrom = "2020-01-01"))
        val controller = ownership.registerParty(RegisterParty(entrance, "Петър Колев")).also { logins.tie(realm, "login-controller", it) }
        jdbc.update(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, ?, ?, ?, ?)",
            UUID.randomUUID(), entrance, "CTL", controller, today.minusMonths(1), today.plusMonths(11),
        )

        val path = "/api/compliance/entrances/$entrance/processing-register"
        mvc.perform(get(path).with(jwt().jwt { it.subject("login-controller").issuer(realm) }))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.rule").value("PM-SEC-005"))
            .andExpect(jsonPath("$.basisQuestion").value("#787"))
            .andExpect(jsonPath("$.entries[0].category").value("BOOK_ENTRIES"))
            .andExpect(jsonPath("$.entries[0].purposes[0].rules[0]").value("PM-BOOK-001"))
            .andExpect(jsonPath("$.entries[?(@.category == 'VOTES_AND_PROXIES')].purposes[*].rules[*]").value(org.hamcrest.Matchers.hasItem("PM-VOTE-014")))
            .andExpect(jsonPath("$.entries[*].purposes[*].legalBasis").value(org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.equalTo("PENDING_COUNSEL"))))
        mvc.perform(get(path).with(jwt().jwt { it.subject("login-owner").issuer(realm) }))
            .andExpect(status().isForbidden)
            .andExpect(jsonPath("$.rule").value("PM-SYS-006"))
    }
}
