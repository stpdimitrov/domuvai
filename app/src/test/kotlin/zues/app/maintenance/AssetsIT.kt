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
import zues.law.statutoryDeadline
import zues.law.statutoryMonthDeadline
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

    private fun inspect(e: Entrance, asset: String, on: LocalDate, due: LocalDate?, kind: String = "PERIODIC", inspector: String = "ИДТН") = json(
        e.manager, "/api/maintenance/entrances/${e.id}/assets/$asset/inspections",
        """{"inspectedOn":"$on","inspector":"$inspector","documentId":"${e.document}","outcome":"PASSED","kind":"$kind"${due?.let { ",\"nextDueOn\":\"$it\"" } ?: ""}}""",
    )

    @Test
    fun `PM-SEC-010 no calendar task names the inspector, neither as raised nor as met`() {
        val e = entrance()
        val base = "/api/maintenance/entrances/${e.id}/assets"
        val lift = json(e.manager, base, """{"type":"LIFT","description":"Асансьор"}""")
            .andReturn().response.contentAsString.substringAfter("\"assetId\":\"").substringBefore('"')
        val name = "инж. Стоянка Вълчанова"
        inspect(e, lift, today.minusDays(400), null, inspector = name).andExpect(status().isOk)
        inspect(e, lift, today.minusDays(30), null, inspector = name).andExpect(status().isOk)   // meets the first one's task
        val tasks = EntranceScope.within(EntranceScope.System("test: the calendar")) {
            jdbc.queryForList("SELECT t.basis, m.basis AS met FROM compliance.statutory_task t LEFT JOIN compliance.statutory_task_met m ON m.task_id = t.id WHERE t.entrance_id = ?", e.id)
        }
        assertThat(tasks.mapNotNull { it["met"] }).hasSize(2)   // the registration's task and the first inspection's
        tasks.forEach { task -> listOfNotNull(task["basis"], task["met"]).forEach { assertThat(it as String).doesNotContain("Вълчанова") } }
    }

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
        // without the certificate's next-due day the law's 12 months are read (CNS-04)
        inspect(e, lift, today.minusDays(400), null)
            .andExpect(status().isOk).andExpect(jsonPath("$.asset.inspections[0].nextDueOn").value(statutoryMonthDeadline("${today.minusDays(400)}", 12, "${today.minusDays(400)}")))
            .andExpect(jsonPath("$.compliant").value(false)).andExpect(jsonPath("$.lapses[0]").value("INSPECTION_LAPSED"))
            .andExpect(jsonPath("$.asset.inspections[0].taskState").value("OVERDUE")).andExpect(jsonPath("$.asset.inspections[0].owner").value("BM"))
        inspect(e, lift, today.minusDays(500), today).andExpect(status().isBadRequest)
        inspect(e, lift, today.minusDays(30), today.plusDays(335))
            .andExpect(status().isOk).andExpect(jsonPath("$.compliant").value(false)).andExpect(jsonPath("$.lapses[0]").value("NEVER_CHECKED"))
            .andExpect(jsonPath("$.asset.inspections[0].taskState").value("MET")).andExpect(jsonPath("$.asset.inspections[1].taskState").value("UPCOMING"))
        // Rule: PM-MNT-007 — a function check, with no maker's interval stated, is due 30 days on, or the working day after
        inspect(e, lift, today.minusDays(1), null, "CHECK")
            .andExpect(status().isOk).andExpect(jsonPath("$.compliant").value(true))
            .andExpect(jsonPath("$.asset.inspections[2].kind").value("CHECK")).andExpect(jsonPath("$.asset.inspections[2].nextDueOn").value(statutoryDeadline("${today.minusDays(1)}", 30, "${today.minusDays(1)}")))
        mvc.perform(get(base).with(signed(e.controller))).andExpect(status().isOk)
            .andExpect(jsonPath("$.assets[0].nextDueOn").value(today.plusDays(335).toString()))
        mvc.perform(get(base).with(signed(e.stranger))).andExpect(status().isForbidden)
        val tasks = EntranceScope.within(EntranceScope.System("test: the calendar")) {
            jdbc.queryForList("SELECT t.due_on, t.basis, t.basis_hash, t.law_version, t.engine_version, m.basis AS met FROM compliance.statutory_task t LEFT JOIN compliance.statutory_task_met m ON m.task_id = t.id WHERE t.entrance_id = ? AND t.rule_id = 'PM-MNT-007' ORDER BY t.due_on", e.id)
        }
        // Rule: PM-MNT-009 — the first inspection owed from registration (due today), met by the first one recorded
        assertThat(tasks).hasSize(4)
        val first = tasks.single { it["due_on"] == java.sql.Date.valueOf(today) && (it["basis"] as String).contains("first inspection") }
        assertThat(first["met"] as String).contains("inspection of ${today.minusDays(400)}")
        val periodic = tasks.filter { (it["basis"] as String).startsWith("next periodic") }
        assertThat(periodic[0]["met"] as String).contains("certificate ${e.document}")
        assertThat(periodic[1]["met"]).isNull()
        assertThat(tasks.single { (it["basis"] as String).startsWith("next routine check") }["met"]).isNull()
        // Rule: PM-MNT-007 — a lift that states the day it entered service owes its first inspection 24 months after it, not lapsed till then
        json(e.manager, base, """{"type":"LIFT","description":"Асансьор, вход Б","enteredServiceOn":"${today.minusMonths(1)}"}""")
            .andExpect(status().isOk).andExpect(jsonPath("$.lapses.length()").value(2))
            .andExpect(jsonPath("$.lapses[0]").value("NEVER_CHECKED")).andExpect(jsonPath("$.lapses[1]").value("NO_SERVICE_CONTRACT"))
            .andExpect(jsonPath("$.asset.enteredServiceOn").value(today.minusMonths(1).toString()))
        json(e.manager, base, """{"type":"LIFT","description":"Асансьор, вход В","enteredServiceOn":"${today.plusDays(1)}"}""").andExpect(status().isBadRequest)
        // Rule: PM-MNT-009 — a heating appliance is a type of its own
        json(e.manager, base, """{"type":"HEATING_APPLIANCE","description":"Конвектор, стълбище"}""").andExpect(status().isOk)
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

    @Test
    fun `PM-MNT-008 a fire-safety asset's signage, evacuation plan and escape routes are each recorded with evidence and become a task`() {
        val e = entrance()
        val base = "/api/maintenance/entrances/${e.id}/assets"
        json(e.manager, base, """{"type":"LIFT","description":"Асансьор","fireClass":"Ф1.3"}""").andExpect(status().isBadRequest)
        fun fire(body: String) = json(e.manager, base, body).andExpect(status().isOk).andReturn().response.contentAsString.substringAfter("\"assetId\":\"").substringBefore('"')
        val unstated = fire("""{"type":"FIRE_SAFETY","description":"Пожарогасители и евакуация"}""")
        val exempt = fire("""{"type":"FIRE_SAFETY","description":"Пожарогасители и евакуация","fireClass":"Ф1.3"}""")
        // no interval is held for an item: without the day its evidence states, refused
        inspect(e, unstated, today, null, "SIGNAGE").andExpect(status().isBadRequest)
        inspect(e, unstated, today, today.plusMonths(6), "SIGNAGE").andExpect(status().isOk)
            .andExpect(jsonPath("$.lapses").value(org.hamcrest.Matchers.hasItem("EVACUATION_PLAN_MISSING")))
            .andExpect(jsonPath("$.lapses").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasItem("SIGNAGE_NEVER_CHECKED"))))
        inspect(e, unstated, today, today.plusMonths(6), "EVACUATION_PLAN").andExpect(status().isOk)
        inspect(e, unstated, today, today.plusMonths(1), "ESCAPE_ROUTE").andExpect(status().isOk)
            .andExpect(jsonPath("$.lapses").value(org.hamcrest.Matchers.contains("NEVER_INSPECTED", "NEVER_CHECKED")))
        // a building of class Ф1.3 owes no evacuation plan: none is asked, and none is taken as an obligation
        inspect(e, exempt, today, today.plusMonths(6), "EVACUATION_PLAN").andExpect(status().isBadRequest)
        mvc.perform(get(base).with(signed(e.controller))).andExpect(status().isOk)
            .andExpect(jsonPath("$.assets[1].asset.fireClass").value("Ф1.3"))
            .andExpect(jsonPath("$.assets[1].lapses").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasItem("EVACUATION_PLAN_MISSING"))))
        val tasks = EntranceScope.within(EntranceScope.System("test: the calendar")) {
            jdbc.queryForList("SELECT basis FROM compliance.statutory_task WHERE entrance_id = ? AND rule_id = 'PM-MNT-008'", e.id).map { it["basis"] as String }
        }
        for (label in listOf("check of the evacuation signage", "review of the evacuation plan", "check that the escape routes are clear"))
            assertThat(tasks.single { it.startsWith("next $label") }).contains("certificate ${e.document}", "owed by the entrance's manager")
    }

    @Test
    fun `PM-MNT-010 an optional asset is registered only where the building profile states it, and a present one missing is listed`() {
        val e = entrance()
        val assets = "/api/maintenance/entrances/${e.id}/assets"
        val parking = """{"type":"PARKING","description":"Паркинг зад входа"}"""
        json(e.manager, assets, parking).andExpect(status().isBadRequest)
        json(e.manager, "$assets/profile", """{"playground":true,"parking":true}""").andExpect(status().isBadRequest)
        json(e.controller, "$assets/profile", """{"playground":true,"greenArea":false,"parking":true}""").andExpect(status().isForbidden)
        json(e.manager, "$assets/profile", """{"playground":true,"greenArea":false,"parking":true}""").andExpect(status().isOk)
            .andExpect(jsonPath("$.profile.parking").value(true)).andExpect(jsonPath("$.missingAssets.length()").value(2))
        json(e.manager, assets, """{"type":"GREEN_AREA","description":"Градина"}""").andExpect(status().isBadRequest)
        json(e.manager, assets, parking).andExpect(status().isOk)
        mvc.perform(get(assets).with(signed(e.controller))).andExpect(status().isOk)
            .andExpect(jsonPath("$.missingAssets.length()").value(1)).andExpect(jsonPath("$.missingAssets[0]").value("PLAYGROUND"))
        // the latest profile stands; an asset already registered stays on the register
        json(e.manager, "$assets/profile", """{"playground":false,"greenArea":false,"parking":false}""").andExpect(status().isOk)
            .andExpect(jsonPath("$.missingAssets.length()").value(0)).andExpect(jsonPath("$.assets.length()").value(1))
        json(e.manager, assets, parking).andExpect(status().isBadRequest)
        assertThatThrownBy {
            EntranceScope.within(EntranceScope.of(e.id)) { jdbc.update("UPDATE maintenance.feature_profile SET parking = true WHERE entrance_id = ?", e.id) }
        }.hasStackTraceContaining("permission denied")
    }

    @Test
    fun `PM-SEC-009 camera asset requires a decision reference, and the register holds none without its basis`() {
        val e = entrance()
        val assets = "/api/maintenance/entrances/${e.id}/assets"
        val lawful = "\"lawfulBasis\":\"чл. 6 ал. 1 б. е ОРЗД\",\"signageDocumentId\":\"${e.document}\""
        json(e.manager, assets, """{"type":"CAMERA","description":"Камера, фоайе",$lawful}""").andExpect(status().isBadRequest)
        // an id the assembly does not answer as passed enables nothing
        json(e.manager, assets, """{"type":"CAMERA","description":"Камера, фоайе",$lawful,"decisionId":"GA-unknown"}""")
            .andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-SEC-009"))
        // a surveillance basis is a camera's only
        json(e.manager, assets, """{"type":"OTHER","description":"Домофон","decisionId":"GA-unknown"}""").andExpect(status().isBadRequest)
        mvc.perform(get(assets).with(signed(e.manager))).andExpect(status().isOk).andExpect(jsonPath("$.assets.length()").value(0))
        // the database refuses a camera without its basis, and a basis on any other type
        fun insert(type: String, basis: String?) = EntranceScope.within(EntranceScope.of(e.id)) {
            jdbc.update("INSERT INTO maintenance.asset (id, entrance_id, asset_type, description, recorded_at, lawful_basis) VALUES (?, ?, ?, 'x', now(), ?)", UUID.randomUUID(), e.id, type, basis)
        }
        assertThatThrownBy { insert("CAMERA", null) }.hasStackTraceContaining("asset_camera_has_its_basis")
        assertThatThrownBy { insert("LIFT", "ОРЗД") }.hasStackTraceContaining("asset_camera_has_its_basis")
    }
}
