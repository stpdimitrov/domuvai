package zues.app.maintenance

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.SharedPostgres
import zues.app.assembly.GaDecisions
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
 * The owners' narrow read of the repair plan and the open works against real PostgreSQL (MNT-OWNREAD, #1156): an owner
 * reads the plan in force and each open work's description, class, state and day, nothing more; an owner of another
 * entrance is refused; the full work-order and plan reads stay refused to owners. The assembly's port is stubbed.
 * Docker-gated, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class PlanSummariesIT {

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
    @MockitoBean lateinit var decisions: GaDecisions

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))
    private val mapper = ObjectMapper()

    private class Entrance(val id: UUID, val owner: String, val manager: String, val stranger: String)

    private fun entrance(): Entrance {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 15", "Б", "GA")).entranceId
        val (flat) = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000")))
        fun login(name: String): Pair<UUID, String> {
            val party = ownership.registerParty(RegisterParty(entrance, name))
            return party to "login-${UUID.randomUUID()}".also { logins.tie(realm, it, party) }
        }
        val owner = login("Иван Петров").also { ownership.assignTitle(entrance, flat, AssignTitle(it.first, "OWN", validFrom = "2020-01-01")) }.second
        val manager = login("Мария Иванова").also {
            jdbc.update(
                "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref) VALUES (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), entrance, "BM", it.first, today.minusMonths(1), today.plusMonths(11), "Протокол ОС 1",
            )
        }.second
        return Entrance(entrance, owner, manager, login("Анна Тодорова").second)
    }

    private fun signed(login: String) = jwt().jwt { it.subject(login).issuer(realm) }
    private fun json(login: String, path: String, body: String) = mvc.perform(post(path).with(signed(login)).contentType(MediaType.APPLICATION_JSON).content(body))

    @Test
    fun `PM-ORG-012 an owner reads the plan in force and the open works, with no field outside the narrow view`() {
        val e = entrance()
        val summary = "/api/maintenance/entrances/${e.id}/plan-summary"
        mvc.perform(get(summary).with(signed(e.owner))).andExpect(status().isOk)
            .andExpect(jsonPath("$.plan").doesNotExist()).andExpect(jsonPath("$.openWorks.length()").value(0))
        whenever(decisions.passed(e.id, "GA-plan")).thenReturn(true)
        json(
            e.manager, "/api/maintenance/entrances/${e.id}/repair-plans",
            """{"decisionId":"GA-plan","adoptedOn":"${today.minusDays(30)}","fromYear":${today.year},"toYear":${today.year + 1},
               "items":[{"commonPart":"Покрив","works":"REPAIR","worksClass":"NECESSARY","plannedYear":${today.year},"estimateMinor":2000000}]}""",
        ).andExpect(status().isOk)
        json(e.manager, "/api/maintenance/entrances/${e.id}/work-orders", """{"description":"Течове в покрива","workClass":"URGENT"}""").andExpect(status().isOk)
        val body = mvc.perform(get(summary).with(signed(e.owner))).andExpect(status().isOk)
            .andExpect(jsonPath("$.plan.version").value(1)).andExpect(jsonPath("$.plan.decisionId").value("GA-plan"))
            .andExpect(jsonPath("$.plan.items[0].commonPart").value("Покрив")).andExpect(jsonPath("$.plan.items[0].worksClass").value("NECESSARY"))
            .andExpect(jsonPath("$.openWorks[0].description").value("Течове в покрива")).andExpect(jsonPath("$.openWorks[0].workClass").value("URGENT"))
            .andExpect(jsonPath("$.openWorks[0].status").value("RAISED")).andExpect(jsonPath("$.openWorks[0].raisedOn").value(today.toString()))
            .andReturn().response.getContentAsString(Charsets.UTF_8)
        val tree = mapper.readTree(body)
        assertThat(tree.fieldNames().asSequence().toList()).containsExactlyInAnyOrder("entranceId", "on", "plan", "openWorks")
        assertThat(tree["plan"].fieldNames().asSequence().toList()).containsExactlyInAnyOrder("version", "decisionId", "adoptedOn", "fromYear", "toYear", "items")
        assertThat(tree["plan"]["items"][0].fieldNames().asSequence().toList()).containsExactlyInAnyOrder("commonPart", "works", "worksClass", "plannedYear", "estimateMinor")
        assertThat(tree["openWorks"][0].fieldNames().asSequence().toList()).containsExactlyInAnyOrder("description", "workClass", "status", "raisedOn")
    }

    @Test
    fun `PM-SEC-001 an owner of another entrance is refused, and the full work-order read stays refused to owners`() {
        val e = entrance()
        val other = entrance()
        mvc.perform(get("/api/maintenance/entrances/${e.id}/plan-summary").with(signed(other.owner)))
            .andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-ORG-012"))
        mvc.perform(get("/api/maintenance/entrances/${e.id}/plan-summary").with(signed(e.stranger))).andExpect(status().isForbidden)
        mvc.perform(get("/api/maintenance/entrances/${e.id}/work-orders").with(signed(e.owner))).andExpect(status().isForbidden)
        mvc.perform(get("/api/maintenance/entrances/${e.id}/repair-plans").with(signed(e.owner))).andExpect(status().isForbidden)
    }
}
