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
import zues.app.evidence.Documents
import zues.app.evidence.StoreDocument
import zues.app.identity_org.Logins
import zues.app.registry.OwnershipService
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegisterParty
import zues.app.registry.RegistryService
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Technical passports against real PostgreSQL (MNT-04): recorded by the manager under a passed assembly decision, each
 * measure a compliance task with its basis; read by the controller, refused to anyone else; nothing changed; another
 * entrance's scope reads none of it. The assembly's port is stubbed. Docker-gated, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class TechnicalPassportsIT {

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

    private inner class Entrance(val id: UUID, val manager: String, val controller: String, val stranger: String, val document: UUID)

    private fun entrance(): Entrance {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 9", "А", "GA")).entranceId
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
        val document = documents.store(StoreDocument(entrance, "entrance:$entrance", "CERTIFICATE", "application/pdf", "технически паспорт".toByteArray(), managerParty)).id
        return Entrance(entrance, manager, office("CTL", "Петър Колев").second, stranger, document)
    }

    private fun signed(login: String) = jwt().jwt { it.subject(login).issuer(realm) }

    private fun record(e: Entrance, login: String, decisionId: String, document: UUID = e.document) = mvc.perform(
        post("/api/maintenance/entrances/${e.id}/technical-passports").with(signed(login)).contentType(MediaType.APPLICATION_JSON).content(
            """{"decisionId":"$decisionId","issuedOn":"${today.minusDays(40)}","issuer":"инж. Тодорова","documentId":"$document","validUntil":"${today.plusYears(5)}",
               "measures":[{"description":"Укрепване на козирката над входа","dueOn":"${today.minusDays(1)}","fundEstimateMinor":1250000},
                           {"description":"Подмяна на водосточните тръби","dueOn":"${today.plusMonths(6)}","fundEstimateMinor":340000}]}""",
        ),
    )

    @Test
    fun `PM-MNT-005 each passport measure becomes a scheduled compliance task with a fund estimate`() {
        val e = entrance()
        mvc.perform(get("/api/maintenance/entrances/${e.id}/technical-passports").with(signed(e.controller)))
            .andExpect(status().isOk).andExpect(jsonPath("$.status").value("NONE"))
        whenever(decisions.passed(e.id, "GA-against")).thenReturn(false)
        record(e, e.manager, "GA-against").andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-MNT-005"))
        whenever(decisions.passed(e.id, "GA-passport")).thenReturn(true)
        record(e, e.controller, "GA-passport").andExpect(status().isForbidden)
        record(e, e.manager, "GA-passport", UUID.randomUUID()).andExpect(status().isNotFound)
        val passportId = record(e, e.manager, "GA-passport")
            .andExpect(status().isOk).andExpect(jsonPath("$.measures[0].fundEstimateMinor").value(1250000))
            .andExpect(jsonPath("$.measures[0].taskState").value("OVERDUE")).andExpect(jsonPath("$.measures[1].taskState").value("UPCOMING"))
            .andReturn().response.contentAsString.substringAfter("\"passportId\":\"").substringBefore('"')
        mvc.perform(get("/api/maintenance/entrances/${e.id}/technical-passports").with(signed(e.controller)))
            .andExpect(status().isOk).andExpect(jsonPath("$.status").value("VALID")).andExpect(jsonPath("$.current").value(passportId))
            .andExpect(jsonPath("$.passports[0].measures.length()").value(2))
        mvc.perform(get("/api/maintenance/entrances/${e.id}/technical-passports").with(signed(e.stranger))).andExpect(status().isForbidden)
        val tasks = EntranceScope.within(EntranceScope.System("test: the calendar")) {
            jdbc.queryForList("SELECT subject, due_on, basis, basis_hash, law_version, engine_version FROM compliance.statutory_task WHERE entrance_id = ? AND rule_id = 'PM-MNT-005' ORDER BY subject", e.id)
        }
        assertThat(tasks).hasSize(2)
        assertThat(tasks.map { it["subject"] }).containsExactly("$passportId/1", "$passportId/2")
        assertThat(tasks[1]["due_on"].toString()).isEqualTo(today.plusMonths(6).toString())
        for (t in tasks) {
            val basis = t["basis"] as String
            assertThat(basis).contains("EUR minor units", "GA-passport")
            assertThat(t["basis_hash"]).isEqualTo(MessageDigest.getInstance("SHA-256").digest(basis.toByteArray()).joinToString("") { "%02x".format(it) })
            assertThat(t["law_version"]).isEqualTo(CATALOGUE_VERSION)
            assertThat(t["engine_version"]).isEqualTo(ENGINE_VERSION)
        }
        EntranceScope.within(EntranceScope.System("test: a passport is kept")) {
            assertThatThrownBy { jdbc.update("UPDATE maintenance.technical_passport SET valid_until = NULL WHERE id = ?::uuid", passportId) }.hasMessageContaining("append-only")
            assertThatThrownBy { jdbc.update("DELETE FROM maintenance.passport_measure WHERE passport_id = ?::uuid", passportId) }.hasMessageContaining("append-only")
        }
        val other = entrance()
        fun seen(scope: EntranceScope, table: String): Long = EntranceScope.within(scope) {
            transactions.execute { jdbc.queryForObject("SELECT count(*) FROM maintenance.$table WHERE entrance_id = ?", Long::class.java, e.id) }!!
        }
        for (table in listOf("technical_passport", "passport_measure")) {
            assertThat(seen(EntranceScope.of(e.id), table)).isPositive()
            assertThat(seen(EntranceScope.of(other.id), table)).isZero()
            assertThat(seen(EntranceScope.None, table)).isZero()
        }
    }

    @Test
    fun `PM-SYS-008 PM-MNT-005 legal health reads the recorded passport on the legal today, and its overdue measure only as a filing`() {
        val e = entrance()
        fun health() = mvc.perform(get("/api/compliance/entrances/${e.id}/health").with(signed(e.controller))).andExpect(status().isOk)
        health().andExpect(jsonPath("$.checks[3].state").value("NOT_MET")).andExpect(jsonPath("$.checks[3].reason").value("няма технически паспорт към $today"))
        whenever(decisions.passed(e.id, "GA-passport")).thenReturn(true)
        record(e, e.manager, "GA-passport").andExpect(status().isOk)
        health().andExpect(jsonPath("$.on").value(today.toString()))
            .andExpect(jsonPath("$.checks[3].state").value("MET"))
            .andExpect(jsonPath("$.checks[3].reason").value("техническият паспорт е валиден до ${today.plusYears(5)}"))
    }
}
