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
import zues.app.evidence.BreachRecord
import zues.app.evidence.Documents
import zues.app.evidence.PhotoMetadata
import zues.app.evidence.StoreDocument
import zues.app.identity_org.Logins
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
 * The violation register against real PostgreSQL (MNT-08): the manager records a seizure of common parts with its photos;
 * it cites the internal rules in force on the day it was seen; it is confirmed only by a constative protocol, then
 * remedied, and nothing after; the controller reads, anyone else is refused; nothing changed; another entrance's scope
 * reads none of it. Docker-gated, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class ViolationsIT {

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

    private inner class Entrance(val id: UUID, val manager: String, val controller: String, val stranger: String, val flat: UUID, val photo: UUID, val notPhoto: UUID, val protocol: UUID, val rulesV2: UUID)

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
        val (flat) = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000")))
        val (managerParty, manager) = office("BM", "Мария Иванова")
        val stranger = "login-${UUID.randomUUID()}".also { logins.tie(realm, it, ownership.registerParty(RegisterParty(entrance, "Иван Петров"))) }
        val rules = "INSERT INTO identity_org.house_rules_version (id, entrance_id, number, text, text_sha256, protocol_ref, adopted_on, in_force_from, recorded_at) VALUES (?, ?, ?, ?, encode(sha256(convert_to(?, 'UTF8')), 'hex'), 'Протокол ОС 1', ?, ?, now())"
        val rulesV2 = UUID.randomUUID()
        jdbc.update(rules, UUID.randomUUID(), entrance, 1, "правилник 1", "правилник 1", today.minusYears(2), today.minusYears(2))
        jdbc.update(rules, rulesV2, entrance, 2, "правилник 2", "правилник 2", today.minusDays(30), today.minusDays(20))
        val ref = "entrance:$entrance"
        val photo = documents.store(StoreDocument(entrance, ref, "CERTIFICATE", "image/jpeg", "снимка".toByteArray(), managerParty, photoMetadata = PhotoMetadata(Instant.now(), null))).id
        val notPhoto = documents.store(StoreDocument(entrance, ref, "CERTIFICATE", "application/pdf", "удостоверение".toByteArray(), managerParty)).id
        val protocol = documents.store(StoreDocument(entrance, ref, "CONSTATIVE_PROTOCOL", "application/pdf", "констативен протокол".toByteArray(), managerParty, breach = BreachRecord(managerParty, "заграден коридор", Instant.now(), "ет. 3"))).id
        return Entrance(entrance, manager, office("CTL", "Петър Колев").second, stranger, flat, photo, notPhoto, protocol, rulesV2)
    }

    private fun signed(login: String) = jwt().jwt { it.subject(login).issuer(realm) }

    private fun json(login: String, path: String, body: String) = mvc.perform(post(path).with(signed(login)).contentType(MediaType.APPLICATION_JSON).content(body))

    private fun record(e: Entrance, login: String, photos: String) = json(
        login, "/api/maintenance/entrances/${e.id}/violations",
        """{"unitId":"${e.flat}","kind":"SEIZURE_OF_COMMON_PARTS","description":"Заграден коридор на ет. 3","observedOn":"${today.minusDays(5)}","photoDocumentIds":[$photos]}""",
    )

    @Test
    fun `PM-MNT-011 violation record links photos, the internal-rules version and the constative protocol`() {
        val e = entrance()
        val base = "/api/maintenance/entrances/${e.id}/violations"
        record(e, e.manager, "").andExpect(status().isBadRequest)
        record(e, e.manager, "\"${e.notPhoto}\"").andExpect(status().isBadRequest)
        record(e, e.manager, "\"${UUID.randomUUID()}\"").andExpect(status().isNotFound)
        record(e, e.controller, "\"${e.photo}\"").andExpect(status().isForbidden)
        val body = record(e, e.manager, "\"${e.photo}\"").andExpect(status().isOk)
            .andExpect(jsonPath("$.status").value("OPEN")).andExpect(jsonPath("$.photoDocumentIds[0]").value(e.photo.toString()))
            .andExpect(jsonPath("$.houseRules.number").value(2)).andExpect(jsonPath("$.houseRules.versionId").value(e.rulesV2.toString()))
            .andReturn().response.contentAsString
        val id = body.substringAfter("\"violationId\":\"").substringBefore('"')
        val steps = "$base/$id/steps"
        json(e.manager, steps, """{"status":"REMEDIED","on":"$today"}""").andExpect(status().isBadRequest)
        json(e.manager, steps, """{"status":"CONFIRMED","on":"$today"}""").andExpect(status().isBadRequest)
        json(e.manager, steps, """{"status":"CONFIRMED","on":"$today","protocolDocumentId":"${e.photo}"}""").andExpect(status().isBadRequest)
        json(e.manager, steps, """{"status":"CONFIRMED","on":"${today.minusDays(6)}","protocolDocumentId":"${e.protocol}"}""").andExpect(status().isBadRequest)
        json(e.manager, steps, """{"status":"CONFIRMED","on":"${today.minusDays(2)}","protocolDocumentId":"${e.protocol}"}""")
            .andExpect(status().isOk).andExpect(jsonPath("$.status").value("CONFIRMED")).andExpect(jsonPath("$.steps[0].protocolDocumentId").value(e.protocol.toString()))
        json(e.manager, steps, """{"status":"REMEDIED","on":"$today","note":"коридорът е освободен"}""").andExpect(status().isOk).andExpect(jsonPath("$.status").value("REMEDIED"))
        json(e.manager, steps, """{"status":"REFERRED","on":"$today"}""").andExpect(status().isBadRequest)
        mvc.perform(get(base).with(signed(e.controller))).andExpect(status().isOk).andExpect(jsonPath("$[0].steps.length()").value(2))
        mvc.perform(get(base).with(signed(e.stranger))).andExpect(status().isForbidden)
        EntranceScope.within(EntranceScope.System("test: violations are kept")) {
            assertThatThrownBy { jdbc.update("UPDATE maintenance.violation_step SET status = 'REFERRED' WHERE violation_id = ?::uuid", id) }.hasMessageContaining("append-only")
            assertThatThrownBy { jdbc.update("DELETE FROM maintenance.violation WHERE id = ?::uuid", id) }.hasMessageContaining("append-only")
            assertThatThrownBy {
                jdbc.update("INSERT INTO maintenance.violation_step (violation_id, entrance_id, status, on_day, recorded_at) VALUES (?::uuid, ?, 'REFERRED', ?, now())", id, e.id, today)
            }.hasMessageContaining("violation_step_closed_once")
        }
        val other = entrance()
        fun seen(scope: EntranceScope, table: String): Long = EntranceScope.within(scope) {
            transactions.execute { jdbc.queryForObject("SELECT count(*) FROM maintenance.$table WHERE entrance_id = ?", Long::class.java, e.id) }!!
        }
        for (table in listOf("violation", "violation_step")) {
            assertThat(seen(EntranceScope.of(e.id), table)).isPositive()
            assertThat(seen(EntranceScope.of(other.id), table)).isZero()
            assertThat(seen(EntranceScope.None, table)).isZero()
        }
    }
}
