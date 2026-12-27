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

/** The founding filing's read over HTTP against real PostgreSQL (PM-GOV-012). Docker-gated. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class FoundingFilingsIT {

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

    /** An entrance with an association agreed three days ago and its manager signed in as [login]. */
    private fun founded(login: String): Pair<UUID, UUID> {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Изгрев 12", "А", "ASSOCIATION")).entranceId
        val manager = ownership.registerParty(RegisterParty(entrance, "Мария Иванова"))
        jdbc.update(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, 'BM', ?, ?, ?)",
            UUID.randomUUID(), entrance, manager, today.minusMonths(1), today.plusMonths(11),
        )
        jdbc.update(
            "INSERT INTO identity_org.association_agreement (id, entrance_id, name, seat, purpose, decision_order, agreed_on, founders_pct, threshold_pct, " +
                "basis, basis_hash, law_version, engine_version, at) VALUES (?, ?, 'Сдружение', 'София', 'обновяване', 'с мнозинство', ?, 70, 67, '{}', 'h', 'l', 'e', now())",
            UUID.randomUUID(), entrance, today.minusDays(3),
        )
        logins.tie(realm, login, manager)
        return entrance to manager
    }

    @Test
    fun `PM-GOV-012 the recorded steps and the next step's due date are read back over HTTP, another entrance's not`() {
        val login = "manager-${UUID.randomUUID()}"
        val (entrance, manager) = founded(login)
        val (other, _) = founded("other-${UUID.randomUUID()}")
        val path = "/api/compliance/entrances/$entrance/founding-filings"

        mvc.perform(get(path).with(signedIn(login))).andExpect(status().isOk)
            .andExpect(jsonPath("$.steps.length()").value(0))
            .andExpect(jsonPath("$.nextStep").value("REGISTER_FILED"))
            .andExpect(jsonPath("$.nextDueOn").isNotEmpty)

        val document = UUID.randomUUID()
        jdbc.update(
            "INSERT INTO compliance.founding_filing (id, entrance_id, step, happened_on, document_id, recorded_by, recorded_at, basis, basis_hash, law_version, engine_version) " +
                "VALUES (?, ?, 'REGISTER_FILED', ?, ?, ?, now(), 'the basis', repeat('0', 64), 'l', 'e')",
            UUID.randomUUID(), entrance, today.minusDays(1), document, manager,
        )
        mvc.perform(get(path).with(signedIn(login))).andExpect(status().isOk)
            .andExpect(jsonPath("$.steps.length()").value(1))
            .andExpect(jsonPath("$.steps[0].happenedOn").value(today.minusDays(1).toString()))
            .andExpect(jsonPath("$.steps[0].documentId").value(document.toString()))
            .andExpect(jsonPath("$.steps[0].basis").value("the basis"))
            .andExpect(jsonPath("$.nextStep").value("CERTIFICATE_RECEIVED"))

        mvc.perform(get("/api/compliance/entrances/$other/founding-filings").with(signedIn(login))).andExpect(status().isForbidden)
    }
}
