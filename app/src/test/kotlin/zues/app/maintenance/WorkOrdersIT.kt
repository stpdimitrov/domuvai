package zues.app.maintenance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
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
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.assembly.GaDecisions
import zues.app.assembly.StandingAuthorisation
import zues.app.identity_org.Logins
import zues.app.registry.OwnershipService
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegisterParty
import zues.app.registry.RegistryService
import zues.kernel.toSofiaDate
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Work orders against real PostgreSQL (MNT-01): raised by the manager in a class, read by the controller, refused to
 * anyone else; a necessary order voted down is escalated; nothing is changed or removed; another entrance's scope reads
 * none of them. The assembly's port is stubbed — what it answers is the assembly's own tests'. Docker-gated, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class WorkOrdersIT {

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
    @Autowired lateinit var transactions: TransactionTemplate
    @MockitoBean lateinit var decisions: GaDecisions

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    private inner class Entrance(val id: UUID, val manager: String, val controller: String, val stranger: String)

    private fun entrance(): Entrance {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 9", "А", "GA")).entranceId
        fun office(body: String, name: String): String {
            val party = ownership.registerParty(RegisterParty(entrance, name))
            jdbc.update(
                "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref) VALUES (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), entrance, body, party, today.minusMonths(1), today.plusMonths(11), "Протокол ОС 1",
            )
            return "login-${UUID.randomUUID()}".also { logins.tie(realm, it, party) }
        }
        val stranger = "login-${UUID.randomUUID()}".also { logins.tie(realm, it, ownership.registerParty(RegisterParty(entrance, "Иван Петров"))) }
        return Entrance(entrance, office("BM", "Мария Иванова"), office("CTL", "Петър Колев"), stranger)
    }

    private fun signed(login: String) = jwt().jwt { it.subject(login).issuer(realm) }

    private fun raise(e: Entrance, body: String) = mvc.perform(
        post("/api/maintenance/entrances/${e.id}/work-orders").with(signed(e.manager)).contentType(MediaType.APPLICATION_JSON).content(body),
    )

    private fun orderId(e: Entrance, workClass: String): String =
        raise(e, """{"description":"Покривът тече над ап. 12","workClass":"$workClass"}""")
            .andExpect(status().isOk).andExpect(jsonPath("$.status").value("RAISED")).andExpect(jsonPath("$.route.workClass").value(workClass))
            .andReturn().response.contentAsString.substringAfter("\"workOrderId\":\"").substringBefore('"')

    @Test
    fun `PM-MNT-001 a work order is raised only in a class, by the manager, read by the controller and refused to anyone else`() {
        val e = entrance()
        raise(e, """{"description":"Смяна на осветлението"}""").andExpect(status().isBadRequest)
        orderId(e, "USEFUL")
        mvc.perform(get("/api/maintenance/entrances/${e.id}/work-orders").with(signed(e.controller)))
            .andExpect(status().isOk).andExpect(jsonPath("$[0].workClass").value("USEFUL"))
            .andExpect(jsonPath("$[0].route.majority.itemType").value("USEFUL_EXPENSE")).andExpect(jsonPath("$[0].route.majority.denominator").value("TOTAL"))
        mvc.perform(get("/api/maintenance/entrances/${e.id}/work-orders").with(signed(e.stranger))).andExpect(status().isForbidden)
        mvc.perform(get("/api/maintenance/entrances/${e.id}/work-orders")).andExpect(status().isForbidden)
        mvc.perform(post("/api/maintenance/entrances/${e.id}/work-orders").with(signed(e.controller)).contentType(MediaType.APPLICATION_JSON)
            .content("""{"description":"x","workClass":"NECESSARY"}""")).andExpect(status().isForbidden)
    }

    @Test
    fun `PM-MNT-002 a necessary order the assembly voted against is escalated, kept, and never closed by an edit`() {
        val e = entrance()
        val id = orderId(e, "NECESSARY")
        whenever(decisions.passed(e.id, "GA-against")).thenReturn(false)
        mvc.perform(post("/api/maintenance/entrances/${e.id}/work-orders/$id/assembly-decision").with(signed(e.manager)).contentType(MediaType.APPLICATION_JSON)
            .content("""{"decisionId":"GA-against"}"""))
            .andExpect(status().isOk).andExpect(jsonPath("$.status").value("ESCALATED"))
            .andExpect(jsonPath("$.history[1].rule").value("PM-MNT-002")).andExpect(jsonPath("$.history[1].decisionId").value("GA-against"))
        EntranceScope.within(EntranceScope.System("test: an edit is refused")) {
            assertThatThrownBy { jdbc.update("UPDATE maintenance.work_order_entry SET status = 'APPROVED' WHERE work_order_id = ?::uuid", id) }.hasMessageContaining("append-only")
            assertThatThrownBy { jdbc.update("DELETE FROM maintenance.work_order WHERE id = ?::uuid", id) }.hasMessageContaining("append-only")
        }
    }

    private fun take(e: Entrance, id: String, decisionId: String) = mvc.perform(
        post("/api/maintenance/entrances/${e.id}/work-orders/$id/urgent-take").with(signed(e.manager)).contentType(MediaType.APPLICATION_JSON)
            .content("""{"decisionId":"$decisionId"}"""),
    )

    private fun convene(e: Entrance): String = mvc.perform(
        post("/api/assembly/entrances/${e.id}/assemblies").with(signed(e.manager)).contentType(MediaType.APPLICATION_JSON).content(
            """{"convenedAs":"BM","scheduledAt":"${Instant.now().plus(60, ChronoUnit.DAYS)}","place":"фоайето на вх. А","mode":"IN_PERSON","urgent":false}""",
        ),
    ).andExpect(status().isCreated).andReturn().response.contentAsString.substringAfter("\"id\":\"").substringBefore('"')

    private fun agenda(e: Entrance, assemblyId: String) =
        mvc.perform(get("/api/assembly/entrances/${e.id}/assemblies/$assemblyId").with(signed(e.manager))).andExpect(status().isOk)

    @Test
    fun `PM-MNT-003 urgent works without a standing authorisation in force are refused, and nothing waits for the assembly`() {
        val e = entrance()
        val id = orderId(e, "URGENT")
        whenever(decisions.standingAuthorisations(e.id, today)).thenReturn(emptyList())
        take(e, id, "GA-lapsed").andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-MNT-003"))
        // a class the assembly decides is never taken by the manager, authorised or not
        whenever(decisions.standingAuthorisations(e.id, today)).thenReturn(listOf(StandingAuthorisation(500_00, null, "GA-standing", today.minusDays(30))))
        take(e, orderId(e, "USEFUL"), "GA-standing").andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-MNT-003"))
        mvc.perform(post("/api/maintenance/entrances/${e.id}/work-orders/$id/urgent-take").with(signed(e.controller)).contentType(MediaType.APPLICATION_JSON)
            .content("""{"decisionId":"GA-standing"}""")).andExpect(status().isForbidden)
        mvc.perform(get("/api/maintenance/entrances/${e.id}/work-orders").with(signed(e.manager)))
            .andExpect(jsonPath("$[0].status").value("RAISED")).andExpect(jsonPath("$[0].ratification").doesNotExist())
        val waiting = EntranceScope.within(EntranceScope.System("test: nothing pending")) {
            jdbc.queryForObject("SELECT count(*) FROM assembly.pending_agenda_item WHERE entrance_id = ?", Long::class.java, e.id)
        }
        assertThat(waiting).isZero()
    }

    @Test
    fun `PM-MNT-003 emergency work order auto-creates a ratification agenda item, carried onto the next assembly's agenda`() {
        val e = entrance()
        val id = orderId(e, "URGENT")
        whenever(decisions.standingAuthorisations(e.id, today)).thenReturn(listOf(StandingAuthorisation(500_00, null, "GA-standing", today.minusDays(30))))
        take(e, id, "GA-standing")
            .andExpect(status().isOk).andExpect(jsonPath("$.status").value("TAKEN"))
            .andExpect(jsonPath("$.history[1].rule").value("PM-MNT-003")).andExpect(jsonPath("$.history[1].decisionId").value("GA-standing"))
            .andExpect(jsonPath("$.history[1].fundedFrom").value("REPAIR_FUND")).andExpect(jsonPath("$.history[1].actedBy").isNotEmpty)
            .andExpect(jsonPath("$.ratification.rule").value("PM-MNT-003")).andExpect(jsonPath("$.ratification.agendaItemId").doesNotExist())
        take(e, id, "GA-standing").andExpect(status().isConflict)   // taken once
        // no assembly was convened: the item waits, and the next one convened carries it as its agenda's first item
        val assemblyId = convene(e)
        agenda(e, assemblyId).andExpect(jsonPath("$.agenda[0].text").value(org.hamcrest.Matchers.containsString("Покривът тече над ап. 12")))
            .andExpect(jsonPath("$.agenda[0].itemType").value("GENERAL"))
        mvc.perform(get("/api/maintenance/entrances/${e.id}/work-orders").with(signed(e.controller)))
            .andExpect(jsonPath("$[0].ratification.assemblyId").value(assemblyId))
        // an assembly already a draft gets the next one at once, and the ratification approves the taken order
        val second = orderId(e, "URGENT")
        take(e, second, "GA-standing").andExpect(jsonPath("$.ratification.assemblyId").value(assemblyId))
        agenda(e, assemblyId).andExpect(jsonPath("$.agenda.length()").value(2))
        whenever(decisions.passed(e.id, "GA-ratified")).thenReturn(true)
        whenever(decisions.itemType(e.id, "GA-ratified")).thenReturn("GENERAL")
        mvc.perform(post("/api/maintenance/entrances/${e.id}/work-orders/$id/assembly-decision").with(signed(e.manager)).contentType(MediaType.APPLICATION_JSON)
            .content("""{"decisionId":"GA-ratified"}""")).andExpect(jsonPath("$.status").value("APPROVED")).andExpect(jsonPath("$.history[2].rule").value("PM-MNT-003"))
        EntranceScope.within(EntranceScope.System("test: a pending item is kept")) {
            assertThatThrownBy { jdbc.update("DELETE FROM assembly.pending_agenda_item WHERE entrance_id = ?", e.id) }.hasMessageContaining("append-only")
        }
    }

    @Test
    fun `PM-PMC-007 every maintenance table is under a forced policy, and another entrance's scope reads none of its rows`() {
        val a = entrance()
        orderId(a, "LUXURY")
        val b = entrance()
        val forced = jdbc.queryForList(
            "SELECT relname::text FROM pg_class WHERE relnamespace = 'maintenance'::regnamespace AND relkind = 'r' AND NOT (relrowsecurity AND relforcerowsecurity)", String::class.java,
        )
        assertThat(forced).isEmpty()
        fun seen(scope: EntranceScope, table: String): Long = EntranceScope.within(scope) {
            transactions.execute { jdbc.queryForObject("SELECT count(*) FROM maintenance.$table WHERE entrance_id = ?", Long::class.java, a.id) }!!
        }
        for (table in listOf("work_order", "work_order_entry")) {
            assertThat(seen(EntranceScope.of(a.id), table)).isEqualTo(1)
            assertThat(seen(EntranceScope.of(b.id), table)).isZero()
            assertThat(seen(EntranceScope.None, table)).isZero()
        }
    }
}
