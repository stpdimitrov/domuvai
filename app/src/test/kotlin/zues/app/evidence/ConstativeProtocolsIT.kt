package zues.app.evidence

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
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.assembly.GaDecisions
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
 * The constative protocol of a breach against real PostgreSQL (Rule: PM-DOC-003): drawn in Bulgarian from a recorded
 * violation and stored as a document; signed by the whole board where one is in office, otherwise by the manager and two
 * owners or users; complete only then; its signatures kept as recorded. Docker-gated, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class ConstativeProtocolsIT {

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
    @MockitoBean lateinit var decisions: GaDecisions

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    private inner class Entrance(val id: UUID, val units: List<UUID>, val violation: String) {
        fun person(name: String): Pair<UUID, String> {
            val party = ownership.registerParty(RegisterParty(id, name))
            return party to "login-${UUID.randomUUID()}".also { logins.tie(realm, it, party) }
        }
        fun office(body: String, name: String): Pair<UUID, String> = person(name).also { (party) ->
            jdbc.update(
                "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref) VALUES (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), id, body, party, today.minusMonths(1), today.plusMonths(11), "Протокол ОС 1",
            )
        }
        fun titled(role: String, unit: Int, name: String): String = person(name).also { (party) ->
            jdbc.update(
                "INSERT INTO registry.title (id, entrance_id, unit_id, party_id, title_role, share, valid_from) VALUES (?, ?, ?, ?, ?, 1, ?)",
                UUID.randomUUID(), id, units[unit], party, role, today.minusYears(1),
            )
        }.second
    }

    /** An entrance with its executive in office ([offices]) and an open violation recorded by its first office-holder. */
    private fun entrance(vararg offices: String): Pair<Entrance, List<String>> {
        val id = registry.registerEntrance(RegisterEntrance("ул. Шипка 9", "А", "GA")).entranceId
        val units = registry.registerUnits(id, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "50.0000"), RegisterUnit("ап. 2", "APARTMENT", idealParts = "50.0000")))
        val e0 = Entrance(id, units, "")
        val logins = offices.mapIndexed { i, body -> e0.office(body, "Служебно лице $i") }
        val photo = documents.store(StoreDocument(id, "entrance:$id", "CERTIFICATE", "image/jpeg", "снимка".toByteArray(), logins.first().first, photoMetadata = PhotoMetadata(Instant.now(), null))).id
        val body = json(logins.first().second, "/api/maintenance/entrances/$id/violations",
            """{"unitId":"${units[0]}","kind":"SEIZURE_OF_COMMON_PARTS","description":"Заграден коридор на ет. 3","observedOn":"${today.minusDays(5)}","photoDocumentIds":["$photo"]}""",
        ).andExpect(status().isOk).andReturn().response.contentAsString
        return Entrance(id, units, body.substringAfter("\"violationId\":\"").substringBefore('"')) to logins.map { it.second }
    }

    private fun signed(login: String) = jwt().jwt { it.subject(login).issuer(realm) }
    private fun json(login: String, path: String, body: String) = mvc.perform(post(path).with(signed(login)).contentType(MediaType.APPLICATION_JSON).content(body))
    private fun draw(e: Entrance, login: String, party: UUID, language: String = "BG") =
        json(login, "/api/evidence/entrances/${e.id}/constative-protocols", """{"violationId":"${e.violation}","breachingPartyId":"$party","location":"ет. 3, коридор","language":"$language"}""")
    private fun sign(e: Entrance, login: String, protocol: String) = mvc.perform(post("/api/evidence/entrances/${e.id}/constative-protocols/$protocol/signatures").with(signed(login)))

    @Test
    fun `PM-DOC-003 with no board the protocol is complete once the manager and two owners or users have signed it`() {
        val (e, offices) = entrance("BM", "CTL")
        val (manager, controller) = offices
        val owner = e.titled("OWN", 0, "Иван Петров")
        val user = e.titled("USR", 0, "Петя Иванова")
        val third = e.titled("OWN", 1, "Георги Георгиев")
        val breaching = ownership.registerParty(RegisterParty(e.id, "Стоян Стоянов"))
        draw(e, controller, breaching).andExpect(status().isForbidden)
        draw(e, manager, breaching, "EN").andExpect(status().isBadRequest)
        val body = draw(e, manager, breaching).andExpect(status().isCreated)
            .andExpect(jsonPath("$.required.executive").value("MANAGER")).andExpect(jsonPath("$.required.ownersOrUsers").value(2))
            .andExpect(jsonPath("$.complete").value(false)).andReturn().response.contentAsString
        val protocol = body.substringAfter("\"documentId\":\"").substringBefore('"')
        val document = documents.find(e.id, UUID.fromString(protocol))!!
        assertThat(document.kind).isEqualTo(DocumentKind.CONSTATIVE_PROTOCOL)
        assertThat(document.breach!!.partyId).isEqualTo(breaching)
        assertThat(documents.content(e.id, document.id)!!.toString(Charsets.UTF_8)).startsWith("КОНСТАТИВЕН ПРОТОКОЛ").contains("завземане на общи части")

        sign(e, controller, protocol).andExpect(status().isForbidden)
        sign(e, manager, protocol).andExpect(status().isOk).andExpect(jsonPath("$.signatures[0].capacity").value("MANAGER"))
        sign(e, manager, protocol).andExpect(status().isConflict)
        sign(e, owner, protocol).andExpect(status().isOk).andExpect(jsonPath("$.complete").value(false))
        sign(e, user, protocol).andExpect(status().isOk).andExpect(jsonPath("$.complete").value(true))
            .andExpect(jsonPath("$.signatures[2].signedHash").value(document.contentHash))
        sign(e, third, protocol).andExpect(status().isConflict)
        mvc.perform(get("/api/evidence/entrances/${e.id}/constative-protocols/$protocol").with(signed(controller)))
            .andExpect(status().isOk).andExpect(jsonPath("$.complete").value(true)).andExpect(jsonPath("$.signatures.length()").value(3))
        // the generated protocol confirms the violation in the register
        json(manager, "/api/maintenance/entrances/${e.id}/violations/${e.violation}/steps", """{"status":"CONFIRMED","on":"$today","protocolDocumentId":"$protocol"}""")
            .andExpect(status().isOk)
        draw(e, manager, breaching).andExpect(status().isConflict)
        EntranceScope.within(EntranceScope.System("test: signatures are kept")) {
            assertThatThrownBy { jdbc.update("DELETE FROM evidence.constative_protocol_signature WHERE document_id = ?::uuid", protocol) }.hasStackTraceContaining("neither changed nor removed")
            assertThatThrownBy { jdbc.update("UPDATE evidence.constative_protocol SET owners_or_users = 0 WHERE document_id = ?::uuid", protocol) }.hasStackTraceContaining("neither changed nor removed")
        }
    }

    @Test
    fun `PM-DOC-003 where a board is in office every member signs, and an owner is not among the signatories`() {
        val (e, offices) = entrance("MB", "MB")
        val (chair, member) = offices
        val owner = e.titled("OWN", 0, "Иван Петров")
        val body = draw(e, chair, ownership.registerParty(RegisterParty(e.id, "Стоян Стоянов"))).andExpect(status().isCreated)
            .andExpect(jsonPath("$.required.executive").value("BOARD")).andExpect(jsonPath("$.required.boardMembers.length()").value(2))
            .andReturn().response.contentAsString
        val protocol = body.substringAfter("\"documentId\":\"").substringBefore('"')
        sign(e, owner, protocol).andExpect(status().isForbidden)
        sign(e, chair, protocol).andExpect(status().isOk).andExpect(jsonPath("$.complete").value(false))
        sign(e, member, protocol).andExpect(status().isOk).andExpect(jsonPath("$.complete").value(true))
    }

    private fun read(e: Entrance, login: String, protocol: String) = mvc.perform(get("/api/evidence/entrances/${e.id}/constative-protocols/$protocol").with(signed(login)))
    private fun text(e: Entrance, login: String, document: Any) = mvc.perform(get("/api/evidence/entrances/${e.id}/documents/$document/content").with(signed(login)))
    private fun drawn(e: Entrance, login: String): String = draw(e, login, ownership.registerParty(RegisterParty(e.id, "Стоян Стоянов")))
        .andExpect(status().isCreated).andReturn().response.contentAsString.substringAfter("\"documentId\":\"").substringBefore('"')

    @Test
    fun `PM-DOC-003 an owner who may sign reads the protocol and its text`() {
        val (e, offices) = entrance("BM")
        val owner = e.titled("OWN", 0, "Иван Петров")
        val user = e.titled("USR", 0, "Петя Иванова")
        val protocol = drawn(e, offices[0])
        read(e, owner, protocol).andExpect(status().isOk).andExpect(jsonPath("$.documentId").value(protocol))
        val bytes = text(e, owner, protocol).andExpect(status().isOk).andReturn().response.contentAsByteArray
        assertThat(bytes.toString(Charsets.UTF_8)).startsWith("КОНСТАТИВЕН ПРОТОКОЛ")
        sign(e, owner, protocol).andExpect(status().isOk)
        sign(e, user, protocol).andExpect(status().isOk)
        // one who signed still reads what they signed; once the two have signed, another owner signs no more, so reads no more
        read(e, owner, protocol).andExpect(status().isOk)
        text(e, user, protocol).andExpect(status().isOk)
        val third = e.titled("OWN", 1, "Георги Георгиев")
        read(e, third, protocol).andExpect(status().isForbidden)
        text(e, third, protocol).andExpect(status().isNotFound)
    }

    @Test
    fun `PM-DOC-003 an owner who may sign reads no other document`() {
        val (e, offices) = entrance("BM")
        val owner = e.titled("OWN", 0, "Иван Петров")
        drawn(e, offices[0])
        val others = jdbc.queryForList("SELECT id FROM evidence.document WHERE entrance_id = ? AND kind <> ?", UUID::class.java, e.id, "CONSTATIVE_PROTOCOL")
        // a file merely uploaded under the protocol's kind is no protocol to be signed
        val someone = ownership.registerParty(RegisterParty(e.id, "Друго Лице"))
        val uploaded = documents.store(StoreDocument(e.id, "entrance:${e.id}", "CONSTATIVE_PROTOCOL", "text/plain", "друг".toByteArray(), someone, breach = BreachRecord(someone, "друго", Instant.now(), "таван"))).id
        assertThat(others).isNotEmpty()
        (others + uploaded).forEach {
            text(e, owner, it).andExpect(status().isNotFound)
            read(e, owner, it.toString()).andExpect(status().isNotFound)
        }
        mvc.perform(get("/api/evidence/entrances/${e.id}/documents").with(signed(owner))).andExpect(status().isOk).andExpect(jsonPath("$.length()").value(0))
    }

    @Test
    fun `PM-DOC-003 a person who may not sign is refused`() {
        val (e, offices) = entrance("MB", "MB")
        val owner = e.titled("OWN", 0, "Иван Петров")          // the policy lets an owner sign, a board's protocol does not
        val unrelated = e.person("Мария Тодорова").second       // and the policy gives no role no signing at all
        val protocol = drawn(e, offices[0])
        val (other, _) = entrance("BM")
        val stranger = other.titled("OWN", 0, "Чужд Собственик")
        listOf(owner, unrelated, stranger).forEach {
            read(e, it, protocol).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-MNT-001"))
        }
        text(e, owner, protocol).andExpect(status().isNotFound)
        listOf(unrelated, stranger).forEach { text(e, it, protocol).andExpect(status().isForbidden) }
    }

    @Test
    fun `PM-DOC-003 a former signer who holds no role any more is refused`() {
        val (e, offices) = entrance("BM")
        val owner = e.titled("OWN", 0, "Иван Петров")
        val protocol = drawn(e, offices[0])
        sign(e, owner, protocol).andExpect(status().isOk)
        read(e, owner, protocol).andExpect(status().isOk)
        jdbc.update("UPDATE registry.title SET valid_to = ? WHERE entrance_id = ?", today.minusDays(1), e.id)
        read(e, owner, protocol).andExpect(status().isForbidden)
        text(e, owner, protocol).andExpect(status().isForbidden)
    }

    @Test
    fun `PM-DOC-003 an owner of one entrance reads no protocol of another`() {
        val (a, _) = entrance("BM")
        val (b, officesB) = entrance("BM")
        val owner = a.titled("OWN", 0, "Иван Петров")
        val unrelated = a.person("Мария Тодорова").second
        val protocol = drawn(b, officesB[0])
        read(a, owner, protocol).andExpect(status().isNotFound)
        text(a, owner, protocol).andExpect(status().isNotFound)
        read(a, unrelated, protocol).andExpect(status().isForbidden)
        text(a, unrelated, protocol).andExpect(status().isForbidden)
    }
}
