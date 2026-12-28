package zues.app.assembly

import zues.app.ordinaryMeetingAt
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.hamcrest.Matchers.containsString
import org.springframework.dao.DataAccessException
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import zues.app.SharedPostgres
import zues.app.identity_org.Logins
import org.testcontainers.junit.jupiter.Testcontainers
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Convening against real PostgreSQL, through the HTTP layer: the draft and its agenda read back as
 * stored, and the database itself refuses what the service refuses. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class AssemblyPersistenceIT {

    companion object {
        @JvmStatic
        val postgres = SharedPostgres.database()

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,app,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
        }
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var json: ObjectMapper
    @Autowired lateinit var jdbc: JdbcTemplate

    private fun created(path: String, body: String): JsonNode = json.readTree(
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isCreated).andReturn().response.contentAsString,
    )

    /** An entrance or a party, registered as nobody — sign-in switched off — whoever the test has signed in: registering them is the administrator's (AUTH-05e). */
    private fun registered(path: String, body: String): JsonNode {
        val before = signedInAs
        signedInAs = null
        try { return created(path, body) } finally { signedInAs = before }
    }

    private fun entrance(form: String = "GA") = UUID.fromString(
        registered("/api/registry/entrances", """{"address":"ул. Раковски 1","label":"А","managementForm":"$form"}""").get("entranceId").asText(),
    )

    private val aside by lazy { entrance() }   // BOOK-02e: a party is registered in an entrance; one in no book here is registered aside
    private fun party(entranceId: UUID = aside) = UUID.fromString(registered("/api/registry/parties", """{"entranceId":"$entranceId","fullName":"Иван Петров"}""").get("partyId").asText())

    @Autowired lateinit var logins: Logins
    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"

    /** Whose requests these are: every request below carries this login's token, until another person is signed in. */
    private var signedInAs: String? = null

    private fun post(path: String) = MockMvcRequestBuilders.post(path).also { request -> signedInAs?.let { request.with(jwt().jwt { token -> token.subject(it).issuer(realm) }) } }

    /** A party with a login of its own, tied to it. */
    private fun person(entranceId: UUID = aside): UUID = party(entranceId).also { logins.tie(realm, "login-$it", it) }

    private fun <T> signedIn(party: UUID?, act: () -> T): T {
        val before = signedInAs
        signedInAs = party?.let { "login-$it" }
        try { return act() } finally { signedInAs = before }
    }

    /** The entrance's manager, with the mandate in force — and signed in from here on. */
    private fun manager(entranceId: UUID, body: String = "BM", from: Int = -30, to: Int = 300): UUID = person().also {
        jdbc.update(
            sofiaDated("INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (gen_random_uuid(), ?, ?, ?, current_date + ?, current_date + ?)"),
            entranceId, body, it, from, to,
        )
        signedInAs = "login-$it"
    }

    /** An owner of a unit of the entrance since the start of last year — the whole entrance, the first time it is asked for. */
    private fun owner(entranceId: UUID): UUID = person(entranceId).also {
        val existing = jdbc.queryForList("SELECT id FROM registry.unit WHERE entrance_id = ?", UUID::class.java, entranceId)
        val unit = existing.firstOrNull() ?: UUID.fromString(
            created("/api/registry/entrances/$entranceId/units", """{"units":[{"designation":"ап. 1","unitType":"FLAT","idealParts":"100.0000","separateEntrance":false}]}""")
                .get("unitIds")[0].asText(),
        )
        created("/api/registry/entrances/$entranceId/units/$unit/titles", """{"partyId":"$it","titleRole":"OWN","share":"${if (existing.isEmpty()) "0.5" else "0.25"}","validFrom":"2025-01-01"}""")
    }

    /** A month from now: far enough for any notice period, whenever this runs. */
    private val meets: Instant = ordinaryMeetingAt()

    private fun convening(convenor: UUID, urgent: String = """"urgent":false""", at: Instant = meets) =
        """{"convenedBy":"$convenor","convenedAs":"BM","scheduledAt":"$at","place":"фоайето на вх. А","mode":"IN_PERSON",$urgent}"""

    private fun read(base: String, id: String): JsonNode =
        json.readTree(mvc.perform(get("$base/$id")).andExpect(status().isOk).andReturn().response.contentAsString)

    @Test
    fun `PM-GA-002 a convened assembly is a draft that reads back with its convenor, capacity and agenda in order`() {
        val entranceId = entrance()
        val convenor = manager(entranceId)
        val base = "/api/assembly/entrances/$entranceId/assemblies"
        val id = created(base, convening(convenor)).get("id").asText()

        val first = created("$base/$id/agenda", """{"text":"Отчет на управителя","itemType":"GENERAL"}""")
        val second = created("$base/$id/agenda", """{"text":"Избор на управител","itemType":"GENERAL"}""")
        assertThat(first.get("ordinal").asInt()).isEqualTo(1)
        assertThat(second.get("ordinal").asInt()).isEqualTo(2)
        assertThat(first.get("majority").get("denominator").asText()).isEqualTo("REPRESENTED")

        val read = json.readTree(mvc.perform(get("$base/$id")).andExpect(status().isOk).andReturn().response.contentAsString)
        assertThat(read.get("status").asText()).isEqualTo("DRAFT")
        assertThat(read.get("convenedBy").asText()).isEqualTo(convenor.toString())
        assertThat(read.get("convenedAs").asText()).isEqualTo("BM")
        assertThat(read.get("scheduledAt").asText()).isEqualTo(meets.toString())
        assertThat(read.get("agenda").map { it.get("text").asText() }).containsExactly("Отчет на управителя", "Избор на управител")
        assertThat(read.get("agenda")[0].get("majorityRuleId").asText()).isEqualTo(first.get("majority").get("id").asText())

        // another entrance does not see it; the convenor is the one signed in
        mvc.perform(get("/api/assembly/entrances/${entrance()}/assemblies/$id")).andExpect(status().isNotFound)
        // the manager of this entrance is nobody in another, registered or not
        mvc.perform(post("/api/assembly/entrances/${UUID.randomUUID()}/assemblies").contentType(MediaType.APPLICATION_JSON).content(convening(convenor)))
            .andExpect(status().isForbidden)
    }

    @Test
    fun `PM-GA-002 an entrance's assemblies list the one meeting latest first - its own, never another entrance's`() {
        val entranceId = entrance()
        val base = "/api/assembly/entrances/$entranceId/assemblies"
        val convenor = manager(entranceId)
        val sooner = created(base, convening(convenor, at = meets)).get("id").asText()
        val later = created(base, convening(convenor, at = meets.plus(7, ChronoUnit.DAYS))).get("id").asText()
        val other = entrance()
        val otherManager = manager(other)
        created("/api/assembly/entrances/$other/assemblies", convening(otherManager))
        val listed = json.readTree(mvc.perform(get(base)).andExpect(status().isOk).andReturn().response.contentAsString)
        assertThat(listed.map { it.get("id").asText() }).containsExactly(later, sooner)
        assertThat(listed[0].get("status").asText()).isEqualTo("DRAFT")
        assertThat(listed[0].get("convenedAs").asText()).isEqualTo("BM")
        assertThat(listed[0].get("scheduledAt").asText()).isEqualTo(meets.plus(7, ChronoUnit.DAYS).toString())
        assertThat(json.readTree(mvc.perform(get("/api/assembly/entrances/${UUID.randomUUID()}/assemblies")).andExpect(status().isOk).andReturn().response.contentAsString)).isEmpty()
    }

    @Test
    fun `PM-GOV-014 with an association and a general assembly both, each assembly names its body and they are listed apart`() {
        val entranceId = entrance("GA+ASSOCIATION")
        val base = "/api/assembly/entrances/$entranceId/assemblies"
        val convenor = manager(entranceId)
        fun bodied(body: String, at: Instant) = convening(convenor, at = at).dropLast(1) + ""","decidingBody":"$body"}"""
        mvc.perform(post(base).contentType(MediaType.APPLICATION_JSON).content(convening(convenor)))
            .andExpect(status().isBadRequest).andExpect(jsonPath("$.error", containsString("PM-GOV-014")))
        val association = created(base, bodied("ASSOCIATION", meets)).get("id").asText()
        val assembly = created(base, bodied("GENERAL_ASSEMBLY", meets.plus(7, ChronoUnit.DAYS))).get("id").asText()
        assertThat(read(base, association).get("decidingBody").asText()).isEqualTo("ASSOCIATION")
        assertThat(read(base, assembly).get("decidingBody").asText()).isEqualTo("GENERAL_ASSEMBLY")
        val listed = json.readTree(mvc.perform(get(base)).andExpect(status().isOk).andReturn().response.contentAsString)
        assertThat(listed.map { it.get("id").asText() to it.get("decidingBody").asText() })
            .containsExactly(assembly to "GENERAL_ASSEMBLY", association to "ASSOCIATION")
        // the database holds the two bodies and nothing else
        assertThatThrownBy { jdbc.update("UPDATE assembly.assembly SET deciding_body = 'BOARD' WHERE id = ?::uuid", assembly) }
            .isInstanceOf(DataAccessException::class.java)
    }

    @Test
    fun `PM-GOV-014 an entrance with one deciding body convenes that one - the other is a 409`() {
        val entranceId = entrance("GA")
        val base = "/api/assembly/entrances/$entranceId/assemblies"
        val convenor = manager(entranceId)
        assertThat(created(base, convening(convenor)).get("decidingBody").asText()).isEqualTo("GENERAL_ASSEMBLY")
        mvc.perform(post(base).contentType(MediaType.APPLICATION_JSON).content(convening(convenor).dropLast(1) + ""","decidingBody":"ASSOCIATION"}"""))
            .andExpect(status().isConflict).andExpect(jsonPath("$.error", containsString("PM-GOV-014")))
    }

    @Test
    fun `PM-GOV-004 an assembly a controller convened is carried on by the controller elected on or after their term ended - not by one in office beside them`() {
        val entranceId = entrance()
        val base = "/api/assembly/entrances/$entranceId/assemblies"
        val id = created(base, convening(manager(entranceId))).get("id").asText()
        val convenor = manager(entranceId, body = "CTL", from = -400, to = -10)      // the controller who convened; their term ended ten days ago
        jdbc.update(
            "UPDATE assembly.assembly SET convened_by = ?, convened_as = 'CTL', convened_login_subject = ? WHERE id = ?::uuid",
            convenor, "login-$convenor", id,
        )
        val beside = manager(entranceId, body = "CTL", from = -200, to = 300)       // a controller since before the convenor's term ended
        val elected = manager(entranceId, body = "CTL", from = -10, to = 300)       // elected on the day it ended: the successor (#241)
        val item = """{"text":"Отчет на контрольора","itemType":"GENERAL"}"""
        for (who in listOf(convenor, beside)) {
            signedIn(who) { mvc.perform(post("$base/$id/agenda").contentType(MediaType.APPLICATION_JSON).content(item)).andExpect(status().isForbidden) }
        }
        signedIn(elected) { created("$base/$id/agenda", item) }
        assertThat(read(base, id).get("agenda").map { it.get("text").asText() }).containsExactly("Отчет на контрольора")
    }

    @Test
    fun `PM-SEC-010 a new urgency_reason is stored sealed, never in plaintext - PM-GA-005 and the database refuses urgency without one`() {
        val entranceId = entrance()
        val convenor = manager(entranceId)
        val base = "/api/assembly/entrances/$entranceId/assemblies"
        val id = created(base, convening(convenor, """"urgent":true,"urgencyReason":"спукана тръба в мазето"""")).get("id").asText()
        // Rule: PM-SEC-010 — stored sealed alone, and still served
        val raw = jdbc.queryForMap("SELECT urgency_reason, urgency_reason_sealed FROM assembly.assembly WHERE id = ?::uuid", id)
        assertThat(raw["urgency_reason"]).isNull()
        assertThat(String(raw["urgency_reason_sealed"] as ByteArray, Charsets.UTF_8)).doesNotContain("спукана")

        mvc.perform(post(base).contentType(MediaType.APPLICATION_JSON).content(convening(convenor, """"urgent":true"""))).andExpect(status().isBadRequest)

        val insert = "INSERT INTO assembly.assembly(id, entrance_id, convened_by, convened_as, place, scheduled_at, mode, status, urgent, urgency_reason, " +
            "convened_login_issuer, convened_login_subject, deciding_body) VALUES (gen_random_uuid(), ?, ?, ?, 'фоайето', now(), 'IN_PERSON', 'DRAFT', ?, ?, 'issuer', 'subject', 'GENERAL_ASSEMBLY')"
        assertThat(jdbc.update(insert, entranceId, convenor, "BM", true, "теч")).isEqualTo(1)          // the control: this insert is a good one
        for ((urgent, reason) in listOf(true to null, true to "   ", true to "\t\n", false to "бързаме", false to "")) {
            assertThatThrownBy { jdbc.update(insert, entranceId, convenor, "BM", urgent, reason) }
                .isInstanceOf(DataIntegrityViolationException::class.java).hasMessageContaining("assembly_urgency_recorded")
        }
        // PM-GA-002 — a capacity outside the three, or none at all
        assertThatThrownBy { jdbc.update(insert, entranceId, convenor, "CSH", false, null) }
            .isInstanceOf(DataIntegrityViolationException::class.java).hasMessageContaining("convened_as")
        assertThatThrownBy { jdbc.update(insert, entranceId, convenor, null, false, null) }
            .isInstanceOf(DataIntegrityViolationException::class.java).hasMessageContaining("assembly_convening_stated")
    }

    @Test
    fun `PM-SEC-010 a new agenda_item text is stored sealed, never in plaintext`() {
        val entranceId = entrance()
        val base = "/api/assembly/entrances/$entranceId/assemblies"
        val id = created(base, convening(manager(entranceId))).get("id").asText()
        created("$base/$id/agenda", """{"text":"Отчет на управителя","itemType":"GENERAL"}""")
        val raw = jdbc.queryForMap("SELECT text, text_sealed FROM assembly.agenda_item WHERE assembly_id = ?::uuid", id)
        assertThat(raw["text"]).isNull()
        assertThat(String(raw["text_sealed"] as ByteArray, Charsets.UTF_8)).doesNotContain("управителя")
        assertThat(read(base, id).get("agenda").map { it.get("text").asText() }).containsExactly("Отчет на управителя")
    }

    @Test
    fun `PM-VOTE-004 an item typed COMMON_PART_USE_RIGHT is stored bound to all of the ideal parts, a luxury work refused and nothing stored`() {
        val entranceId = entrance()
        val base = "/api/assembly/entrances/$entranceId/assemblies"
        val id = created(base, convening(manager(entranceId))).get("id").asText()
        val bound = created("$base/$id/agenda", """{"text":"Право на ползване върху покрива","itemType":"COMMON_PART_USE_RIGHT"}""")
        assertThat(bound.toString()).contains("COMMON_PART_USE_RIGHT@2026-09-03").contains("чл. 17 ал. 2 т. 1 ЗУЕС")   // TODO(legal): PM-VOTE-004
        mvc.perform(
            post("$base/$id/agenda").contentType(MediaType.APPLICATION_JSON).content("""{"text":"Фонтан","itemType":"LUXURY_EXPENSE"}"""),
        ).andExpect(status().isUnprocessableEntity)
        assertThat(jdbc.queryForList("SELECT item_type FROM assembly.agenda_item WHERE assembly_id = ?::uuid", String::class.java, id)).containsExactly("COMMON_PART_USE_RIGHT")
    }

    @Test
    fun `PM-GA-007 the posting act makes the assembly NOTICED, and the database refuses NOTICED without one`() {
        val entranceId = entrance()
        val convenor = manager(entranceId)
        val owner = owner(entranceId)
        val base = "/api/assembly/entrances/$entranceId/assemblies"
        val id = created(base, convening(convenor)).get("id").asText()
        created("$base/$id/agenda", """{"text":"Отчет на управителя","itemType":"GENERAL"}""")
        val photo = "3f".repeat(32)
        val posted = Instant.now().truncatedTo(ChronoUnit.MICROS)                       // after the agenda was last touched
        fun posting(coSignatory: UUID) = """{"postedAt":"$posted","coSignatoryPartyId":"$coSignatory","photoHash":"$photo"}"""

        // neither the status alone nor a posting time alone makes it noticed: there must be an act, and its own
        for (set in listOf("status = 'NOTICED'", "status = 'NOTICED', notice_posted_at = now()", "status = 'OPEN'")) {
            assertThatThrownBy { jdbc.update("UPDATE assembly.assembly SET $set WHERE id = ?::uuid", id) }
                .isInstanceOf(DataIntegrityViolationException::class.java).hasMessageContaining("assembly_noticed_by_posting")
        }
        // a signatory nobody registered, and the convenor signing twice, are the caller's errors
        mvc.perform(post("$base/$id/notice-posting").contentType(MediaType.APPLICATION_JSON).content(posting(UUID.randomUUID()))).andExpect(status().isBadRequest)
        mvc.perform(post("$base/$id/notice-posting").contentType(MediaType.APPLICATION_JSON).content(posting(convenor))).andExpect(status().isBadRequest)
        assertThat(read(base, id).get("status").asText()).isEqualTo("DRAFT")

        val act = created("$base/$id/notice-posting", posting(owner))
        assertThat(act.get("convenorPartyId").asText()).isEqualTo(convenor.toString())
        assertThat(act.get("statedAgenda").asText()).isEqualTo("1. Отчет на управителя")
        val noticed = read(base, id)
        assertThat(noticed.get("status").asText()).isEqualTo("NOTICED")
        assertThat(noticed.get("noticePostedAt").asText()).isEqualTo(posted.toString())
        mvc.perform(post("$base/$id/notice-posting").contentType(MediaType.APPLICATION_JSON).content(posting(owner))).andExpect(status().isConflict)

        // the act is evidence: it cannot be rewritten or removed, and the table itself wants two signatories
        jdbc.update("UPDATE assembly.notice_posting SET photo_hash = ? WHERE assembly_id = ?::uuid", "00".repeat(32), id)
        jdbc.update("DELETE FROM assembly.notice_posting WHERE assembly_id = ?::uuid", id)
        assertThat(jdbc.queryForObject("SELECT photo_hash FROM assembly.notice_posting WHERE assembly_id = ?::uuid", String::class.java, id)).isEqualTo(photo)
        assertThatThrownBy { jdbc.execute("TRUNCATE assembly.notice_posting CASCADE") }.hasMessageContaining("is not emptied")
        // another assembly cannot borrow this one's act
        val other = created(base, convening(convenor)).get("id").asText()
        assertThatThrownBy {
            jdbc.update(
                "UPDATE assembly.assembly SET status = 'NOTICED', notice_posted_at = now(), notice_posting_id = ?::uuid WHERE id = ?::uuid",
                act.get("id").asText(), other,
            )
        }.isInstanceOf(DataIntegrityViolationException::class.java).hasMessageContaining("assembly_notice_posting_is_its_own")
        assertThatThrownBy {
            jdbc.update(
                "INSERT INTO assembly.notice_posting SELECT gen_random_uuid(), entrance_id, assembly_id, posted_at, convenor_party_id, convenor_party_id, " +
                    "photo_hash, stated_scheduled_at, stated_place, stated_agenda, recorded_at, login_issuer, login_subject, proposal_id, notice_release_id, " +
                    "stated_agenda_sealed, stated_agenda_hash FROM assembly.notice_posting WHERE assembly_id = ?::uuid",
                id,
            )
        }.isInstanceOf(DataIntegrityViolationException::class.java).hasMessageContaining("notice_posting_two_signatories")
    }

    @Test
    fun `PM-SYS-007 the posting act stays the delivery - an email sent first is a 409 and leaves DRAFT, sends after it are kept beside it`() {
        val entranceId = entrance()
        val convenor = manager(entranceId)
        val owner = owner(entranceId)
        val base = "/api/assembly/entrances/$entranceId/assemblies"
        val id = created(base, convening(convenor)).get("id").asText()
        created("$base/$id/agenda", """{"text":"Отчет на управителя","itemType":"GENERAL"}""")
        fun send(key: String, at: Instant = Instant.now()) = post("$base/$id/notice-sends").header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON).content("""{"channel":"EMAIL","sentAt":"$at","recipientCount":12}""")

        mvc.perform(send("too-early")).andExpect(status().isConflict)                      // PM-GA-008: email alone is no notice
        assertThat(read(base, id).get("status").asText()).isEqualTo("DRAFT")
        assertThat(read(base, id).has("notice")).isFalse()

        val posted = Instant.now().truncatedTo(ChronoUnit.MICROS)
        val act = created("$base/$id/notice-posting", """{"postedAt":"$posted","coSignatoryPartyId":"$owner","photoHash":"${"3f".repeat(32)}"}""")
        val first = json.readTree(mvc.perform(send("after")).andExpect(status().isCreated).andReturn().response.contentAsString)
        val again = json.readTree(mvc.perform(send("after", Instant.parse(first.get("sentAt").asText()))).andExpect(status().isCreated).andReturn().response.contentAsString)
        assertThat(again.get("id")).isEqualTo(first.get("id"))                               // the same request again: the same send
        signedIn(owner) { mvc.perform(send("an-owner")).andExpect(status().isForbidden) }    // whoever runs the assembly records it

        val noticed = read(base, id)
        assertThat(noticed.get("status").asText()).isEqualTo("NOTICED")
        assertThat(noticed.get("notice").get("posting").get("id").asText()).isEqualTo(act.get("id").asText())
        assertThat(noticed.get("notice").get("electronicSends").map { it.get("id").asText() }).containsExactly(first.get("id").asText())

        // the sends are evidence: not rewritten, not removed, not emptied
        jdbc.update("UPDATE assembly.notice_send SET channel = 'SMS' WHERE assembly_id = ?::uuid", id)
        jdbc.update("DELETE FROM assembly.notice_send WHERE assembly_id = ?::uuid", id)
        assertThat(jdbc.queryForObject("SELECT channel FROM assembly.notice_send WHERE assembly_id = ?::uuid", String::class.java, id)).isEqualTo("EMAIL")
        assertThatThrownBy { jdbc.execute("TRUNCATE assembly.notice_send") }.hasMessageContaining("is not emptied")
    }

    @Test
    fun `PM-PMC-018 every notice has a delivery record - the send history reads back each posting act with its sends`() {
        val entranceId = entrance()
        val convenor = manager(entranceId)
        val owner = owner(entranceId)
        val base = "/api/assembly/entrances/$entranceId/assemblies"
        val id = created(base, convening(convenor)).get("id").asText()
        created("$base/$id/agenda", """{"text":"Отчет на управителя","itemType":"GENERAL"}""")
        fun send(key: String, notice: String) = post("$base/$id/notice-sends").header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON).content("""{"channel":"SMS","sentAt":"${Instant.now()}","recipientCount":7,"notice":"$notice"}""")
        fun history() = json.readTree(mvc.perform(get("$base/$id/notice-deliveries")).andExpect(status().isOk).andReturn().response.contentAsString)

        assertThat(history()).isEmpty()
        val posted = Instant.now().truncatedTo(ChronoUnit.MICROS)
        val act = created("$base/$id/notice-posting", """{"postedAt":"$posted","coSignatoryPartyId":"$owner","photoHash":"${"3f".repeat(32)}"}""")
        val sms = json.readTree(mvc.perform(send("n-1", "NOTICE")).andExpect(status().isCreated).andReturn().response.contentAsString)
        mvc.perform(send("p-1", "PROTOCOL")).andExpect(status().isConflict)                  // no protocol posted: nothing to go beside

        val record = history().single()
        assertThat(record.get("notice").asText()).isEqualTo("NOTICE")
        assertThat(record.get("postingId").asText()).isEqualTo(act.get("id").asText())
        assertThat(record.get("inForce").asBoolean()).isTrue()
        assertThat(record.get("electronicSends").map { it.get("id").asText() }).containsExactly(sms.get("id").asText())

        // a send names exactly the posting act its kind says: a protocol's send with no protocol posting is refused
        assertThatThrownBy {
            jdbc.update(
                "INSERT INTO assembly.notice_send (id, entrance_id, assembly_id, notice_posting_id, channel, sent_at, recipient_count, recorded_by, " +
                    "login_issuer, login_subject, recorded_at, request_key_id, notice_kind) SELECT gen_random_uuid(), entrance_id, assembly_id, notice_posting_id, " +
                    "channel, sent_at, recipient_count, recorded_by, login_issuer, login_subject, recorded_at, request_key_id, 'PROTOCOL' " +
                    "FROM assembly.notice_send WHERE assembly_id = ?::uuid",
                id,
            )
        }.isInstanceOf(DataIntegrityViolationException::class.java).hasMessageContaining("notice_send_names_its_posting")
    }

    @Test
    fun `PM-GA-006 an agenda item added after posting returns the assembly to DRAFT, and the next act states the new agenda`() {
        val entranceId = entrance()
        val convenor = manager(entranceId)
        val owner = owner(entranceId)
        val base = "/api/assembly/entrances/$entranceId/assemblies"
        val id = created(base, convening(convenor)).get("id").asText()
        fun posting(at: Instant = Instant.now()) = """{"postedAt":"$at","coSignatoryPartyId":"$owner","photoHash":"${"3f".repeat(32)}"}"""
        mvc.perform(post("$base/$id/notice-posting").contentType(MediaType.APPLICATION_JSON).content(posting())).andExpect(status().isConflict)   // no agenda yet
        assertThat(created("$base/$id/agenda", """{"text":"Отчет","itemType":"GENERAL"}""").get("noticeVoided").asBoolean()).isFalse()
        val first = Instant.now()
        created("$base/$id/notice-posting", posting(first))

        assertThat(created("$base/$id/agenda", """{"text":"Ремонт на покрива","itemType":"GENERAL"}""").get("noticeVoided").asBoolean()).isTrue()
        val voided = read(base, id)
        assertThat(voided.get("status").asText()).isEqualTo("DRAFT")
        assertThat(voided.has("noticePostedAt")).isFalse()

        // the first posting stated one item: its time cannot serve the new agenda
        mvc.perform(post("$base/$id/notice-posting").contentType(MediaType.APPLICATION_JSON).content(posting(first))).andExpect(status().isBadRequest)
        assertThat(created("$base/$id/notice-posting", posting()).get("statedAgenda").asText()).isEqualTo("1. Отчет\n2. Ремонт на покрива")
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assembly.notice_posting WHERE assembly_id = ?::uuid", Int::class.java, id)).isEqualTo(2)

        // moving the meeting voids the notice too
        mvc.perform(
            post("$base/$id/schedule").contentType(MediaType.APPLICATION_JSON).content("""{"scheduledAt":"${meets.plusSeconds(3600)}","place":"двора"}"""),
        ).andExpect(status().isOk)
        assertThat(read(base, id).get("status").asText()).isEqualTo("DRAFT")
    }

    @Test
    fun `PM-SYS-002 a move to another day binds the items again, each binding kept with its basis and never edited`() {
        val entranceId = entrance()
        val convenor = manager(entranceId)
        val base = "/api/assembly/entrances/$entranceId/assemblies"
        val id = created(base, convening(convenor)).get("id").asText()
        val item = created("$base/$id/agenda", """{"text":"Отчет","itemType":"GENERAL"}""").get("id").asText()
        val nextDay = meets.plus(1, ChronoUnit.DAYS)
        mvc.perform(post("$base/$id/schedule").contentType(MediaType.APPLICATION_JSON).content("""{"scheduledAt":"$nextDay","place":"двора"}"""))
            .andExpect(status().isOk)

        val rows = jdbc.queryForList(
            "SELECT cause, legal_date::text AS day, majority_rule_id, basis, basis_hash, law_version, engine_version FROM assembly.agenda_binding WHERE agenda_item_id = ?::uuid ORDER BY bound_at, cause",
            item,
        )
        assertThat(rows.map { it["cause"] to it["day"] }).containsExactly("ADDED" to zues.kernel.toSofiaDate(meets), "MOVED" to zues.kernel.toSofiaDate(nextDay))
        assertThat(rows).allSatisfy {
            assertThat(it["majority_rule_id"]).isEqualTo(jdbc.queryForObject("SELECT majority_rule_id FROM assembly.agenda_item WHERE id = ?::uuid", String::class.java, item))
            assertThat(it["basis"] as String).contains("majority GENERAL@").contains("quorum GA_QUORUM_PCT@")
            assertThat(it["basis_hash"] as String).hasSize(64)
            assertThat(it["law_version"]).isEqualTo(zues.law.CATALOGUE_VERSION)
            assertThat(it["engine_version"]).isEqualTo(zues.law.ENGINE_VERSION)
        }
        for (change in listOf("UPDATE assembly.agenda_binding SET cause = 'ADDED'", "DELETE FROM assembly.agenda_binding", "TRUNCATE assembly.agenda_binding")) {
            assertThatThrownBy { jdbc.execute(change) }.isInstanceOf(DataAccessException::class.java).hasMessageContaining("append-only")
        }
    }

    @Test
    fun `PM-GA-004 an assembly cannot be scheduled, or moved, closer than the notice period`() {
        val entranceId = entrance()
        val convenor = manager(entranceId)
        val base = "/api/assembly/entrances/$entranceId/assemblies"
        val tooSoon = Instant.now().plus(3, ChronoUnit.DAYS)
        mvc.perform(post(base).contentType(MediaType.APPLICATION_JSON).content(convening(convenor, at = tooSoon))).andExpect(status().isBadRequest)
        val id = created(base, convening(convenor)).get("id").asText()
        mvc.perform(post("$base/$id/schedule").contentType(MediaType.APPLICATION_JSON).content("""{"scheduledAt":"$tooSoon","place":"двора"}"""))
            .andExpect(status().isBadRequest)
        assertThat(read(base, id).get("scheduledAt").asText()).isEqualTo(meets.toString())
    }

    @Test
    fun `PM-GA-002 PM-GA-007 what the audit could do is refused - a convenor named in the body, an agenda item voiding a notice, a former owner co-signing - and the record names the sign-in`() {
        val entranceId = entrance()
        val base = "/api/assembly/entrances/$entranceId/assemblies"
        val manager = manager(entranceId)
        val owner = owner(entranceId)
        val stranger = person()
        val formerManager = person().also {
            jdbc.update(
                sofiaDated("INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, succeeded_at) " +
                    "VALUES (gen_random_uuid(), ?, 'BM', ?, current_date - 800, current_date - 100, current_date - 100)"),
                entranceId, it,
            )
        }
        val cashier = person().also {
            jdbc.update(sofiaDated("INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (gen_random_uuid(), ?, 'CSH', ?, current_date - 30, current_date + 300)"), entranceId, it)
        }

        // 1 · nobody convenes by naming the manager: not a login tied to no party, a stranger, an owner, the cashier, a former manager, nor nobody at all
        val asTheManager = convening(manager)
        for (who in listOf(stranger, owner, cashier, formerManager)) {
            signedIn(who) { mvc.perform(post(base).contentType(MediaType.APPLICATION_JSON).content(asTheManager)).andExpect(status().isForbidden) }
        }
        signedInAs = "login-tied-to-nobody-${UUID.randomUUID()}"
        mvc.perform(post(base).contentType(MediaType.APPLICATION_JSON).content(asTheManager)).andExpect(status().isForbidden)
        signedIn(null) { mvc.perform(post(base).contentType(MediaType.APPLICATION_JSON).content(asTheManager)).andExpect(status().isForbidden) }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assembly.assembly WHERE entrance_id = ?", Int::class.java, entranceId)).isZero()
        // … and the manager does not convene as the controller they are not
        signedIn(manager) {
            mvc.perform(post(base).contentType(MediaType.APPLICATION_JSON).content(asTheManager.replace(""""convenedAs":"BM"""", """"convenedAs":"CTL""""))).andExpect(status().isForbidden)
        }

        // the manager convenes, and the row names them and their sign-in — whatever the body said
        val id = signedIn(manager) { created(base, convening(stranger)).get("id").asText() }
        val row = jdbc.queryForMap("SELECT convened_by, convened_as, convened_login_issuer, convened_login_subject FROM assembly.assembly WHERE id = ?::uuid", id)
        assertThat(row).containsEntry("convened_by", manager).containsEntry("convened_as", "BM")
            .containsEntry("convened_login_issuer", realm).containsEntry("convened_login_subject", "login-$manager")
        signedIn(manager) { created("$base/$id/agenda", """{"text":"Отчет","itemType":"GENERAL"}""") }

        // 2 · finding 3: a former owner does not co-sign, nor does somebody who is no owner; an owner does
        val formerOwner = person(entranceId).also {
            jdbc.update(
                sofiaDated("INSERT INTO registry.title (id, entrance_id, unit_id, party_id, title_role, share, valid_from, valid_to) " +
                    "SELECT gen_random_uuid(), entrance_id, unit_id, ?, 'OWN', 0.25, current_date - 400, current_date - 1 FROM registry.title WHERE party_id = ?"),
                it, owner,
            )
        }
        fun posting(coSignatory: UUID) = """{"postedAt":"${Instant.now()}","coSignatoryPartyId":"$coSignatory","photoHash":"${"3f".repeat(32)}"}"""
        signedIn(manager) {
            mvc.perform(post("$base/$id/notice-posting").contentType(MediaType.APPLICATION_JSON).content(posting(formerOwner))).andExpect(status().isBadRequest)
            mvc.perform(post("$base/$id/notice-posting").contentType(MediaType.APPLICATION_JSON).content(posting(stranger))).andExpect(status().isBadRequest)
        }
        // the act is the convenor's: not an owner's to record, and not another office's
        val controller = person().also {
            jdbc.update(sofiaDated("INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (gen_random_uuid(), ?, 'CTL', ?, current_date - 30, current_date + 300)"), entranceId, it)
        }
        for (who in listOf(owner, controller)) {
            signedIn(who) { mvc.perform(post("$base/$id/notice-posting").contentType(MediaType.APPLICATION_JSON).content(posting(owner))).andExpect(status().isForbidden) }
        }
        assertThat(read(base, id).get("status").asText()).isEqualTo("DRAFT")
        signedIn(manager) { created("$base/$id/notice-posting", posting(owner)) }
        assertThat(jdbc.queryForMap("SELECT login_issuer, login_subject FROM assembly.notice_posting WHERE assembly_id = ?::uuid", id))
            .containsEntry("login_issuer", realm).containsEntry("login_subject", "login-$manager")

        // 3 · a NOTICED assembly keeps its notice: nobody but its convenor touches its agenda or its date — not even another office
        for (who in listOf(stranger, owner, cashier, formerManager, controller, null)) {
            signedIn(who) {
                mvc.perform(post("$base/$id/agenda").contentType(MediaType.APPLICATION_JSON).content("""{"text":"Подправена точка","itemType":"GENERAL"}""")).andExpect(status().isForbidden)
                mvc.perform(post("$base/$id/schedule").contentType(MediaType.APPLICATION_JSON).content("""{"scheduledAt":"${meets.plusSeconds(3600)}","place":"другаде"}"""))
                    .andExpect(status().isForbidden)
            }
        }
        val after = read(base, id)
        assertThat(after.get("status").asText()).isEqualTo("NOTICED")
        assertThat(after.get("agenda")).hasSize(1)
        // the convenor adds an item, and that does void the notice; once their mandate has ended they run it no more
        assertThat(signedIn(manager) { created("$base/$id/agenda", """{"text":"Избор на касиер","itemType":"GENERAL"}""") }.get("noticeVoided").asBoolean()).isTrue()
        jdbc.update(sofiaDated("UPDATE identity_org.management_mandate SET succeeded_at = current_date WHERE party_id = ?"), manager)       // a successor took office today
        signedIn(manager) {
            mvc.perform(post("$base/$id/notice-posting").contentType(MediaType.APPLICATION_JSON).content(posting(owner))).andExpect(status().isForbidden)
            mvc.perform(post("$base/$id/agenda").contentType(MediaType.APPLICATION_JSON).content("""{"text":"Още една","itemType":"GENERAL"}""")).andExpect(status().isForbidden)
        }
        assertThat(read(base, id).get("status").asText()).isEqualTo("DRAFT")

        // 4 · holding the office today is not having succeeded (PM-GOV-004, the owner's decision of 2026-10-21): a manager in
        // office since before the convenor took nobody's place, and does not carry it on
        val beside = manager(entranceId, from = -60, to = 300)
        signedIn(beside) {
            mvc.perform(post("$base/$id/notice-posting").contentType(MediaType.APPLICATION_JSON).content(posting(owner))).andExpect(status().isForbidden)
            mvc.perform(post("$base/$id/agenda").contentType(MediaType.APPLICATION_JSON).content("""{"text":"Още една","itemType":"GENERAL"}""")).andExpect(status().isForbidden)
        }
        // 5 · the successor in the same office carries it on and signs the posting act; the controller still does not
        val successor = manager(entranceId, from = 0, to = 300)
        signedIn(controller) { mvc.perform(post("$base/$id/notice-posting").contentType(MediaType.APPLICATION_JSON).content(posting(owner))).andExpect(status().isForbidden) }
        val act = signedIn(successor) { created("$base/$id/notice-posting", posting(owner)) }
        assertThat(act.get("convenorPartyId").asText()).isEqualTo(successor.toString())
        assertThat(read(base, id).get("status").asText()).isEqualTo("NOTICED")
        assertThat(jdbc.queryForObject("SELECT convened_by FROM assembly.assembly WHERE id = ?::uuid", UUID::class.java, id)).isEqualTo(manager)   // who convened does not change
        assertThat(jdbc.queryForList("SELECT login_subject FROM assembly.notice_posting WHERE assembly_id = ?::uuid ORDER BY recorded_at", String::class.java, id))
            .containsExactly("login-$manager", "login-$successor")
    }
}
