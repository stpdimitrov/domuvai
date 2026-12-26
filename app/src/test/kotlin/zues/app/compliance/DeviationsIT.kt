package zues.app.compliance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationEventPublisher
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.SharedPostgres
import zues.app.identity_org.Logins
import zues.app.registry.AssignTitle
import zues.app.registry.OwnershipService
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegisterParty
import zues.app.registry.RegisterUnit
import zues.app.registry.RegistryService
import zues.kernel.PreconditionOutcome
import zues.kernel.toSofiaDate
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * A deviation published by an acting module, kept by compliance against real PostgreSQL (PM-SYS-006): delivered after
 * the publisher commits, kept once however often delivered, listed for the controller, refused to an owner, and never
 * edited, deleted or emptied (PM-SEC-004). Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class DeviationsIT {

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
    @Autowired lateinit var events: ApplicationEventPublisher
    @Autowired lateinit var transactions: TransactionTemplate

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    private fun mandate(entrance: UUID, body: String, party: UUID) {
        jdbc.update(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, ?, ?, ?, ?)",
            UUID.randomUUID(), entrance, body, party, today.minusMonths(1), today.plusMonths(11),
        )
    }

    private fun kept(id: UUID): Int {
        repeat(200) {   // delivered after the publisher's commit, possibly on another thread
            val n = jdbc.queryForObject("SELECT count(*) FROM compliance.precondition_deviation WHERE id = ?", Int::class.java, id)!!
            if (n > 0) return n
            Thread.sleep(50)
        }
        return 0
    }

    @Test
    fun `PM-SYS-006 PM-SEC-004 a published deviation is kept once with its act, listed for the controller, and never edited, deleted or emptied`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 5", "А", "GA")).entranceId
        val (flat) = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000")))
        val owner = ownership.registerParty(RegisterParty(entrance, "Иван Петров")).also { logins.tie(realm, "login-owner", it) }
        ownership.assignTitle(entrance, flat, AssignTitle(owner, "OWN", validFrom = "2020-01-01"))
        val manager = ownership.registerParty(RegisterParty(entrance, "Мария Иванова")).also { mandate(entrance, "BM", it) }
        ownership.registerParty(RegisterParty(entrance, "Петър Колев")).also { mandate(entrance, "CTL", it); logins.tie(realm, "login-controller", it) }

        val at = Instant.now().truncatedTo(ChronoUnit.MICROS)
        val taken = DeviationTaken(
            UUID.randomUUID(), entrance, "assembly", "convene", UUID.randomUUID(),
            PreconditionOutcome.Deviation(PaperworkPrecondition.LATE_UPLOAD.code, "the minutes went up a day late", manager.toString(), at),
        )
        repeat(2) { transactions.executeWithoutResult { events.publishEvent(taken) } }   // delivered twice: kept once
        assertThat(kept(taken.deviationId)).isEqualTo(1)

        mvc.perform(get("/api/compliance/entrances/$entrance/deviations").with(jwt().jwt { it.subject("login-controller").issuer(realm) }))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].act").value("convene"))
            .andExpect(jsonPath("$[0].actId").value(taken.actId.toString()))
            .andExpect(jsonPath("$[0].precondition").value("late-upload"))
            .andExpect(jsonPath("$[0].reason").value("the minutes went up a day late"))
            .andExpect(jsonPath("$[0].basis").value(taken.basis))
            .andExpect(jsonPath("$[0].basisHash").value(taken.basisHash))
            .andExpect(jsonPath("$[0].lawVersion").value(taken.lawVersion))
            .andExpect(jsonPath("$[0].engineVersion").value(taken.engineVersion))
            .andExpect(jsonPath("$[0].recordedBy").value(manager.toString()))
        mvc.perform(get("/api/compliance/entrances/$entrance/deviations").with(jwt().jwt { it.subject("login-owner").issuer(realm) }))
            .andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SYS-006"))

        assertThat(jdbc.update("UPDATE compliance.precondition_deviation SET reason = 'друго' WHERE id = ?", taken.deviationId)).isZero()
        assertThat(jdbc.update("DELETE FROM compliance.precondition_deviation WHERE id = ?", taken.deviationId)).isZero()
        assertThat(jdbc.queryForObject("SELECT reason FROM compliance.precondition_deviation WHERE id = ?", String::class.java, taken.deviationId))
            .isEqualTo("the minutes went up a day late")
        assertThatThrownBy { jdbc.execute("TRUNCATE compliance.precondition_deviation") }.hasMessageContaining("not emptied")
    }
}
