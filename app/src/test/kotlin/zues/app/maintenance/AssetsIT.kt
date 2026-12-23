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
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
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
 * The asset register against real PostgreSQL (MNT-06): a lift, its service contract and inspections recorded by the
 * manager, each next-due day a compliance task with its basis, met by the next inspection; read by the controller,
 * refused to anyone else; nothing changed; another entrance's scope reads none of it. Docker-gated, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class AssetsIT {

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
        val document = documents.store(StoreDocument(entrance, "entrance:$entrance", "CERTIFICATE", "application/pdf", "удостоверение".toByteArray(), managerParty)).id
        return Entrance(entrance, manager, office("CTL", "Петър Колев").second, stranger, document)
    }

    private fun signed(login: String) = jwt().jwt { it.subject(login).issuer(realm) }

    private fun json(login: String, path: String, body: String) =
        mvc.perform(post(path).with(signed(login)).contentType(MediaType.APPLICATION_JSON).content(body))

    private fun inspect(e: Entrance, asset: String, on: LocalDate, due: LocalDate?) = json(
        e.manager, "/api/maintenance/entrances/${e.id}/assets/$asset/inspections",
        """{"inspectedOn":"$on","inspector":"ИДТН","documentId":"${e.document}","outcome":"PASSED"${due?.let { ",\"nextDueOn\":\"$it\"" } ?: ""}}""",
    )

    @Test
    fun `PM-MNT-006 each inspection's next obligation is a compliance calendar task, met by the next inspection`() {
        val e = entrance()
        val base = "/api/maintenance/entrances/${e.id}/assets"
        json(e.controller, base, """{"type":"LIFT","description":"Асансьор, вход А"}""").andExpect(status().isForbidden)
        val lift = json(e.manager, base, """{"type":"LIFT","description":"Асансьор, вход А"}""")
            .andExpect(status().isOk).andExpect(jsonPath("$.compliant").value(false))
            .andReturn().response.contentAsString.substringAfter("\"assetId\":\"").substringBefore('"')
        json(e.manager, "$base/$lift/contracts", """{"contractor":"Асансьор Сервиз ООД","validFrom":"${today.minusYears(2)}"}""").andExpect(status().isBadRequest)
        json(e.manager, "$base/$lift/contracts", """{"contractor":"Асансьор Сервиз ООД","licenceRef":"ДАМТН-123","validFrom":"${today.minusYears(2)}"}""").andExpect(status().isOk)
        // no statutory interval is held: without the certificate's next-due day the inspection is refused
        inspect(e, lift, today.minusDays(400), null).andExpect(status().isBadRequest)
        inspect(e, lift, today.minusDays(400), today.minusDays(35))
            .andExpect(status().isOk).andExpect(jsonPath("$.compliant").value(false)).andExpect(jsonPath("$.lapses[0]").value("INSPECTION_LAPSED"))
            .andExpect(jsonPath("$.asset.inspections[0].taskState").value("OVERDUE")).andExpect(jsonPath("$.asset.inspections[0].owner").value("BM"))
        inspect(e, lift, today.minusDays(500), today).andExpect(status().isBadRequest)
        inspect(e, lift, today.minusDays(30), today.plusDays(335))
            .andExpect(status().isOk).andExpect(jsonPath("$.compliant").value(true))
            .andExpect(jsonPath("$.asset.inspections[0].taskState").value("MET")).andExpect(jsonPath("$.asset.inspections[1].taskState").value("UPCOMING"))
        mvc.perform(get(base).with(signed(e.controller))).andExpect(status().isOk)
            .andExpect(jsonPath("$.assets[0].nextDueOn").value(today.plusDays(335).toString()))
        mvc.perform(get(base).with(signed(e.stranger))).andExpect(status().isForbidden)
        val tasks = EntranceScope.within(EntranceScope.System("test: the calendar")) {
            jdbc.queryForList("SELECT t.due_on, t.basis, t.basis_hash, t.law_version, t.engine_version, m.basis AS met FROM compliance.statutory_task t LEFT JOIN compliance.statutory_task_met m ON m.task_id = t.id WHERE t.entrance_id = ? AND t.rule_id = 'PM-MNT-007' ORDER BY t.due_on", e.id)
        }
        // Rule: PM-MNT-009 — the first inspection owed from registration (due today), met by the first one recorded
        assertThat(tasks).hasSize(3)
        val first = tasks.single { it["due_on"] == java.sql.Date.valueOf(today) && (it["basis"] as String).contains("first inspection") }
        assertThat(first["met"] as String).contains("inspection of ${today.minusDays(400)}")
        val periodic = tasks - first
        assertThat(periodic[0]["met"] as String).contains("certificate ${e.document}")
        assertThat(periodic[1]["met"]).isNull()
        for (t in tasks) {
            val basis = t["basis"] as String
            assertThat(basis).contains("owed by the entrance's manager")
            assertThat(t["basis_hash"]).isEqualTo(MessageDigest.getInstance("SHA-256").digest(basis.toByteArray()).joinToString("") { "%02x".format(it) })
            assertThat(t["law_version"]).isEqualTo(CATALOGUE_VERSION)
            assertThat(t["engine_version"]).isEqualTo(ENGINE_VERSION)
        }
        EntranceScope.within(EntranceScope.System("test: the register is kept")) {
            assertThatThrownBy { jdbc.update("UPDATE maintenance.asset SET description = 'x' WHERE id = ?::uuid", lift) }.hasMessageContaining("append-only")
            assertThatThrownBy { jdbc.update("DELETE FROM maintenance.asset_inspection WHERE asset_id = ?::uuid", lift) }.hasMessageContaining("append-only")
        }
        val other = entrance()
        fun seen(scope: EntranceScope, table: String): Long = EntranceScope.within(scope) {
            transactions.execute { jdbc.queryForObject("SELECT count(*) FROM maintenance.$table WHERE entrance_id = ?", Long::class.java, e.id) }!!
        }
        for (table in listOf("asset", "asset_contract", "asset_inspection")) {
            assertThat(seen(EntranceScope.of(e.id), table)).isPositive()
            assertThat(seen(EntranceScope.of(other.id), table)).isZero()
            assertThat(seen(EntranceScope.None, table)).isZero()
        }
    }
}
