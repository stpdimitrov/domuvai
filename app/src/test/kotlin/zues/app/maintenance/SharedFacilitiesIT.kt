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
 * Shared facilities against real PostgreSQL (MNT-12, ADR-004): a playground in the custodian's asset register becomes a
 * shared facility; a repair agreement between separate condominiums is refused on a separate basis and stored on the
 * joint meeting's; the participant reads it through the grant, logged as a disclosure; shares not summing to 100 are
 * refused by the database; a third entrance sees nothing. Docker-gated, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class SharedFacilitiesIT {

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

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    private inner class Entrance(val id: UUID, val manager: String, val controller: String)

    private fun entrance(name: String): Entrance {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 9", name, "GA")).entranceId
        fun office(body: String, person: String): String {
            val party = ownership.registerParty(RegisterParty(entrance, person))
            jdbc.update(
                "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref) VALUES (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), entrance, body, party, today.minusMonths(1), today.plusMonths(11), "Протокол ОС 1",
            )
            return "login-${UUID.randomUUID()}".also { logins.tie(realm, it, party) }
        }
        return Entrance(entrance, office("BM", "Мария Иванова"), office("CTL", "Петър Колев"))
    }

    private fun signed(login: String) = jwt().jwt { it.subject(login).issuer(realm) }

    private fun json(login: String, path: String, body: String) = mvc.perform(post(path).with(signed(login)).contentType(MediaType.APPLICATION_JSON).content(body))

    private fun id(body: String, field: String) = body.substringAfter("\"$field\":\"").substringBefore('"')

    @Test
    fun `PM-MNT-010 a playground is registered where present and held as the custodian's shared facility`() {
        val a = entrance("А")
        json(a.manager, "/api/maintenance/entrances/${a.id}/assets/profile", """{"playground":true,"greenArea":false,"parking":false}""").andExpect(status().isOk)
        val asset = json(a.manager, "/api/maintenance/entrances/${a.id}/assets", """{"type":"PLAYGROUND","description":"Детска площадка в двора"}""")
            .andExpect(status().isOk).andExpect(jsonPath("$.asset.type").value("PLAYGROUND")).andExpect(jsonPath("$.lapses[0]").value("NEVER_INSPECTED"))
            .andReturn().response.contentAsString.let { id(it, "assetId") }
        val base = "/api/maintenance/entrances/${a.id}/shared-facilities"
        json(a.controller, base, """{"assetId":"$asset","name":"Площадка"}""").andExpect(status().isForbidden)
        json(a.manager, base, """{"assetId":"${UUID.randomUUID()}","name":"Площадка"}""").andExpect(status().isNotFound)
        json(a.manager, base, """{"assetId":"$asset","name":"Обща детска площадка"}""")
            .andExpect(status().isOk).andExpect(jsonPath("$.assetType").value("PLAYGROUND")).andExpect(jsonPath("$.custodianEntranceId").value(a.id.toString()))
    }

    @Test
    fun `PM-ORG-010 a shared repair is decided by the joint meeting and read by the participant through the grant`() {
        val a = entrance("А")
        val b = entrance("Б")
        val c = entrance("В")
        val asset = json(a.manager, "/api/maintenance/entrances/${a.id}/assets", """{"type":"BOILER","description":"Обща котелна"}""")
            .andReturn().response.contentAsString.let { id(it, "assetId") }
        val base = "/api/maintenance/entrances/${a.id}/shared-facilities"
        val facility = json(a.manager, base, """{"assetId":"$asset","name":"Котелна, входове А и Б"}""").andReturn().response.contentAsString.let { id(it, "facilityId") }
        val agreements = "$base/$facility/agreements"
        fun reps(vararg votes: String) = votes.joinToString(",", "[", "]") { """{"name":"Представител","present":true,"vote":"$it"}""" }
        fun body(basis: String, aReps: String, bReps: String, held: String = "\"$today\"") =
            """{"purpose":"SHARED_PART_REPAIR","separateCondominiums":true,"basis":"$basis","meetingHeldOn":$held,"participants":[
               {"entranceId":"${a.id}","sharePct":"60.0000","decisionId":"ОС-А-7","representatives":$aReps},
               {"entranceId":"${b.id}","sharePct":"40.0000","decisionId":"ОС-Б-3","representatives":$bReps}]}"""
        json(a.manager, agreements, body("SEPARATE", "[]", "[]", "null")).andExpect(status().isBadRequest)
        json(a.manager, agreements, body("JOINT_MEETING", reps("FOR", "FOR"), reps("FOR"))).andExpect(status().isBadRequest)
        json(a.manager, agreements, body("JOINT_MEETING", reps("FOR", "FOR"), reps("AGAINST", "AGAINST"))).andExpect(status().isBadRequest)
        json(a.manager, agreements, body("JOINT_MEETING", reps("FOR", "FOR"), reps("FOR", "AGAINST")))
            .andExpect(status().isOk).andExpect(jsonPath("$.agreements[0].basis").value("JOINT_MEETING"))
            .andExpect(jsonPath("$.agreements[0].majority").value(org.hamcrest.Matchers.containsString("3 of 4 for")))
            .andExpect(jsonPath("$.agreements[0].participants[1].bindingEffect").value(VOTED_AGAINST_UNCONFIRMED))
            .andExpect(jsonPath("$.agreements[0].ruleId").value("PM-ORG-010"))
        // the participant's manager and controller read it through the grant; each read is a disclosure in the custodian's scope
        mvc.perform(get("/api/maintenance/entrances/${b.id}/shared-facilities").with(signed(b.controller))).andExpect(status().isOk)
            .andExpect(jsonPath("$.custodianOf.length()").value(0)).andExpect(jsonPath("$.participatesIn[0].facilityId").value(facility))
            .andExpect(jsonPath("$.participatesIn[0].agreements[0].participants[1].representatives.length()").value(2))
        mvc.perform(get("/api/maintenance/entrances/${c.id}/shared-facilities").with(signed(c.manager))).andExpect(status().isOk)
            .andExpect(jsonPath("$.participatesIn.length()").value(0))
        mvc.perform(get("/api/maintenance/entrances/${b.id}/shared-facilities").with(signed(c.manager))).andExpect(status().isForbidden)
        EntranceScope.within(EntranceScope.of(a.id)) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM maintenance.shared_facility_disclosure WHERE to_entrance_id = ?", Long::class.java, b.id)).isEqualTo(1L)
        }
        EntranceScope.within(EntranceScope.System("test: shared facilities are kept and sum to 100")) {
            assertThatThrownBy { jdbc.update("UPDATE maintenance.share_participant SET share_pct = 50") }.hasMessageContaining("append-only")
            assertThatThrownBy {
                transactions.execute {
                    val x = UUID.randomUUID()
                    jdbc.update("INSERT INTO maintenance.share_agreement (id, facility_id, entrance_id, purpose, separate_condominiums, basis_kind, rule_id, basis, basis_hash, law_version, engine_version, recorded_at) VALUES (?, ?::uuid, ?, 'OTHER', false, 'SEPARATE', 'PM-ORG-010', 'b', repeat('0', 64), 'l', 'e', now())", x, facility, a.id)
                    jdbc.update("INSERT INTO maintenance.share_participant (agreement_id, entrance_id, participant_entrance_id, share_pct, decision_id) VALUES (?, ?, ?, 60, 'd'), (?, ?, ?, 30, 'd')", x, a.id, a.id, x, a.id, b.id)
                }
            }.hasStackTraceContaining("not 100")
            assertThatThrownBy {
                jdbc.update("INSERT INTO maintenance.share_agreement (id, facility_id, entrance_id, purpose, separate_condominiums, basis_kind, rule_id, basis, basis_hash, law_version, engine_version, recorded_at) VALUES (?, ?::uuid, ?, 'SHARED_PART_REPAIR', true, 'SEPARATE', 'PM-ORG-010', 'b', repeat('0', 64), 'l', 'e', now())", UUID.randomUUID(), facility, a.id)
            }.hasMessageContaining("share_agreement_repair_by_joint_meeting")
        }
        fun seen(scope: EntranceScope, table: String): Long = EntranceScope.within(scope) {
            transactions.execute { jdbc.queryForObject("SELECT count(*) FROM maintenance.$table WHERE entrance_id = ?", Long::class.java, a.id) }!!
        }
        for (table in listOf("shared_facility", "share_agreement", "share_participant", "joint_meeting_representative", "shared_facility_disclosure")) {
            assertThat(seen(EntranceScope.of(a.id), table)).isPositive()
            assertThat(seen(EntranceScope.of(b.id), table)).isZero()
        }
    }
}
