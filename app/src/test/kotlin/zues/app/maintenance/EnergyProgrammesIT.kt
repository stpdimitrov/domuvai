package zues.app.maintenance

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
import zues.app.evidence.Documents
import zues.app.evidence.StoreDocument
import zues.app.identity_org.Logins
import zues.app.registry.OwnershipService
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegisterParty
import zues.app.registry.RegistryService
import zues.kernel.toSofiaDate
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Energy-efficiency renovation programmes against real PostgreSQL (MNT-09): an application is refused while the entrance
 * has no owners' association registered on its day, and accepted once one is; the audit, works and monitoring follow
 * only in order, each with its evidence, the works linking a work order; the controller reads, anyone else is refused;
 * nothing changed; another entrance's scope reads none of it. Docker-gated, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class EnergyProgrammesIT {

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
    @Autowired lateinit var documents: Documents
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var logins: Logins
    @Autowired lateinit var transactions: TransactionTemplate
    @MockitoBean lateinit var decisions: GaDecisions

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    private inner class Entrance(val id: UUID, val manager: String, val controller: String, val stranger: String, val doc: UUID)

    private fun entrance(): Entrance {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 11", "Б", "ASSOCIATION")).entranceId
        fun office(body: String, name: String): Pair<UUID, String> {
            val party = ownership.registerParty(RegisterParty(entrance, name))
            jdbc.update(
                "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref) VALUES (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), entrance, body, party, today.minusMonths(1), today.plusMonths(11), "Протокол ОС 1",
            )
            return party to "login-${UUID.randomUUID()}".also { logins.tie(realm, it, party) }
        }
        val (managerParty, manager) = office("BM", "Мария Иванова")
        val stranger = "login-${UUID.randomUUID()}".also { logins.tie(realm, it, ownership.registerParty(RegisterParty(entrance, "Иван Петров"))) }
        val doc = documents.store(StoreDocument(entrance, "entrance:$entrance", "CERTIFICATE", "application/pdf", "енергиен одит".toByteArray(), managerParty)).id
        return Entrance(entrance, manager, office("CTL", "Петър Колев").second, stranger, doc)
    }

    /** The association's agreement and its BULSTAT, as identity_org stores them — registered [registeredOn]. */
    private fun association(e: Entrance, registeredOn: LocalDate) {
        val agreement = UUID.randomUUID()
        jdbc.update(
            "INSERT INTO identity_org.association_agreement (id, entrance_id, name, seat, purpose, decision_order, agreed_on, founders_pct, threshold_pct, basis, basis_hash, law_version, engine_version, at) " +
                "VALUES (?, ?, 'Сдружение Шипка 11', 'София', 'обновяване', 'по устав', ?, 100, 67, '{}', 'x', 'v', 'v', now())",
            agreement, e.id, registeredOn.minusDays(10),
        )
        jdbc.update(
            "INSERT INTO identity_org.association_bulstat (id, entrance_id, agreement_id, code, registered_on, authority_ref, at) VALUES (?, ?, ?, '175074752', ?, 'АВ 1', now())",
            UUID.randomUUID(), e.id, agreement, registeredOn,
        )
    }

    private fun signed(login: String) = jwt().jwt { it.subject(login).issuer(realm) }

    private fun json(login: String, path: String, body: String) = mvc.perform(post(path).with(signed(login)).contentType(MediaType.APPLICATION_JSON).content(body))

    private fun apply(e: Entrance, login: String, on: LocalDate) = json(
        login, "/api/maintenance/entrances/${e.id}/energy-programmes",
        """{"programmeName":"Национален план за възстановяване","programmeRef":"BG-RRP-4.023","source":"EU","appliedOn":"$on","documentIds":["${e.doc}"]}""",
    )

    @Test
    fun `PM-MNT-012 programme workflow blocks at the association gate and tracks application, audit, works and monitoring`() {
        val e = entrance()
        val base = "/api/maintenance/entrances/${e.id}/energy-programmes"
        apply(e, e.manager, today.minusDays(5)).andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-MNT-012"))
        association(e, today.minusDays(3))
        apply(e, e.manager, today.minusDays(5)).andExpect(status().isConflict)   // registered after the day it was filed
        apply(e, e.controller, today.minusDays(2)).andExpect(status().isForbidden)
        val body = apply(e, e.manager, today.minusDays(2)).andExpect(status().isOk)
            .andExpect(jsonPath("$.stage").value("APPLICATION")).andExpect(jsonPath("$.applicant.bulstatCode").value("175074752"))
            .andExpect(jsonPath("$.basisHash").isNotEmpty).andExpect(jsonPath("$.engineVersion").isNotEmpty)
            .andReturn().response.contentAsString
        val id = body.substringAfter("\"programmeId\":\"").substringBefore('"')
        val stages = "$base/$id/stages"
        val order = json(e.manager, "/api/maintenance/entrances/${e.id}/work-orders", """{"description":"Саниране на фасадата","workClass":"NECESSARY"}""")
            .andReturn().response.contentAsString.substringAfter("\"workOrderId\":\"").substringBefore('"')
        json(e.manager, stages, """{"stage":"WORKS","on":"$today","documentIds":["${e.doc}"]}""").andExpect(status().isBadRequest)
        json(e.manager, stages, """{"stage":"AUDIT","on":"$today","documentIds":[]}""").andExpect(status().isBadRequest)
        json(e.manager, stages, """{"stage":"AUDIT","on":"$today","documentIds":["${e.doc}"],"workOrderIds":["$order"]}""").andExpect(status().isBadRequest)
        json(e.manager, stages, """{"stage":"AUDIT","on":"$today","documentIds":["${UUID.randomUUID()}"]}""").andExpect(status().isNotFound)
        json(e.manager, stages, """{"stage":"AUDIT","on":"${today.minusDays(3)}","documentIds":["${e.doc}"]}""").andExpect(status().isBadRequest)
        json(e.manager, stages, """{"stage":"AUDIT","on":"$today","documentIds":["${e.doc}"]}""").andExpect(status().isOk).andExpect(jsonPath("$.stage").value("AUDIT"))
        json(e.manager, stages, """{"stage":"WORKS","on":"$today","documentIds":["${e.doc}"],"workOrderIds":["${UUID.randomUUID()}"]}""").andExpect(status().isNotFound)
        json(e.manager, stages, """{"stage":"WORKS","on":"$today","documentIds":["${e.doc}"],"workOrderIds":["$order"]}""")
            .andExpect(status().isOk).andExpect(jsonPath("$.stages[2].workOrderIds[0]").value(order))
        json(e.manager, stages, """{"stage":"MONITORING","on":"$today","documentIds":["${e.doc}"]}""").andExpect(status().isOk).andExpect(jsonPath("$.stage").value("MONITORING"))
        json(e.manager, stages, """{"stage":"MONITORING","on":"$today","documentIds":["${e.doc}"]}""").andExpect(status().isBadRequest)
        mvc.perform(get(base).with(signed(e.controller))).andExpect(status().isOk).andExpect(jsonPath("$[0].stages.length()").value(4))
        mvc.perform(get(base).with(signed(e.stranger))).andExpect(status().isForbidden)
        EntranceScope.within(EntranceScope.System("test: programmes are kept")) {
            assertThatThrownBy { jdbc.update("UPDATE maintenance.energy_programme_stage SET on_day = on_day WHERE programme_id = ?::uuid", id) }.hasMessageContaining("append-only")
            assertThatThrownBy { jdbc.update("DELETE FROM maintenance.energy_programme WHERE id = ?::uuid", id) }.hasMessageContaining("append-only")
        }
        val other = entrance()
        fun seen(scope: EntranceScope, table: String): Long = EntranceScope.within(scope) {
            transactions.execute { jdbc.queryForObject("SELECT count(*) FROM maintenance.$table WHERE entrance_id = ?", Long::class.java, e.id) }!!
        }
        for (table in listOf("energy_programme", "energy_programme_stage")) {
            assertThat(seen(EntranceScope.of(e.id), table)).isPositive()
            assertThat(seen(EntranceScope.of(other.id), table)).isZero()
            assertThat(seen(EntranceScope.None, table)).isZero()
        }
    }
}
