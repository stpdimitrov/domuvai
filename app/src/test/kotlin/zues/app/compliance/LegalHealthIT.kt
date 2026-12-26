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
import zues.app.registry.DeclarationService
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
 * The legal health served from real PostgreSQL and every module's real answer (PM-SYS-008): after a sweep, an entrance
 * with a manager in term, no internal rules, no technical passport and no fund account reads "3 of 6 met" for its controller, and is refused to
 * an owner. Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class LegalHealthIT {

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
    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var ownership: OwnershipService
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var logins: Logins
    @Autowired lateinit var sweep: ComplianceSweep
    @Autowired lateinit var declarations: DeclarationService

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    private fun mandate(entrance: UUID, body: String, party: UUID) {
        jdbc.update(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, ?, ?, ?, ?)",
            UUID.randomUUID(), entrance, body, party, today.minusMonths(1), today.plusMonths(11),
        )
    }

    @Test
    fun `PM-SYS-008 the controller reads the entrance's legal health as one number with its six checks, and an owner is refused`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 7", "А", "GA")).entranceId
        val (flat) = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000")))
        val owner = ownership.registerParty(RegisterParty(entrance, "Иван Петров")).also { logins.tie(realm, "login-owner", it) }
        ownership.assignTitle(entrance, flat, AssignTitle(owner, "OWN", validFrom = "2020-01-01"))
        ownership.registerParty(RegisterParty(entrance, "Мария Иванова")).also { mandate(entrance, "BM", it) }
        ownership.registerParty(RegisterParty(entrance, "Петър Колев")).also { mandate(entrance, "CTL", it); logins.tie(realm, "login-controller", it) }
        declarations.file(entrance, flat, owner, "ACQUISITION")          // or the owner's declaration reads overdue (PM-BOOK-003)
        sweep.run()

        mvc.perform(get("/api/compliance/entrances/$entrance/health").with(jwt().jwt { it.subject("login-controller").issuer(realm) }))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.on").value(today.toString()))
            .andExpect(jsonPath("$.score").value("3 of 6 met"))
            .andExpect(jsonPath("$.catalogue.signOff").value("RELEASED_WITHOUT_SIGN_OFF"))   // PM-LAW-006
            .andExpect(jsonPath("$.checks[0].state").value("MET"))           // swept; nothing overdue
            .andExpect(jsonPath("$.checks[1].state").value("NOT_MET"))       // no internal rules
            .andExpect(jsonPath("$.checks[2].state").value("MET"))           // the manager in term
            .andExpect(jsonPath("$.checks[3].state").value("NOT_MET"))       // no passport recorded (PM-MNT-005)
            .andExpect(jsonPath("$.checks[4].state").value("NOT_MET"))       // no fund account (PM-FUND-001)
            .andExpect(jsonPath("$.checks[4].rule").value("PM-FUND-001"))
            .andExpect(jsonPath("$.unknown").value(0))
            .andExpect(jsonPath("$.checks[5].state").value("MET"))           // this year's assembly due by 31 December
        mvc.perform(get("/api/compliance/entrances/$entrance/health").with(jwt().jwt { it.subject("login-owner").issuer(realm) }))
            .andExpect(status().isForbidden)
    }
}
