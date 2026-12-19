package zues.app.compliance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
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
 * The municipal filing packet served from real PostgreSQL and every module's real answer (PM-REG-003): after a sweep raises
 * the filing of a manager's election, its controller reads the packet with each element present or named missing, and an
 * owner is refused. Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class FilingPacketIT {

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
    @Autowired lateinit var sweep: ComplianceSweep

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    private fun mandate(entrance: UUID, body: String, party: UUID, protocol: String? = null) {
        jdbc.update(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref) VALUES (?, ?, ?, ?, ?, ?, ?)",
            UUID.randomUUID(), entrance, body, party, today.minusMonths(1), today.plusMonths(11), protocol,
        )
    }

    @Autowired lateinit var filings: MunicipalFilings

    @Test
    fun `PM-REG-003 the controller reads the packet of an open filing, each element present or named missing, and an owner is refused`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 7", "А", "GA")).entranceId
        val (flat) = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000")))
        val owner = ownership.registerParty(RegisterParty(entrance, "Иван Петров")).also { logins.tie(realm, "login-owner", it) }
        ownership.assignTitle(entrance, flat, AssignTitle(owner, "OWN", validFrom = "2020-01-01"))
        val manager = ownership.registerParty(RegisterParty(entrance, "Мария Иванова")).also { mandate(entrance, "BM", it, "Протокол ОС 1") }
        jdbc.update("UPDATE registry.party SET contact = '{\"phone\": \"+359 888 000 000\"}'::jsonb WHERE id = ?", manager)
        ownership.registerParty(RegisterParty(entrance, "Петър Колев")).also { mandate(entrance, "CTL", it); logins.tie(realm, "login-controller", it) }
        sweep.run()
        val task = filings.of(entrance, today).single().task.id
        val packet = "/api/compliance/entrances/$entrance/filings/$task/packet"

        mvc.perform(get(packet).with(jwt().jwt { it.subject("login-controller").issuer(realm) }))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.legalDate").value(today.minusMonths(1).toString()))
            .andExpect(jsonPath("$.complete").value(false))
            .andExpect(jsonPath("$.items[0].element").value("BUILDING_IDENTIFIER"))
            .andExpect(jsonPath("$.items[0].present").value(true))
            .andExpect(jsonPath("$.condominium.address").value("ул. Шипка 7"))
            .andExpect(jsonPath("$.form.managementForm").value("GA"))
            .andExpect(jsonPath("$.form.executive").value("MANAGER"))
            .andExpect(jsonPath("$.items[1].present").value(true))
            .andExpect(jsonPath("$.members[0].name").value("Мария Иванова"))
            .andExpect(jsonPath("$.members[0].phone").value("+359 888 000 000"))
            .andExpect(jsonPath("$.items[2].present").value(true))
            .andExpect(jsonPath("$.items[3].present").value(false))               // no tariff in force
            .andExpect(jsonPath("$.items[4].present").value(false))             // named by the mandates, no copy attached
            .andExpect(jsonPath("$.protocolSource").value("MANDATES"))
            .andExpect(jsonPath("$.protocolRefs[0]").value("Протокол ОС 1"))
            .andExpect(jsonPath("$.items[4].notCheckable").isNotEmpty)
        mvc.perform(get(packet).with(jwt().jwt { it.subject("login-owner").issuer(realm) }))
            .andExpect(status().isForbidden)
        val entered = "SELECT count(*) FROM compliance.filing_contact_read WHERE task_id = ? AND party_id = ? AND rule_id = 'PM-GOV-008' AND login_subject = 'login-controller'"
        assertThat(jdbc.queryForObject(entered, Long::class.java, task, manager)).isEqualTo(1)   // the refused owner read none
        mvc.perform(get("/api/compliance/entrances/$entrance/filings/${UUID.randomUUID()}/packet").with(jwt().jwt { it.subject("login-controller").issuer(realm) }))
            .andExpect(status().isNotFound)
    }

    @Test
    fun `PM-REG-001 the controller lists the entrance's filing tasks with their stored due day, and an owner is refused`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 11", "В", "GA")).entranceId
        val (flat) = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000")))
        val owner = ownership.registerParty(RegisterParty(entrance, "Иван Петров")).also { logins.tie(realm, "login-owner-l", it) }
        ownership.assignTitle(entrance, flat, AssignTitle(owner, "OWN", validFrom = "2020-01-01"))
        ownership.registerParty(RegisterParty(entrance, "Мария Иванова")).also { mandate(entrance, "BM", it) }
        ownership.registerParty(RegisterParty(entrance, "Петър Колев")).also { mandate(entrance, "CTL", it); logins.tie(realm, "login-controller-l", it) }
        sweep.run()
        val task = filings.of(entrance, today).single().task
        val list = "/api/compliance/entrances/$entrance/filings"

        mvc.perform(get(list).with(jwt().jwt { it.subject("login-controller-l").issuer(realm) }))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].taskId").value(task.id.toString()))
            .andExpect(jsonPath("$[0].kind").value("FIRST_FILING"))
            .andExpect(jsonPath("$[0].dueOn").value(task.dueOn.toString()))
            .andExpect(jsonPath("$[0].packetComplete").value(false))
        mvc.perform(get(list).with(jwt().jwt { it.subject("login-owner-l").issuer(realm) }))
            .andExpect(status().isForbidden)
    }

    @Test
    fun `PM-SEC-004 an entry of a member's contacts read cannot be changed, deleted or emptied by any role`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 9", "Б", "GA")).entranceId
        val member = ownership.registerParty(RegisterParty(entrance, "Мария Иванова")).also { mandate(entrance, "BM", it) }
        sweep.run()
        val task = filings.of(entrance, today).single().task.id
        jdbc.update(
            "INSERT INTO compliance.filing_contact_read (id, entrance_id, task_id, party_id, rule_id) VALUES (?, ?, ?, ?, 'OPEN')",
            UUID.randomUUID(), entrance, task, member,
        )
        jdbc.update("UPDATE compliance.filing_contact_read SET rule_id = 'PM-SYS-006' WHERE task_id = ?", task)
        jdbc.update("DELETE FROM compliance.filing_contact_read WHERE task_id = ?", task)
        assertThat(jdbc.queryForObject("SELECT rule_id FROM compliance.filing_contact_read WHERE task_id = ?", String::class.java, task)).isEqualTo("OPEN")
        assertThatThrownBy { jdbc.execute("TRUNCATE compliance.filing_contact_read") }.hasMessageContaining("not emptied")
    }
}
