package zues.app.assembly

import zues.app.ordinaryMeetingAt
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.SharedPostgres
import zues.app.identity_org.Logins
import zues.kernel.toSofiaDate
import zues.law.constantOn
import zues.law.statutoryDeadline
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Votes against real PostgreSQL and the real registry, through the HTTP layer with real sign-ins: an opened sitting,
 * owners present in person and by proxy, a co-owned unit, a correction, and the table that refuses to be edited.
 * Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class VotePersistenceIT {

    companion object {
        /** A close stating the sitting's decision to hold absentee voting on the item (PM-GA-017). */
        private const val HELD = """{"absenteeHeld":true}"""

        /** The writes made under an Idempotency-Key (PM-SYS-014): a proxy, an attendance, an item's close, an absentee merge, a protocol posting, a court's act. */
        private val KEYED = listOf("/proxies", "/attendance", "/decision", "/absentee-merge", "/protocol-posting", "/court-acts", "/expulsion/warning", "/expulsion/filing")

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
    @Autowired lateinit var logins: Logins
    @Autowired lateinit var clock: ShiftedClock
    @Autowired lateinit var standing: GaDecisions
    @Autowired lateinit var documents: zues.app.evidence.Documents
    @org.springframework.test.context.bean.override.mockito.MockitoBean lateinit var qes: zues.app.evidence.QesValidator   // the signing port's test double (ADR-015)

    /** The app's clock, moved forward by a test that needs a later day — and back, after it. */
    class ShiftedClock(var by: Duration = Duration.ZERO) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = Instant.now().plus(by)
    }

    @TestConfiguration
    class Clocks {
        @Bean
        @Primary
        fun shiftedClock(): ShiftedClock = ShiftedClock()
    }

    @AfterEach
    fun clockBack() { clock.by = Duration.ZERO }

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private var signedInAs: String? = null

    private fun post(path: String, body: String, key: String? = UUID.randomUUID().toString()) = MockMvcRequestBuilders.post(path).contentType(MediaType.APPLICATION_JSON).content(body)
        .also { request -> if (key != null && KEYED.any { path.endsWith(it) }) request.header("Idempotency-Key", key) }   // PM-SYS-014: a proxy, an attendance, a close, a merge and a posting are made under a key
        .also { request -> signedInAs?.let { request.with(jwt().jwt { token -> token.subject(it).issuer(realm) }) } }

    private fun created(path: String, body: String): JsonNode =
        json.readTree(mvc.perform(post(path, body)).andExpect(status().isCreated).andReturn().response.contentAsString)

    /** An entrance or a party, registered as nobody — sign-in switched off — whoever the test has signed in: registering them is the administrator's (AUTH-05e). */
    private fun registered(path: String, body: String): JsonNode {
        val before = signedInAs
        signedInAs = null
        try { return created(path, body) } finally { signedInAs = before }
    }

    private fun <T> signedIn(party: UUID, act: () -> T): T {
        val before = signedInAs
        signedInAs = "login-$party"
        try { return act() } finally { signedInAs = before }
    }

    private val aside by lazy { UUID.fromString(registered("/api/registry/entrances", """{"address":"ул. Раковски 3","label":"Б","managementForm":"GA"}""").get("entranceId").asText()) }   // BOOK-02e
    private fun person(entranceId: UUID = aside): UUID = UUID.fromString(registered("/api/registry/parties", """{"entranceId":"$entranceId","fullName":"Иван Петров"}""").get("partyId").asText())
        .also { logins.tie(realm, "login-$it", it) }

    /** An entrance of one unit of 100% — owned a half by the first owner, a quarter by each of the next two. */
    private class Meeting(val entranceId: UUID, val base: String, val item: String, val manager: UUID, val owners: List<UUID>, val unit: UUID, val absentee: Boolean = false)

    /** Convened by the manager, noticed a month ahead, then made to meet today; the second owner's proxy names the first, who is present; the sitting opened. */
    // an item tagged for absentee ballots is of a type under чл. 17 ал. 2 т. 3–6 (PM-GA-017): major repair, unless the test says
    private fun opened(absenteeEligible: Boolean = false, itemType: String = if (absenteeEligible) "MAJOR_REPAIR" else "GENERAL", respondent: Int? = null, necessary: String? = null): Meeting {
        val entranceId = UUID.fromString(registered("/api/registry/entrances", """{"address":"ул. Раковски 1","label":"А","managementForm":"GA"}""").get("entranceId").asText())
        val unit = UUID.fromString(
            created("/api/registry/entrances/$entranceId/units", """{"units":[{"designation":"ап. 1","unitType":"FLAT","idealParts":"100.0000","separateEntrance":false}]}""")
                .get("unitIds")[0].asText(),
        )
        val owners = listOf("0.5", "0.25", "0.25").map { share ->
            person(entranceId).also { created("/api/registry/entrances/$entranceId/units/$unit/titles", """{"partyId":"$it","titleRole":"OWN","share":"$share","validFrom":"2025-01-01"}""") }
        }
        val manager = person()
        jdbc.update(
            sofiaDated("INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (gen_random_uuid(), ?, 'BM', ?, current_date - 30, current_date + 300)"),
            entranceId, manager,
        )
        val meets = ordinaryMeetingAt()
        val base = "/api/assembly/entrances/$entranceId/assemblies"
        val id = signedIn(manager) {
            created(base, """{"convenedAs":"BM","scheduledAt":"$meets","place":"фоайето","mode":"IN_PERSON","urgent":false}""").get("id").asText()
        }
        val of = "$base/$id"
        val item = signedIn(manager) {
            created("$of/agenda", """{"text":"Ремонт на покрива","itemType":"$itemType","absenteeEligible":$absenteeEligible${respondent?.let { ""","respondentPartyId":"${owners[it]}"""" }.orEmpty()}${necessary?.let { ""","necessaryReason":"$it"""" }.orEmpty()}}""").get("id").asText()
                .also { created("$of/notice-posting", """{"postedAt":"${Instant.now()}","coSignatoryPartyId":"${owners[0]}","photoHash":"${"3f".repeat(32)}"}""") }
        }
        jdbc.update("UPDATE assembly.assembly SET scheduled_at = now() WHERE id = ?::uuid", id)
        signedIn(owners[1]) { created("$of/proxies", """{"agentPartyId":"${owners[0]}","agentKind":"OWNER","scope":"WHOLE_AGENDA","form":"WRITTEN"}""") }
        signedIn(manager) {
            created("$of/attendance", """{"attendeePartyId":"${owners[0]}","channel":"IN_PERSON"}""")
            assertThat(created("$of/sittings", "{}").get("quorumMet").asBoolean()).isTrue()                  // 75% present
        }
        return Meeting(entranceId, of, item, manager, owners, unit, absenteeEligible)
    }

    /** A vote sent under [key] — a fresh one each time unless the test replays one; null sends none. */
    private fun vote(m: Meeting, owner: UUID, choice: String, correction: String? = null, item: String = m.item, key: String? = UUID.randomUUID().toString()): ResultActions =
        mvc.perform(
            post("${m.base}/agenda/$item/votes", """{"ownerPartyId":"$owner","choice":"$choice"${correction?.let { ""","correction":"$it"""" }.orEmpty()}}""")
                .also { request -> key?.let { request.header("Idempotency-Key", it) } },
        )

    private fun rows(m: Meeting) = jdbc.queryForList("SELECT id, party_id, weight, choice, channel, reverses, correction FROM assembly.vote WHERE agenda_item_id = ?::uuid ORDER BY cast_at, id", m.item)

    @Test
    fun `PM-ORG-005 a vote weighs the owner's title share of the unit's ideal parts - in person or by proxy, once, and only for an owner present`() {
        val m = opened()
        val (ana, boris, vera) = m.owners
        signedIn(m.manager) {
            vote(m, ana, "FOR").andExpect(status().isCreated)
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].weight").value("50")).andExpect(jsonPath("$[0].channel").value("IN_PERSON"))
                .andExpect(jsonPath("$[0].unitId").value(m.unit.toString())).andExpect(jsonPath("$[0].sessionNo").value(1))
                .andExpect(jsonPath("$[0].recordedBy").value(m.manager.toString()))
            vote(m, boris, "AGAINST").andExpect(status().isCreated)
                .andExpect(jsonPath("$[0].weight").value("25")).andExpect(jsonPath("$[0].channel").value("PROXY"))   // brought by Ana's presence
            vote(m, vera, "FOR").andExpect(status().isBadRequest)                                                    // not present: no vote
            vote(m, ana, "AGAINST").andExpect(status().isConflict)                                                    // once — a second is a correction
            vote(m, ana, "MAYBE").andExpect(status().isBadRequest)
            // Vera arrives, and votes against: half the unit for, half against — they cancel out
            created("${m.base}/attendance", """{"attendeePartyId":"$vera","channel":"IN_PERSON"}""")
            vote(m, vera, "AGAINST").andExpect(status().isCreated).andExpect(jsonPath("$[0].weight").value("25"))
        }
        // what was cast is the unit's ideal parts, each owner counted once by their share
        fun cast(choice: String?) = rows(m).filter { choice == null || it["choice"] == choice }.sumOf { it["weight"] as java.math.BigDecimal }.stripTrailingZeros().toPlainString()
        assertThat(listOf(cast("FOR"), cast("AGAINST"), cast(null))).containsExactly("50", "50", "100")
        assertThatThrownBy {
            jdbc.update(
                "INSERT INTO assembly.vote (id, entrance_id, assembly_id, agenda_item_id, session_no, party_id, unit_id, weight, choice, channel, cast_at, recorded_by, login_issuer, login_subject) " +
                    "SELECT gen_random_uuid(), entrance_id, assembly_id, agenda_item_id, session_no, party_id, unit_id, weight, 'AGAINST', channel, now(), recorded_by, login_issuer, login_subject FROM assembly.vote WHERE party_id = ?",
                ana,
            )
        }.isInstanceOf(DataIntegrityViolationException::class.java).hasMessageContaining("vote_first_once")
    }

    @Test
    fun `PM-VOTE-014 a vote is never edited - a correction is a new row that reverses it and says why, and the table refuses an update or a delete`() {
        val m = opened()
        val ana = m.owners[0]
        val first = signedIn(m.manager) { json.readTree(vote(m, ana, "FOR").andExpect(status().isCreated).andReturn().response.contentAsString)[0] }
        signedIn(m.manager) {
            vote(m, ana, "FOR", correction = "  ").andExpect(status().isConflict)                                      // a correction says why
            vote(m, m.owners[1], "FOR", correction = "грешка").andExpect(status().isBadRequest)                       // nothing of Boris's to correct
            vote(m, ana, "AGAINST", correction = "вдигна ръка против, записано погрешно").andExpect(status().isCreated)
                .andExpect(jsonPath("$[0].reverses").value(first.get("id").asText()))
                .andExpect(jsonPath("$[0].correction").value("вдигна ръка против, записано погрешно"))
                .andExpect(jsonPath("$[0].weight").value("50"))
            vote(m, ana, "ABSTAIN", correction = "отново поправено").andExpect(status().isCreated)                    // the correction is reversed in its turn
        }
        val kept = rows(m)
        assertThat(kept.map { it["choice"] }).containsExactly("FOR", "AGAINST", "ABSTAIN")
        assertThat(listOf(kept[1]["reverses"], kept[2]["reverses"])).containsExactly(UUID.fromString(first.get("id").asText()), kept[1]["id"])
        // nothing is edited or removed, whoever asks the database
        assertThat(jdbc.queryForObject("SELECT has_table_privilege('domuvai_scoped', 'assembly.vote', 'UPDATE')", Boolean::class.java)).isFalse()   // a request holds no UPDATE
        assertThat(jdbc.update("UPDATE assembly.vote SET choice = 'FOR' WHERE party_id = ?", ana)).isZero()
        assertThat(jdbc.update("DELETE FROM assembly.vote WHERE party_id = ?", ana)).isZero()
        assertThat(rows(m)).isEqualTo(kept)
        // a row is reversed once; a correction names what it reverses, and a first vote names no correction
        val copy = "INSERT INTO assembly.vote (id, entrance_id, assembly_id, agenda_item_id, session_no, party_id, unit_id, weight, choice, channel, cast_at, reverses, correction, recorded_by, login_issuer, login_subject) " +
            "SELECT gen_random_uuid(), entrance_id, assembly_id, agenda_item_id, session_no, party_id, unit_id, weight, 'FOR', channel, now(), %s, %s, recorded_by, login_issuer, login_subject FROM assembly.vote WHERE id = ?::uuid"
        assertThatThrownBy { jdbc.update(copy.format("?::uuid", "'двойно'"), first.get("id").asText(), first.get("id").asText()) }
            .isInstanceOf(DataIntegrityViolationException::class.java).hasMessageContaining("vote_reversed_once")
        assertThatThrownBy { jdbc.update(copy.format("NULL", "'без обръщане'"), first.get("id").asText()) }
            .isInstanceOf(DataIntegrityViolationException::class.java).hasMessageContaining("vote_correction_says_why")
    }

    @Test
    fun `PM-SEC-010 a new vote correction is stored sealed, never in plaintext`() {
        val m = opened()
        val ana = m.owners[0]
        signedIn(m.manager) {
            vote(m, ana, "FOR").andExpect(status().isCreated)
            vote(m, ana, "AGAINST", correction = "Иван вдигна ръка против").andExpect(status().isCreated)
        }
        val rows = jdbc.queryForList("SELECT correction, correction_sealed FROM assembly.vote WHERE agenda_item_id = ?::uuid ORDER BY cast_at, id", m.item)
        assertThat(rows.map { it["correction"] }).containsOnlyNulls()
        assertThat(rows[0]["correction_sealed"]).isNull()
        assertThat(String(rows[1]["correction_sealed"] as ByteArray, Charsets.UTF_8)).doesNotContain("Иван", "против")
    }

    @Test
    fun `PM-SEC-010 a new custodian of a protocol's original is stored sealed, never in plaintext`() {
        val m = opened()
        signedIn(m.manager) {
            mvc.perform(post("${m.base}/protocol-archive", """{"location":"шкаф в офиса","custodian":"Иван Иванов"}""").header("Idempotency-Key", UUID.randomUUID().toString()))
                .andExpect(status().isCreated).andExpect(jsonPath("$.custodian").value("Иван Иванов"))
            mvc.perform(MockMvcRequestBuilders.get("${m.base}/protocol-archive").with(jwt().jwt { it.subject("login-${m.manager}").issuer(realm) }))
                .andExpect(status().isOk).andExpect(jsonPath("$.current.custodian").value("Иван Иванов"))
        }
        val row = jdbc.queryForMap("SELECT custodian, custodian_sealed FROM assembly.protocol_archive WHERE entrance_id = ?", m.entranceId)
        assertThat(row["custodian"]).isNull()
        assertThat(String(row["custodian_sealed"] as ByteArray, Charsets.UTF_8)).doesNotContain("Иван", "Иванов")
    }

    @Test
    fun `PM-VOTE-001 a vote goes on an item of this assembly's agenda, at its opened sitting - an item of another, or none, is a 404, and before the sitting opens a 409`() {
        val m = opened()
        val other = opened()
        signedIn(m.manager) {
            // an item of another assembly of the same entrance, convened by the same manager
            val later = ordinaryMeetingAt(60)
            val sibling = created(m.base.substringBeforeLast("/"), """{"convenedAs":"BM","scheduledAt":"$later","place":"двора","mode":"IN_PERSON","urgent":false}""").get("id").asText()
            val itsItem = created("${m.base.substringBeforeLast("/")}/$sibling/agenda", """{"text":"Друго","itemType":"GENERAL"}""").get("id").asText()
            vote(m, m.owners[0], "FOR", item = itsItem).andExpect(status().isNotFound)
            vote(m, m.owners[0], "FOR", item = other.item).andExpect(status().isNotFound)
            vote(m, m.owners[0], "FOR", item = UUID.randomUUID().toString()).andExpect(status().isNotFound)
        }
        // an assembly whose sitting has not opened takes no vote
        jdbc.update("UPDATE assembly.assembly SET status = 'NOTICED' WHERE id = ?::uuid", m.base.substringAfterLast("/"))
        signedIn(m.manager) { vote(m, m.owners[0], "FOR").andExpect(status().isConflict) }
        assertThat(rows(m)).isEmpty()
        // the item named carries the majority it was bound to on the agenda
        val bound = json.readTree(mvc.perform(get(m.base)).andReturn().response.contentAsString).get("agenda")[0].get("majorityRuleId").asText()
        assertThat(bound).startsWith("GENERAL@")
    }

    @Test
    fun `PM-SEC-001 a vote is recorded by whoever runs the assembly - an owner, another office and a stranger are a 403 naming the rule, and nothing is recorded`() {
        val m = opened()
        val controller = person()
        jdbc.update(
            sofiaDated("INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (gen_random_uuid(), ?, 'CTL', ?, current_date - 30, current_date + 300)"),
            m.entranceId, controller,
        )
        for (who in listOf(m.owners[0], m.owners[1], controller, person())) {
            signedIn(who) { vote(m, m.owners[0], "FOR").andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001")) }
        }
        vote(m, m.owners[0], "FOR").andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001"))   // nobody signed in records nothing
        assertThat(rows(m)).isEmpty()
    }

    @Test
    fun `PM-SYS-014 replaying a queued vote twice records one vote - the same key and request answer with the votes first made, also once the item has closed`() {
        val m = opened()
        val (ana, boris) = m.owners
        val queued = UUID.randomUUID().toString()
        fun ids(result: ResultActions) = json.readTree(result.andExpect(status().isCreated).andReturn().response.contentAsString).map { it.get("id").asText() }
        val first = signedIn(m.manager) { ids(vote(m, ana, "FOR", key = queued)) }
        signedIn(m.manager) {
            repeat(2) { assertThat(ids(vote(m, ana, "FOR", key = queued))).isEqualTo(first) }                       // the queue replayed twice: one vote
            vote(m, ana, "AGAINST", key = queued).andExpect(status().isConflict)                                    // the same key for another request
            vote(m, boris, "FOR", key = queued).andExpect(status().isConflict)
            vote(m, ana, "FOR", key = "  ").andExpect(status().isBadRequest)                                       // a vote carries a key
            vote(m, ana, "FOR", key = null).andExpect(status().isBadRequest)
            // a correction queued under its own key is replayed as one reversal
            val fix = UUID.randomUUID().toString()
            val reversal = ids(vote(m, ana, "AGAINST", correction = "грешка", key = fix))
            assertThat(ids(vote(m, ana, "AGAINST", correction = " грешка ", key = fix))).isEqualTo(reversal)          // the why as stored
        }
        signedIn(boris) { vote(m, ana, "FOR", key = queued).andExpect(status().isForbidden) }                       // a replay is answered only to who may record it
        assertThat(rows(m).map { it["choice"] }).containsExactly("FOR", "AGAINST")
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assembly.vote_request_key WHERE entrance_id = ? AND operation IN ('RECORD_VOTE', 'ENTER_ABSENTEE_BALLOT')", Int::class.java, m.entranceId)).isEqualTo(2)
        // closed: no new vote is taken, but a replay of one already recorded is still answered with it
        signedIn(m.manager) {
            close(m).andExpect(status().isCreated)
            assertThat(ids(vote(m, ana, "FOR", key = queued))).isEqualTo(first)
            vote(m, boris, "FOR").andExpect(status().isConflict)
        }
        assertThat(rows(m)).hasSize(2)
        // the kept key is never edited or removed
        assertThat(jdbc.update("UPDATE assembly.vote_request_key SET request_hash = 'x' WHERE entrance_id = ?", m.entranceId)).isZero()
        assertThat(jdbc.update("DELETE FROM assembly.vote_request_key WHERE entrance_id = ?", m.entranceId)).isZero()
        // a key a racing request took first is refused by the table itself: one key per entrance
        assertThatThrownBy {
            jdbc.update("INSERT INTO assembly.vote_request_key (id, entrance_id, idempotency_key, operation, request_hash, kept_at) VALUES (gen_random_uuid(), ?, ?, 'RECORD_VOTE', 'x', now())", m.entranceId, queued)
        }.isInstanceOf(DataIntegrityViolationException::class.java)
    }

    @Test
    fun `PM-SYS-014 a key is kept per entrance - the same key in another entrance records that entrance's vote`() {
        val (m, other) = opened() to opened()
        val key = UUID.randomUUID().toString()
        signedIn(m.manager) { vote(m, m.owners[0], "FOR", key = key).andExpect(status().isCreated) }
        signedIn(other.manager) { vote(other, other.owners[0], "FOR", key = key).andExpect(status().isCreated) }
        assertThat(rows(m)).hasSize(1)
        assertThat(rows(other)).hasSize(1)
    }

    /** An item tagged for absentee ballots is closed with the sitting's decision to hold absentee voting on it (PM-GA-017), unless the test says. */
    private fun close(m: Meeting, key: String? = UUID.randomUUID().toString(), body: String = if (m.absentee) HELD else ""): ResultActions = mvc.perform(post("${m.base}/agenda/${m.item}/decision", body, key))

    private fun decisions(m: Meeting) = jdbc.queryForList("SELECT * FROM assembly.decision WHERE agenda_item_id = ?::uuid", m.item)

    @Test
    fun `PM-VOTE-016 closing an item stores the majority applied, the tally of the votes in effect, the sitting and the status - reproducible from its basis`() {
        val m = opened()
        val (ana, boris) = m.owners
        signedIn(m.manager) {
            vote(m, ana, "FOR").andExpect(status().isCreated)
            vote(m, boris, "FOR").andExpect(status().isCreated)
            vote(m, boris, "AGAINST", correction = "пълномощникът гласува против").andExpect(status().isCreated)    // the reversed FOR is not counted
            close(m).andExpect(status().isCreated)
                .andExpect(jsonPath("$.majorityRuleId").value("GENERAL@2009-01-01")).andExpect(jsonPath("$.denominator").value("REPRESENTED"))
                .andExpect(jsonPath("$.comparison").value("MORE_THAN")).andExpect(jsonPath("$.thresholdPct").value("50"))
                .andExpect(jsonPath("$.represented").value("75")).andExpect(jsonPath("$.sessionNo").value(1))
                .andExpect(jsonPath("$.tallyFor").value("50")).andExpect(jsonPath("$.tallyAgainst").value("25")).andExpect(jsonPath("$.tallyAbstain").value("0"))
                .andExpect(jsonPath("$.result").value("FOR 66.67% of represented (50.00% of total, 75.00% represented); threshold more than 50% of represented (GENERAL@2009-01-01) — PASSED"))
                .andExpect(jsonPath("$.outcome").value("PASSED")).andExpect(jsonPath("$.status").value("PROVISIONAL"))
                .andExpect(jsonPath("$.closedBy").value(m.manager.toString()))
        }
        val stored = decisions(m).single()
        val basis = stored["basis"] as String
        assertThat(stored["basis_hash"]).isEqualTo(java.security.MessageDigest.getInstance("SHA-256").digest(basis.toByteArray()).joinToString("") { "%02x".format(it) })
        assertThat(listOf(stored["law_version"], stored["engine_version"], (stored["session_no"] as Number).toInt())).containsExactly(zues.law.CATALOGUE_VERSION, zues.law.ENGINE_VERSION, 1)
        // every vote in effect, and only those, is in the basis by its id
        val inEffect = jdbc.queryForList("SELECT id FROM assembly.vote v WHERE agenda_item_id = ?::uuid AND NOT EXISTS (SELECT 1 FROM assembly.vote r WHERE r.reverses = v.id)", UUID::class.java, m.item)
        val counted = basis.lines().drop(1).filterNot { it.startsWith("present ") }
        assertThat(counted.map { it.substringAfterLast(" by ") }).containsExactlyInAnyOrderElementsOf(inEffect.map { it.toString() })
        assertThat(counted).hasSize(2).anyMatch { it.startsWith("$boris ${m.unit} 25 AGAINST") }
        assertThat(jdbc.update("UPDATE assembly.decision SET outcome = 'NOT_PASSED' WHERE agenda_item_id = ?::uuid", m.item)).isZero()
        assertThat(jdbc.update("DELETE FROM assembly.decision WHERE agenda_item_id = ?::uuid", m.item)).isZero()
        assertThat(decisions(m).single()["basis_hash"]).isEqualTo(stored["basis_hash"])
    }

    @Test
    fun `PM-VOTE-006 an expulsion is closed without the respondent's ideal parts, on both sides - their own FOR counts for nothing`() {
        val m = opened(itemType = "EXPULSION", respondent = 0)
        val (ana, boris) = m.owners                       // ana, the respondent, holds a half; boris a quarter
        assertThat(jdbc.queryForObject("SELECT respondent_party_id FROM assembly.agenda_item WHERE id = ?::uuid", UUID::class.java, m.item)).isEqualTo(ana)
        signedIn(m.manager) {
            vote(m, ana, "FOR").andExpect(status().isCreated)
            vote(m, boris, "FOR").andExpect(status().isCreated)
            // counted with ana's half, 75 of 100 would pass; without it, 25 of the 50 left is 50%
            close(m).andExpect(status().isCreated)
                .andExpect(jsonPath("$.majorityRuleId").value("EXPULSION@2026-09-03")).andExpect(jsonPath("$.denominator").value("TOTAL"))
                .andExpect(jsonPath("$.tallyFor").value("25")).andExpect(jsonPath("$.outcome").value("NOT_PASSED"))
                .andExpect(jsonPath("$.result").value(org.hamcrest.Matchers.containsString("FOR 50.00% of total (25.00% of total, 75.00% represented), the respondent's 50.00% excluded from both sides (PM-VOTE-006)")))
        }
    }

    @Test
    fun `PM-SEC-010 a new necessary_reason is stored sealed, never in plaintext`() {
        val m = opened(itemType = "MAJOR_REPAIR", necessary = "покривът тече в два апартамента")
        val row = jdbc.queryForMap("SELECT necessary_reason, necessary_reason_sealed FROM assembly.agenda_item WHERE id = ?::uuid", m.item)
        assertThat(row["necessary_reason"]).isNull()
        assertThat(String(row["necessary_reason_sealed"] as ByteArray, Charsets.UTF_8)).doesNotContain("покривът")
    }

    @Test
    fun `PM-VOTE-008 a vote rejecting a NECESSARY work order is flagged unlawful and blocked from becoming a decision - the item stays open`() {
        val m = opened(itemType = "MAJOR_REPAIR", necessary = "покривът тече в два апартамента")
        val (ana, boris) = m.owners
        signedIn(m.manager) {
            read(m.base).andExpect(jsonPath("$.agenda[0].necessaryReason").value("покривът тече в два апартамента"))
            vote(m, ana, "FOR").andExpect(status().isCreated)
            vote(m, boris, "AGAINST").andExpect(status().isCreated)
            // 50 of all 100 is short of the works majority: refused, and nothing is stored
            close(m).andExpect(status().isConflict)
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("a necessary and urgent expense cannot be refused (PM-VOTE-008)")))
            assertThat(decisions(m)).isEmpty()
            // the item is still open: a vote is still corrected on it, and a tally that passes closes it as any other
            vote(m, boris, "FOR", correction = "размисли").andExpect(status().isCreated)
            close(m).andExpect(status().isCreated).andExpect(jsonPath("$.outcome").value("PASSED")).andExpect(jsonPath("$.majorityRuleId").value(org.hamcrest.Matchers.startsWith("MAJOR_REPAIR@")))
        }
        assertThat(decisions(m)).hasSize(1)
        // the table holds the mark to a works item with a reason in words, whatever writes it
        assertThatThrownBy { jdbc.update("UPDATE assembly.agenda_item SET necessary_reason = ' ' WHERE id = ?::uuid", m.item) }.isInstanceOf(DataIntegrityViolationException::class.java)
        assertThatThrownBy { jdbc.update("UPDATE assembly.agenda_item SET item_type = 'GENERAL' WHERE id = ?::uuid", m.item) }.isInstanceOf(DataIntegrityViolationException::class.java)
    }

    @Test
    fun `PM-VOTE-015 an owner in arrears casts a ballot that is counted - debt does not disable it`() {
        val m = opened()
        val (ana) = m.owners
        val journal = UUID.randomUUID()
        jdbc.update(       // the unit owes 18,000 since May: one balanced journal, unpaid
            "INSERT INTO money.posting (id, entrance_id, journal_id, account, unit_id, amount_minor, value_date, acting_user_issuer, acting_user_id) VALUES " +
                "(gen_random_uuid(), ?, ?, 'RECEIVABLE', ?, 18000, DATE '2026-05-01', 'https://id.example.test', 'fixture'), (gen_random_uuid(), ?, ?, 'INCOME:MANAGEMENT', NULL, -18000, DATE '2026-05-01', 'https://id.example.test', 'fixture')",
            m.entranceId, journal, m.unit, m.entranceId, journal,
        )
        assertThat(jdbc.queryForObject("SELECT sum(amount_minor) FROM money.posting WHERE unit_id = ? AND account = 'RECEIVABLE'", Long::class.java, m.unit)).isEqualTo(18_000L)
        signedIn(m.manager) {
            vote(m, ana, "FOR").andExpect(status().isCreated)
            close(m).andExpect(status().isCreated).andExpect(jsonPath("$.tallyFor").value("50"))
        }
    }

    @Test
    fun `PM-VOTE-014 once an item is closed no vote on it is taken or corrected, and it is closed once`() {
        val m = opened()
        val (ana, boris) = m.owners
        signedIn(m.manager) {
            vote(m, ana, "AGAINST").andExpect(status().isCreated)
            close(m).andExpect(status().isCreated).andExpect(jsonPath("$.outcome").value("NOT_PASSED"))
            vote(m, boris, "FOR").andExpect(status().isConflict)
            vote(m, ana, "FOR", correction = "късно").andExpect(status().isConflict)
            close(m).andExpect(status().isConflict)
        }
        assertThat(rows(m)).hasSize(1)
        assertThat(decisions(m)).hasSize(1)
    }

    @Test
    fun `PM-VOTE-011 a late arrival's vote counts against the represented share re-weighed at the close - the opened sitting keeps the share it was weighed on`() {
        val m = opened()
        val vera = m.owners[2]
        signedIn(m.manager) {
            vote(m, m.owners[0], "FOR").andExpect(status().isCreated)
            created("${m.base}/attendance", """{"attendeePartyId":"$vera","channel":"IN_PERSON"}""")        // Vera arrives after the opening
            vote(m, vera, "FOR").andExpect(status().isCreated)
            close(m).andExpect(status().isCreated)
                .andExpect(jsonPath("$.represented").value("100")).andExpect(jsonPath("$.tallyFor").value("75"))
                .andExpect(jsonPath("$.result").value("FOR 75.00% of represented (75.00% of total, 100.00% represented); threshold more than 50% of represented (GENERAL@2009-01-01) — PASSED"))
        }
        val basis = decisions(m).single()["basis"] as String
        assertThat(basis.lines().first()).contains(", 100 represented at the close: ")
        assertThat(basis.lines().filter { it.startsWith("present ") }.map { it.split(" ")[1] }).containsExactlyInAnyOrderElementsOf(m.owners.map { it.toString() })
        assertThat(jdbc.queryForObject("SELECT represented FROM assembly.session WHERE assembly_id = ?::uuid", java.math.BigDecimal::class.java, m.base.substringAfterLast("/")))
            .isEqualByComparingTo("75")
    }

    @Test
    fun `PM-VOTE-011 a close whose represented share cannot be weighed is refused, as the opening would be - nothing is stored`() {
        val m = opened()
        signedIn(m.manager) {
            vote(m, m.owners[0], "FOR").andExpect(status().isCreated)
            created("/api/registry/entrances/${m.entranceId}/units/${m.unit}/titles", """{"partyId":"${person(m.entranceId)}","titleRole":"USR","share":"1","validFrom":"2025-01-01"}""")
            close(m).andExpect(status().isConflict).andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("right of use")))
        }
        assertThat(decisions(m)).isEmpty()
    }

    @Test
    fun `PM-SEC-001 an item is closed by whoever runs the assembly - an owner, another office and a stranger are a 403 naming the rule`() {
        val m = opened()
        val controller = person()
        jdbc.update(
            sofiaDated("INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (gen_random_uuid(), ?, 'CTL', ?, current_date - 30, current_date + 300)"),
            m.entranceId, controller,
        )
        for (who in listOf(m.owners[0], controller, person())) {
            signedIn(who) { close(m).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001")) }
        }
        close(m).andExpect(status().isForbidden)
        assertThat(decisions(m)).isEmpty()
    }

    private fun read(path: String): ResultActions =
        mvc.perform(get(path).also { request -> signedInAs?.let { request.with(jwt().jwt { token -> token.subject(it).issuer(realm) }) } })

    private fun mandated(m: Meeting, body: String): UUID = person().also {
        jdbc.update(
            sofiaDated("INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (gen_random_uuid(), ?, ?, ?, current_date - 30, current_date + 300)"),
            m.entranceId, body, it,
        )
    }

    @Test
    fun `PM-VOTE-016 a closed item's decision is read back - the majority, the tally, the result line and the status, by an owner too - before the close a 404`() {
        val m = opened()
        signedIn(m.owners[2]) { read("${m.base}/agenda/${m.item}/decision").andExpect(status().isNotFound) }
        signedIn(m.manager) {
            vote(m, m.owners[0], "FOR").andExpect(status().isCreated)
            close(m).andExpect(status().isCreated)
        }
        val stored = decisions(m).single()
        signedIn(m.owners[2]) {
            read("${m.base}/agenda/${m.item}/decision").andExpect(status().isOk)
                .andExpect(jsonPath("$.id").value(stored["id"].toString())).andExpect(jsonPath("$.majorityRuleId").value("GENERAL@2009-01-01"))
                .andExpect(jsonPath("$.denominator").value("REPRESENTED")).andExpect(jsonPath("$.sessionNo").value(1))
                .andExpect(jsonPath("$.tallyFor").value("50")).andExpect(jsonPath("$.represented").value("75"))
                .andExpect(jsonPath("$.result").value("FOR 66.67% of represented (50.00% of total, 75.00% represented); threshold more than 50% of represented (GENERAL@2009-01-01) — PASSED"))
                .andExpect(jsonPath("$.status").value("PROVISIONAL")).andExpect(jsonPath("$.basisHash").value(stored["basis_hash"] as String))
                .andExpect(jsonPath("$.basis").doesNotExist())                                               // the basis names how each owner voted
            read("${m.base}/agenda/${UUID.randomUUID()}/decision").andExpect(status().isNotFound)
        }
        val elsewhere = opened()                                                                             // another entrance's closed item, asked through this one
        signedIn(elsewhere.manager) { close(elsewhere).andExpect(status().isCreated) }
        signedIn(m.owners[2]) { read("${m.base}/agenda/${elsewhere.item}/decision").andExpect(status().isNotFound) }
        signedIn(person()) { read("${m.base}/agenda/${m.item}/decision").andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001")) }
    }

    private fun postProtocol(m: Meeting, on: String, key: String? = UUID.randomUUID().toString(), place: String? = "the notice board by the lift"): ResultActions =
        mvc.perform(post("${m.base}/protocol-posting", if (place == null) """{"postedOn":"$on"}""" else """{"postedOn":"$on","place":"$place"}""", key))

    @Test
    fun `PM-GA-020 the protocol's posting is the notice - refused without the place it was posted at, entered with it, and answered with the last day to seek annulment from the law's GA_ANNULMENT_DAYS`() {
        val m = opened()
        val today = toSofiaDate(Instant.now())
        val key = UUID.randomUUID().toString()
        signedIn(m.manager) {
            postProtocol(m, today, place = null).andExpect(status().isBadRequest).andExpect(jsonPath("$.rule").value("PM-GA-020"))
            postProtocol(m, today, place = "   ").andExpect(status().isBadRequest).andExpect(jsonPath("$.rule").value("PM-GA-020"))
            postProtocol(m, today, key, " the notice board by the lift ").andExpect(status().isCreated)   // nothing was entered before it: once per assembly
                .andExpect(jsonPath("$.postedOn").value(today)).andExpect(jsonPath("$.place").value("the notice board by the lift"))
                .andExpect(jsonPath("$.annulmentCloses").value(statutoryDeadline(today, constantOn("GA_ANNULMENT_DAYS", today).value.toInt(), today)))
            reused(postProtocol(m, today, key, "the front door"))                                          // the place is part of the request
        }
        val assembly = m.base.substringAfterLast('/')
        assertThatThrownBy {                                                                              // a place entered is never blank
            jdbc.update(
                """INSERT INTO assembly.protocol_posting (id, entrance_id, assembly_id, posted_on, posted_by, login_issuer, login_subject, recorded_at, place)
                   SELECT gen_random_uuid(), entrance_id, assembly_id, posted_on, posted_by, login_issuer, login_subject, recorded_at, '  '
                   FROM assembly.protocol_posting WHERE assembly_id = ?::uuid""", assembly,
            )
        }.hasMessageContaining("protocol_posting_place_named")
        assertThat(jdbc.queryForObject("SELECT place FROM assembly.protocol_posting WHERE assembly_id = ?::uuid", String::class.java, assembly)).isEqualTo("the notice board by the lift")
        jdbc.update("UPDATE assembly.protocol_posting SET place = 'elsewhere' WHERE assembly_id = ?::uuid", assembly)       // never edited
        assertThat(jdbc.queryForObject("SELECT place FROM assembly.protocol_posting WHERE assembly_id = ?::uuid", String::class.java, assembly)).isEqualTo("the notice board by the lift")
        // a posting entered before the place was asked keeps none
        assertThat(jdbc.queryForObject("SELECT is_nullable FROM information_schema.columns WHERE table_schema = 'assembly' AND table_name = 'protocol_posting' AND column_name = 'place'", String::class.java)).isEqualTo("YES")
    }

    @Test
    fun `PM-GA-020 the posting is read back - its day and the place the notice was posted at - and no place on one entered before it was asked`() {
        val m = opened()
        val today = toSofiaDate(Instant.now())
        signedIn(m.manager) {
            postProtocol(m, today).andExpect(status().isCreated)
        }
        signedIn(m.owners[2]) {
            read("${m.base}/protocol-posting").andExpect(status().isOk)
                .andExpect(jsonPath("$.postedOn").value(today)).andExpect(jsonPath("$.place").value("the notice board by the lift"))
        }
        val earlier = opened()   // a posting as one entered before the place was asked: its row names none, its day days before it was recorded
        val before = LocalDate.parse(today).minusDays(10).toString()
        jdbc.update(
            """INSERT INTO assembly.protocol_posting (id, entrance_id, assembly_id, posted_on, posted_by, login_issuer, login_subject, recorded_at)
               VALUES (gen_random_uuid(), ?, ?::uuid, ?::date, ?, ?, 'login-earlier', now())""",
            earlier.entranceId, earlier.base.substringAfterLast('/'), before, earlier.manager, realm,
        )
        signedIn(earlier.manager) {
            read("${earlier.base}/protocol-posting").andExpect(status().isOk)
                .andExpect(jsonPath("$.postedOn").value(before)).andExpect(jsonPath("$.place").doesNotExist())
                .andExpect(jsonPath("$.annulmentCloses").value(statutoryDeadline(before, constantOn("GA_ANNULMENT_DAYS", before).value.toInt(), before)))   // from the posting's day, not today
        }
    }

    @Test
    fun `PM-GA-023 the posting is read with the last day to seek annulment - a 404 until it is entered or through another entrance, a 403 for a stranger`() {
        val m = opened()
        val other = opened()
        val today = toSofiaDate(Instant.now())
        val posting = "${m.base}/protocol-posting"
        signedIn(m.owners[2]) { read(posting).andExpect(status().isNotFound) }
        signedIn(person()) { read(posting).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001")) }   // asked before anything is read
        signedIn(m.manager) { postProtocol(m, today).andExpect(status().isCreated) }
        signedIn(m.owners[2]) {
            read(posting).andExpect(status().isOk)
                .andExpect(jsonPath("$.annulmentCloses").value(statutoryDeadline(today, constantOn("GA_ANNULMENT_DAYS", today).value.toInt(), today)))
        }
        signedIn(person()) { read(posting).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001")) }
        signedIn(other.manager) {                                                                          // their entrance, this assembly: nothing there
            read("/api/assembly/entrances/${other.entranceId}/assemblies/${m.base.substringAfterLast('/')}/protocol-posting").andExpect(status().isNotFound)
            read(posting).andExpect(status().isForbidden)
        }
    }

    @Test
    fun `PM-GA-023 the protocol's posting starts the countdown - entered once by whoever runs the assembly, never edited - and the decision reads PROVISIONAL with its final day`() {
        val m = opened()
        val today = toSofiaDate(Instant.now())
        signedIn(m.manager) {
            vote(m, m.owners[0], "FOR").andExpect(status().isCreated)
            close(m).andExpect(status().isCreated)
                .andExpect(jsonPath("$.status").value("PROVISIONAL")).andExpect(jsonPath("$.absenteeCloses").value(standing(today, null, today).absenteeCloses))
                .andExpect(jsonPath("$.protocolPostedOn").doesNotExist()).andExpect(jsonPath("$.finalOn").doesNotExist())
        }
        signedIn(m.owners[0]) { postProtocol(m, today).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001")) }
        signedIn(m.manager) {
            postProtocol(m, LocalDate.parse(today).plusDays(1).toString()).andExpect(status().isConflict)        // not a day to come
            postProtocol(m, today).andExpect(status().isCreated)
                .andExpect(jsonPath("$.annulmentCloses").value(standing(today, today, today).annulmentCloses!!))   // the posting's last day is the countdown's
            postProtocol(m, today).andExpect(status().isConflict)                                                // entered once
        }
        val expected = standing(today, today, today)
        signedIn(m.owners[2]) {
            read("${m.base}/agenda/${m.item}/decision").andExpect(status().isOk)
                .andExpect(jsonPath("$.status").value("PROVISIONAL")).andExpect(jsonPath("$.protocolPostedOn").value(today))
                .andExpect(jsonPath("$.annulmentCloses").value(expected.annulmentCloses!!)).andExpect(jsonPath("$.finalOn").value(expected.finalOn!!))
        }
        jdbc.update("UPDATE assembly.protocol_posting SET posted_on = posted_on - 60 WHERE assembly_id = ?::uuid", m.base.substringAfterLast('/'))
        jdbc.update("DELETE FROM assembly.protocol_posting WHERE assembly_id = ?::uuid", m.base.substringAfterLast('/'))
        assertThat(jdbc.queryForObject("SELECT posted_on::text FROM assembly.protocol_posting WHERE assembly_id = ?::uuid", String::class.java, m.base.substringAfterLast('/'))).isEqualTo(today)
        assertThatThrownBy { jdbc.execute("TRUNCATE assembly.protocol_posting CASCADE") }.hasMessageContaining("is not emptied")   // its execution tasks with it: refused all the same
    }

    @Test
    fun `PM-DEBT-004 a passed decision's announcement is read from the stored rows - the act none until the protocol's posting is entered, then its day and place`() {
        val m = opened()
        val today = toSofiaDate(Instant.now())
        signedIn(m.manager) {
            vote(m, m.owners[0], "FOR").andExpect(status().isCreated)
            close(m).andExpect(status().isCreated)
        }
        val id = decisions(m).single()["id"].toString()
        val unposted = checkNotNull(standing.announcement(m.entranceId, id))
        assertThat(unposted.text).isEqualTo("Ремонт на покрива")
        assertThat(unposted.takenOn.toString()).isEqualTo(today)
        assertThat(unposted.tally!!.majorityRuleId).isEqualTo(decisions(m).single()["majority_rule_id"])
        assertThat(unposted.posting).isNull()
        assertThat(standing.announcement(aside, id)).isNull()                     // another entrance's decision answers none
        signedIn(m.manager) { postProtocol(m, today).andExpect(status().isCreated) }
        val posted = checkNotNull(standing.announcement(m.entranceId, id)!!.posting)
        assertThat(posted.postedOn.toString()).isEqualTo(today)
        assertThat(posted.place).isEqualTo("the notice board by the lift")
        assertThat(posted.recordedBy).isEqualTo(m.manager)
    }

    /** A decision recorded from a paper protocol of [m]'s entrance, dated [on], stating [term] if given. */
    private fun onPaper(m: Meeting, on: String, term: String? = null): UUID = UUID.randomUUID().also {
        jdbc.update(
            """INSERT INTO assembly.paper_decision (id, entrance_id, decision_text, protocol_date, protocol_ref, archive_location, custodian, basis, basis_hash, law_version, engine_version, recorded_at, stated_term, deciding_body)
               VALUES (?, ?, 'Вноска за управление', ?::date, 'Протокол № 3', 'шкаф', 'Иван Иванов', 'basis', ?, 'v', 'e', now(), ?::date, 'GENERAL_ASSEMBLY')""",
            it, m.entranceId, on, "0".repeat(64), term,
        )
    }

    @Test
    fun `PM-GA-025 posting a paper decision's protocol opens its execution task - due on the term it states, else 14 days from the posting's day - once, none on a replay or before`() {
        val m = opened()
        val today = toSofiaDate(Instant.now())
        val stating = onPaper(m, today, "2027-03-31")
        val silent = onPaper(m, today)
        fun paperTasks(of: UUID) = jdbc.queryForList("SELECT * FROM assembly.execution_task WHERE paper_decision_id = ?", of)
        val key = UUID.randomUUID().toString()
        fun posting(of: UUID, k: String = UUID.randomUUID().toString()) =
            mvc.perform(post("/api/assembly/entrances/${m.entranceId}/paper-decisions/$of/protocol-posting", """{"postedOn":"$today","place":"the notice board"}""", k))
        assertThat(paperTasks(stating)).isEmpty()                                                         // not yet announced: no task
        signedIn(m.manager) {
            posting(stating, key).andExpect(status().isCreated)
            posting(stating, key).andExpect(status().isCreated)                                            // a replay opens no second task
            posting(stating).andExpect(status().isConflict)                                                // nor does a second posting
            posting(silent).andExpect(status().isCreated)
        }
        val stated = paperTasks(stating).single()
        val due = executionDue(today, "2027-03-31")!!
        assertThat(listOf(stated["due_on"].toString(), stated["basis"], stated["basis_hash"], stated["law_version"], stated["engine_version"]))
            .containsExactly("2027-03-31", due.basis, due.basisHash, zues.law.CATALOGUE_VERSION, zues.law.ENGINE_VERSION)
        assertThat(listOf(stated["assembly_id"], stated["decision_id"], stated["posting_id"])).containsOnlyNulls()
        assertThat(stated["paper_posting_id"]).isEqualTo(jdbc.queryForObject("SELECT id FROM assembly.paper_protocol_posting WHERE paper_decision_id = ?", UUID::class.java, stating))
        val unstated = executionDue(today, null)!!
        assertThat(paperTasks(silent).single()["due_on"].toString())
            .isEqualTo(unstated.dueOn).isEqualTo(statutoryDeadline(today, constantOn("GA_EXECUTION_DAYS", today).value.toInt(), today))
        signedIn(m.owners[2]) {
            read("/api/assembly/entrances/${m.entranceId}/execution-tasks").andExpect(status().isOk)
                .andExpect(jsonPath("$[?(@.decisionId == '$stating')].subject").value("Вноска за управление"))
                .andExpect(jsonPath("$[?(@.decisionId == '$stating')].statedTerm").value("2027-03-31"))
                .andExpect(jsonPath("$[?(@.decisionId == '$silent')].dueOn").value(unstated.dueOn))
                .andExpect(jsonPath("$[?(@.decisionId == '$silent')].assemblyId").doesNotExist())
        }
        assertThat(jdbc.update("UPDATE assembly.execution_task SET due_on = due_on + 30 WHERE paper_decision_id = ?", stating)).isZero()
        assertThatThrownBy {   // a task names exactly one decision: a sitting's or a paper one
            jdbc.update("""INSERT INTO assembly.execution_task (id, entrance_id, due_on, basis, basis_hash, law_version, engine_version, recorded_at)
                           VALUES (gen_random_uuid(), ?, ?::date, 'b', 'h', 'v', 'e', now())""", m.entranceId, today)
        }.hasMessageContaining("execution_task_of_one_decision")
    }

    @Test
    fun `PM-GA-020 a paper decision's protocol posting is entered once with its place - answered with the law's last day to seek annulment, read back, never edited`() {
        val m = opened()
        val today = toSofiaDate(Instant.now())
        val paper = onPaper(m, LocalDate.parse(today).minusDays(3).toString())
        val path = "/api/assembly/entrances/${m.entranceId}/paper-decisions/$paper/protocol-posting"
        val key = UUID.randomUUID().toString()
        val body = """{"postedOn":"$today","place":" the notice board by the lift "}"""
        signedIn(m.owners[2]) { mvc.perform(post(path, body)).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001")) }   // an owner records votes, but runs no assembly
        signedIn(m.manager) {
            mvc.perform(post(path, """{"postedOn":"$today"}""")).andExpect(status().isBadRequest).andExpect(jsonPath("$.rule").value("PM-GA-020"))
            mvc.perform(post(path, """{"postedOn":"${LocalDate.parse(today).minusDays(4)}","place":"x"}""")).andExpect(status().isConflict)   // before the protocol's date
            mvc.perform(post(path, """{"postedOn":"${LocalDate.parse(today).plusDays(1)}","place":"x"}""")).andExpect(status().isConflict)   // after today
            mvc.perform(post(path, body, key)).andExpect(status().isCreated)
                .andExpect(jsonPath("$.postedOn").value(today)).andExpect(jsonPath("$.place").value("the notice board by the lift"))
                .andExpect(jsonPath("$.annulmentCloses").value(statutoryDeadline(today, constantOn("GA_ANNULMENT_DAYS", today).value.toInt(), today)))
            mvc.perform(post(path, body, key)).andExpect(status().isCreated)                                   // the same request again: the posting it first made
            reused(mvc.perform(post(path, """{"postedOn":"$today","place":"the front door"}""", key)))
            mvc.perform(post(path, """{"postedOn":"$today","place":"the front door"}""")).andExpect(status().isConflict)   // a second posting is refused
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("entered once")))
        }
        signedIn(m.owners[2]) { read(path).andExpect(status().isOk).andExpect(jsonPath("$.place").value("the notice board by the lift")) }
        signedIn(m.manager) { read("/api/assembly/entrances/${m.entranceId}/paper-decisions/${onPaper(m, today)}/protocol-posting").andExpect(status().isNotFound) }   // none entered
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assembly.paper_protocol_posting WHERE paper_decision_id = ?", Int::class.java, paper)).isEqualTo(1)
        jdbc.update("UPDATE assembly.paper_protocol_posting SET place = 'elsewhere' WHERE paper_decision_id = ?", paper)
        jdbc.update("DELETE FROM assembly.paper_protocol_posting WHERE paper_decision_id = ?", paper)
        assertThat(jdbc.queryForObject("SELECT place FROM assembly.paper_protocol_posting WHERE paper_decision_id = ?", String::class.java, paper)).isEqualTo("the notice board by the lift")
        assertThatThrownBy { jdbc.execute("TRUNCATE assembly.paper_protocol_posting CASCADE") }.hasMessageContaining("is not emptied")   // past the execution task and notice references: refused all the same
    }

    @Test
    fun `PM-SYS-013 a paper decision's announcement carries its recorded posting act - none until the posting act is entered`() {
        val m = opened()
        val today = toSofiaDate(Instant.now())
        val paper = onPaper(m, today).toString()
        assertThat(standing.announcement(m.entranceId, paper)!!.posting).isNull()
        signedIn(m.manager) {
            mvc.perform(post("/api/assembly/entrances/${m.entranceId}/paper-decisions/$paper/protocol-posting", """{"postedOn":"$today","place":"the notice board by the lift"}"""))
                .andExpect(status().isCreated)
        }
        val act = checkNotNull(standing.announcement(m.entranceId, paper)!!.posting)
        assertThat(act.postedOn.toString()).isEqualTo(today)
        assertThat(act.place).isEqualTo("the notice board by the lift")
        assertThat(act.recordedBy).isEqualTo(m.manager)
    }

    @Test
    fun `PM-SEC-002 how each owner voted is read by the manager, the board and the controller only - an owner and a stranger are a 403 naming the rule`() {
        val m = opened()
        val (ana, boris) = m.owners
        signedIn(m.manager) {
            vote(m, ana, "FOR").andExpect(status().isCreated)
            vote(m, boris, "FOR").andExpect(status().isCreated)
            vote(m, boris, "AGAINST", correction = "пълномощникът гласува против").andExpect(status().isCreated)
        }
        val stored = rows(m)
        for (reader in listOf(m.manager, mandated(m, "MB"), mandated(m, "CTL"))) {
            signedIn(reader) {
                read("${m.base}/agenda/${m.item}/votes").andExpect(status().isOk)
                    .andExpect(jsonPath("$.length()").value(3))
                    .andExpect(jsonPath("$[*].id").value(org.hamcrest.Matchers.contains(*stored.map { it["id"].toString() }.toTypedArray())))
                    .andExpect(jsonPath("$[2].ownerPartyId").value(boris.toString())).andExpect(jsonPath("$[2].choice").value("AGAINST"))
                    .andExpect(jsonPath("$[2].reverses").value(stored[1]["id"].toString())).andExpect(jsonPath("$[2].correction").value("пълномощникът гласува против"))
                    .andExpect(jsonPath("$[*].inEffect").value(org.hamcrest.Matchers.contains(true, false, true)))
            }
        }
        for (who in listOf(ana, boris, m.owners[2], person())) {
            signedIn(who) { read("${m.base}/agenda/${m.item}/votes").andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-002")) }
        }
        val elsewhere = opened()                                                                             // another entrance's votes, asked through this one
        signedIn(elsewhere.manager) { vote(elsewhere, elsewhere.owners[0], "FOR").andExpect(status().isCreated) }
        signedIn(m.manager) {
            read("${m.base}/agenda/${UUID.randomUUID()}/votes").andExpect(status().isNotFound)
            read("${m.base}/agenda/${elsewhere.item}/votes").andExpect(status().isNotFound)
        }
    }

    @Test
    fun `PM-SEC-004 every read of how each owner voted is entered - served or refused, who and when - and no role deletes an entry`() {
        val m = opened()
        signedIn(m.manager) { vote(m, m.owners[0], "FOR").andExpect(status().isCreated) }
        val entries = { jdbc.queryForList("SELECT actor, login_subject, agenda_item_id, outcome, rule_id, at FROM assembly.vote_read WHERE entrance_id = ?::uuid ORDER BY at, id", m.entranceId) }
        assertThat(entries()).isEmpty()                                                                      // recording a vote reads nothing
        val stranger = person()
        signedIn(m.manager) { read("${m.base}/agenda/${m.item}/votes").andExpect(status().isOk) }
        signedIn(m.owners[1]) { read("${m.base}/agenda/${m.item}/votes").andExpect(status().isForbidden) }
        signedIn(stranger) { read("${m.base}/agenda/${m.item}/votes").andExpect(status().isForbidden) }
        signedIn(m.manager) { read("${m.base}/agenda/${UUID.randomUUID()}/votes").andExpect(status().isNotFound) }   // nothing there, nothing served, nothing entered
        val unknown = UUID.randomUUID()
        signedIn(stranger) { read("${m.base}/agenda/$unknown/votes").andExpect(status().isForbidden) }       // refused before anything is looked up: entered as asked
        read("${m.base}/agenda/${m.item}/votes").andExpect(status().isOk)                                   // sign-in switched off: given to nobody, and entered so
        val log = entries()
        assertThat(log.map { listOf(it["actor"], it["login_subject"], it["agenda_item_id"], it["outcome"], it["rule_id"]) }).containsExactly(
            listOf(m.manager, "login-${m.manager}", UUID.fromString(m.item), "SERVED", "PM-SEC-001"),
            listOf(m.owners[1], "login-${m.owners[1]}", UUID.fromString(m.item), "REFUSED", "PM-SEC-002"),
            listOf(stranger, "login-$stranger", UUID.fromString(m.item), "REFUSED", "PM-SEC-002"),
            listOf(stranger, "login-$stranger", unknown, "REFUSED", "PM-SEC-002"),
            listOf(null, null, UUID.fromString(m.item), "OPEN", null),
        )
        assertThat(log.map { it["at"] as java.sql.Timestamp }).allSatisfy { assertThat(it.toInstant()).isBetween(Instant.now().minusSeconds(60), Instant.now()) }
        assertThat(jdbc.update("UPDATE assembly.vote_read SET outcome = 'REFUSED', rule_id = 'PM-SEC-002' WHERE entrance_id = ?::uuid", m.entranceId)).isZero()
        assertThat(jdbc.update("DELETE FROM assembly.vote_read WHERE entrance_id = ?::uuid", m.entranceId)).isZero()
        assertThatThrownBy { jdbc.execute("TRUNCATE assembly.vote_read") }.isInstanceOf(DataIntegrityViolationException::class.java)
        assertThat(entries()).isEqualTo(log)
    }

    @Test
    fun `PM-SEC-004 every read of the minutes is entered - served or refused, who and when - and no role changes or deletes an entry`() {
        val m = opened()
        val minutes = "${m.base}/minutes"
        val entries = { jdbc.queryForList("SELECT actor, login_subject, assembly_id::text, outcome, rule_id FROM assembly.minutes_read WHERE entrance_id = ?::uuid ORDER BY at, id", m.entranceId) }
        val id = m.base.substringAfterLast('/')
        signedIn(m.manager) {
            read(minutes).andExpect(status().isOk).andExpect(jsonPath("$.place").value("фоайето")).andExpect(jsonPath("$.representedPct").value("75"))
                .andExpect(jsonPath("$.attendance[0].attendeePartyId").value(m.owners[0].toString())).andExpect(jsonPath("$.attendance[0].idealParts").value("75"))
        }
        signedIn(m.owners[1]) { read(minutes).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-002")) }
        signedIn(m.manager) { read("${m.base.substringBeforeLast('/')}/${UUID.randomUUID()}/minutes").andExpect(status().isNotFound) }   // nothing there, nothing entered
        read(minutes).andExpect(status().isOk)                                                               // sign-in switched off: given to nobody, and entered so
        val log = entries()
        assertThat(log.map { listOf(it["actor"], it["login_subject"], it["assembly_id"], it["outcome"], it["rule_id"]) }).containsExactly(
            listOf(m.manager, "login-${m.manager}", id, "SERVED", "PM-SEC-001"),
            listOf(m.owners[1], "login-${m.owners[1]}", id, "REFUSED", "PM-SEC-002"),
            listOf(null, null, id, "OPEN", null),
        )
        assertThat(jdbc.update("UPDATE assembly.minutes_read SET outcome = 'REFUSED', rule_id = 'PM-SEC-002' WHERE entrance_id = ?::uuid", m.entranceId)).isZero()
        assertThat(jdbc.update("DELETE FROM assembly.minutes_read WHERE entrance_id = ?::uuid", m.entranceId)).isZero()
        assertThatThrownBy { jdbc.execute("TRUNCATE assembly.minutes_read") }.isInstanceOf(DataIntegrityViolationException::class.java)
        assertThat(entries()).isEqualTo(log)
    }

    @Test
    fun `PM-GA-026 the notice the posting act kept, the protocol and the extract carry the agenda as stored, typed nowhere else`() {
        val m = opened()
        signedIn(m.manager) { close(m).andExpect(status().isCreated) }
        val stated = signedIn(m.manager) { json.readTree(read(m.base).andExpect(status().isOk).andReturn().response.contentAsString) }.get("notice").get("posting").get("statedAgenda").asText()
        val papers = signedIn(m.manager) { json.readTree(read("${m.base}/minutes/documents").andExpect(status().isOk).andReturn().response.contentAsString) }
        assertThat(papers.get("notice").asText()).endsWith("Дневен ред:\n$stated")
        assertThat(papers.get("protocol").asText()).contains("Дневен ред:\n$stated\nПрисъствали:")
        assertThat(papers.get("ballots").map { it.get("agendaItemId").asText() }).containsExactly(m.item)
        assertThat(papers.get("extracts").single().get("text").asText()).contains("По точка $stated")
        signedIn(m.owners[1]) { read("${m.base}/minutes/documents").andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-002")) }
    }

    private val scan = "ab".repeat(32)

    /** A ballot sent under [key] — a fresh one each time unless the test replays one; null sends none. */
    private fun ballot(m: Meeting, owner: UUID, received: String, signature: String = "HANDWRITTEN", hash: String = scan, choice: String = "FOR", key: String? = UUID.randomUUID().toString(), attached: String? = null): ResultActions =
        mvc.perform(
            post("${m.base}/agenda/${m.item}/absentee-ballots", """{"ownerPartyId":"$owner","choice":"$choice","signature":"$signature","documentRef":"декларация 1","documentSha256":"$hash","receivedOn":"$received"${attached?.let { ",\"qes\":$it" }.orEmpty()}}""")
                .also { request -> key?.let { request.header("Idempotency-Key", it) } },
        )

    private fun ballotIds(result: ResultActions) = json.readTree(result.andExpect(status().isCreated).andReturn().response.contentAsString).map { it.get("id").asText() }

    private fun ballotRows(m: Meeting) = jdbc.queryForList("SELECT id::text, party_id, choice, request_key_id FROM assembly.absentee_ballot WHERE agenda_item_id = ?::uuid ORDER BY id", m.item)

    @Test
    fun `PM-SYS-014 replaying a queued absentee ballot twice enters it once - the same key and request answer with the rows first made, also once the window has closed`() {
        val today = toSofiaDate(Instant.now())
        val m = opened(absenteeEligible = true)
        val absent = m.owners[2]
        val queued = UUID.randomUUID().toString()
        signedIn(m.manager) { close(m).andExpect(status().isCreated) }
        val first = signedIn(m.manager) { ballotIds(ballot(m, absent, today, key = queued)) }
        signedIn(m.manager) { repeat(2) { assertThat(ballotIds(ballot(m, absent, today, key = queued))).isEqualTo(first) } }       // the queue replayed twice: one ballot
        assertThat(ballotRows(m).map { it["id"] }).isEqualTo(first)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assembly.vote_request_key WHERE entrance_id = ? AND operation IN ('RECORD_VOTE', 'ENTER_ABSENTEE_BALLOT')", Int::class.java, m.entranceId)).isEqualTo(1)
        signedIn(m.manager) {
            ballot(m, absent, today).andExpect(status().isConflict)                                          // another key: this owner's ballot is entered
            clock.by = Duration.ofDays(12)                                                                    // day 7 is over
            assertThat(ballotIds(ballot(m, absent, today, key = queued))).isEqualTo(first)                    // the replay is still answered with what it made
            ballot(m, absent, today).andExpect(status().isConflict)
        }
        assertThat(ballotRows(m)).hasSize(1)
    }

    @Test
    fun `PM-SYS-014 an absentee ballot's key is refused for another request or operation, and a ballot without a key is a 400`() {
        val today = toSofiaDate(Instant.now())
        val m = opened(absenteeEligible = true)
        val absent = m.owners[2]
        val k = UUID.randomUUID().toString()
        signedIn(m.manager) {
            ballot(m, absent, today, key = null).andExpect(status().isBadRequest)
            ballot(m, absent, today, key = "  ").andExpect(status().isBadRequest)
            vote(m, m.owners[0], "FOR", key = k).andExpect(status().isCreated)                               // k was kept for a vote
            close(m).andExpect(status().isCreated)
            ballot(m, absent, today, key = k).andExpect(status().isConflict)                                  // the same key for another operation
            assertThat(ballotRows(m)).isEmpty()
            assertThat(jdbc.queryForObject("SELECT count(*) FROM assembly.vote_request_key WHERE entrance_id = ? AND operation IN ('RECORD_VOTE', 'ENTER_ABSENTEE_BALLOT')", Int::class.java, m.entranceId)).isEqualTo(1)   // a refused ballot keeps no key
            val q = UUID.randomUUID().toString()
            ballot(m, absent, today, key = q).andExpect(status().isCreated)
            ballot(m, absent, today, choice = "AGAINST", key = q).andExpect(status().isConflict)             // the same key for another request
            ballot(m, absent, today, hash = "cd".repeat(32), key = q).andExpect(status().isConflict)
        }
        assertThat(ballotRows(m)).hasSize(1)
    }

    @Test
    fun `PM-VOTE-014 a replayed absentee ballot adds no row and edits none - its rows name the key, which is never changed or removed`() {
        val today = toSofiaDate(Instant.now())
        val m = opened(absenteeEligible = true)
        val queued = UUID.randomUUID().toString()
        signedIn(m.manager) { close(m).andExpect(status().isCreated) }
        signedIn(m.manager) { repeat(2) { ballotIds(ballot(m, m.owners[2], today, key = queued)) } }
        val kept = jdbc.queryForObject("SELECT id FROM assembly.vote_request_key WHERE entrance_id = ? AND idempotency_key = ?", UUID::class.java, m.entranceId, queued)
        assertThat(jdbc.queryForObject("SELECT operation FROM assembly.vote_request_key WHERE id = ?", String::class.java, kept)).isEqualTo("ENTER_ABSENTEE_BALLOT")
        assertThat(ballotRows(m).single()["request_key_id"]).isEqualTo(kept)
        assertThat(jdbc.update("UPDATE assembly.absentee_ballot SET request_key_id = NULL WHERE agenda_item_id = ?::uuid", m.item)).isZero()
        assertThat(jdbc.update("UPDATE assembly.vote_request_key SET request_hash = 'x' WHERE id = ?", kept)).isZero()
        assertThat(jdbc.update("DELETE FROM assembly.vote_request_key WHERE id = ?", kept)).isZero()
        assertThat(ballotRows(m).single()["request_key_id"]).isEqualTo(kept)
    }

    @Test
    fun `PM-SEC-001 a replayed absentee ballot is answered only to whoever may enter it - the policy is asked before the key is looked up`() {
        val today = toSofiaDate(Instant.now())
        val m = opened(absenteeEligible = true)
        val queued = UUID.randomUUID().toString()
        signedIn(m.manager) { close(m).andExpect(status().isCreated) }
        signedIn(m.manager) { ballot(m, m.owners[2], today, key = queued).andExpect(status().isCreated) }
        for (who in listOf(m.owners[2], m.owners[0], person())) {
            signedIn(who) { ballot(m, m.owners[2], today, key = queued).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001")) }
        }
        ballot(m, m.owners[2], today, key = queued).andExpect(status().isForbidden)                          // nobody signed in
        assertThat(ballotRows(m)).hasSize(1)
    }

    @Test
    fun `PM-GA-017 only an item tagged ABSENTEE_ELIGIBLE accepts an absent owner's ballot, after its sitting closes - once, weighed by their share, never edited`() {
        val today = toSofiaDate(Instant.now())
        val untagged = opened()
        signedIn(untagged.manager) {
            close(untagged).andExpect(status().isCreated)
            ballot(untagged, untagged.owners[2], today).andExpect(status().isConflict)                       // not tagged
        }
        val m = opened(absenteeEligible = true)
        val absent = m.owners[2]
        signedIn(m.manager) {
            ballot(m, absent, today).andExpect(status().isConflict)                                          // the item is not closed yet
            close(m).andExpect(status().isCreated)
            ballot(m, m.owners[1], today).andExpect(status().isBadRequest)                                   // represented by proxy at the sitting
            ballot(m, absent, LocalDate.parse(today).plusDays(1).toString()).andExpect(status().isBadRequest) // not received yet
            ballot(m, absent, today).andExpect(status().isCreated)
                .andExpect(jsonPath("$[0].weight").value("25")).andExpect(jsonPath("$[0].choice").value("FOR")).andExpect(jsonPath("$[0].signature").value("HANDWRITTEN"))
            ballot(m, absent, today).andExpect(status().isConflict)                                          // entered once
        }
        val item = m.item
        jdbc.update("UPDATE assembly.absentee_ballot SET choice = 'AGAINST' WHERE agenda_item_id = ?::uuid", item)
        jdbc.update("DELETE FROM assembly.absentee_ballot WHERE agenda_item_id = ?::uuid", item)
        assertThat(jdbc.queryForList("SELECT choice, weight FROM assembly.absentee_ballot WHERE agenda_item_id = ?::uuid", item).single()["choice"]).isEqualTo("FOR")
        assertThatThrownBy { jdbc.execute("TRUNCATE assembly.absentee_ballot") }.isInstanceOf(DataIntegrityViolationException::class.java)
    }

    @Test
    fun `PM-GA-018 an absentee ballot is a signed declaration entered by whoever runs the assembly - the owner's own click is a 403, a QES a 409, no hash a 400`() {
        val today = toSofiaDate(Instant.now())
        val m = opened(absenteeEligible = true)
        signedIn(m.manager) { close(m).andExpect(status().isCreated) }
        signedIn(m.owners[2]) { ballot(m, m.owners[2], today).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001")) }
        signedIn(m.manager) {
            ballot(m, m.owners[2], today, signature = "QES").andExpect(status().isConflict)
            ballot(m, m.owners[2], today, signature = "CLICK").andExpect(status().isBadRequest)
            ballot(m, m.owners[2], today, hash = "").andExpect(status().isBadRequest)
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assembly.absentee_ballot WHERE agenda_item_id = ?::uuid", Long::class.java, m.item)).isZero()
    }

    @Test
    fun `PM-GA-018 a QES ballot is entered over the generated document's hash, its validation kept beside it - a signature not qualified is a 409 naming the rule`() {
        val today = toSofiaDate(Instant.now())
        val m = opened(absenteeEligible = true)
        val absent = m.owners[2]
        signedIn(m.manager) { close(m).andExpect(status().isCreated) }
        val sha = signedIn(m.manager) {
            json.readTree(read("${m.base}/agenda/${m.item}/absentee-ballots/document?ownerPartyId=$absent&choice=FOR").andExpect(status().isOk).andReturn().response.contentAsString)
        }.get("sha256").asText()
        signedIn(absent) { read("${m.base}/agenda/${m.item}/absentee-ballots/document?ownerPartyId=$absent&choice=FOR").andExpect(status().isForbidden) }
        val artefact = "signed by the owner".toByteArray()
        val attached = """{"signature":"${java.util.Base64.getEncoder().encodeToString(artefact)}","nameMatchConfirmed":true}"""
        org.mockito.Mockito.`when`(qes.provider).thenReturn("test-double")
        org.mockito.Mockito.`when`(qes.validate(artefact)).thenReturn(zues.app.evidence.QesValidation(sha, false, true, true, Instant.now(), "Иван Петров"))
        signedIn(m.manager) {
            ballot(m, absent, today, signature = "QES", hash = sha, attached = attached).andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-GA-018"))
            ballot(m, absent, today, signature = "QES", hash = sha).andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-GA-018"))   // a portal entry, no QES attached
        }
        assertThat(ballotRows(m)).isEmpty()
        org.mockito.Mockito.`when`(qes.validate(artefact)).thenReturn(zues.app.evidence.QesValidation(sha, true, true, true, Instant.now(), "Мария Петрова"))
        signedIn(m.manager) {                                                                                   // the certificate names another person
            ballot(m, absent, today, signature = "QES", hash = sha, attached = attached).andExpect(status().isConflict)
                .andExpect(jsonPath("$.rule").value("PM-GA-018")).andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("not the owner's name of record")))
        }
        assertThat(ballotRows(m)).isEmpty()
        org.mockito.Mockito.`when`(qes.validate(artefact)).thenReturn(zues.app.evidence.QesValidation(sha, true, true, true, Instant.now(), "Иван Петров"))
        // validate-only: the name before the confirmation, each call in the book's access log, nothing recorded (PM-GA-018, PM-SEC-004)
        fun named() = jdbc.queryForObject("SELECT count(*) FROM registry.book_access WHERE kind = 'PARTY_NAMES' AND actor = ?::uuid", Long::class.java, m.manager)!!
        fun validation(hash: String) = mvc.perform(
            post("${m.base}/agenda/${m.item}/absentee-ballots/validation", """{"ownerPartyId":"$absent","choice":"FOR","documentSha256":"$hash","receivedOn":"$today","qesSignature":"${java.util.Base64.getEncoder().encodeToString(artefact)}"}"""),
        )
        val before = named()
        signedIn(m.manager) {
            validation(sha).andExpect(status().isOk).andExpect(jsonPath("$.signerName").value("Иван Петров")).andExpect(jsonPath("$.provider").value("test-double")).andExpect(jsonPath("$.acceptable").value(true))
            validation("ab".repeat(32)).andExpect(status().isOk).andExpect(jsonPath("$.acceptable").value(false)).andExpect(jsonPath("$.checks[0].passed").value(false))
        }
        signedIn(absent) { validation(sha).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001")) }
        assertThat(named()).isEqualTo(before + 2)
        assertThat(ballotRows(m)).isEmpty()
        signedIn(m.manager) {
            ballot(m, absent, today, signature = "QES", hash = sha, attached = attached).andExpect(status().isCreated)
                .andExpect(jsonPath("$[0].signature").value("QES")).andExpect(jsonPath("$[0].qesProvider").value("test-double"))
        }
        val row = jdbc.queryForMap("SELECT signature, document_sha256, qes_signed_hash, qes_signature_sha256, qes_qualified, qes_trusted_list_issuer, qes_certificate_valid, qes_name_matched, qes_document_version FROM assembly.absentee_ballot WHERE agenda_item_id = ?::uuid", m.item)
        assertThat(row["qes_signed_hash"]).isEqualTo(sha).isEqualTo(row["document_sha256"])
        assertThat(row["qes_signature_sha256"]).isEqualTo(MessageDigest.getInstance("SHA-256").digest(artefact).joinToString("") { "%02x".format(it) })
        assertThat(listOf(row["qes_qualified"], row["qes_trusted_list_issuer"], row["qes_certificate_valid"], row["qes_name_matched"])).containsOnly(true)
        assertThat(row["qes_document_version"]).isEqualTo(BALLOT_TEMPLATE)
    }

    @Test
    fun `PM-GA-018 the table refuses a QES ballot missing any one piece of its validation evidence - a CHECK that NULL would pass`() {
        val today = toSofiaDate(Instant.now())
        val m = opened(absenteeEligible = true)
        signedIn(m.manager) { close(m).andExpect(status().isCreated) }
        signedIn(m.manager) { ballot(m, m.owners[2], today).andExpect(status().isCreated) }                   // a handwritten row to copy the rest from
        val evidence = listOf(
            "qes_provider" to "'test-double'", "qes_signed_hash" to "document_sha256", "qes_signature_sha256" to "document_sha256", "qes_qualified" to "true",
            "qes_trusted_list_issuer" to "true", "qes_certificate_valid" to "true", "qes_signed_at" to "now()", "qes_name_matched" to "true", "qes_document_version" to "'$BALLOT_TEMPLATE'",
        )
        fun insert(nulled: String?) = jdbc.update(
            "INSERT INTO assembly.absentee_ballot (id, entrance_id, assembly_id, agenda_item_id, party_id, unit_id, weight, choice, signature, document_ref, document_sha256, received_on, recorded_by, login_issuer, login_subject, recorded_at, " +
                evidence.joinToString { it.first } + ") SELECT gen_random_uuid(), entrance_id, assembly_id, agenda_item_id, party_id, gen_random_uuid(), 1, 'FOR', 'QES', 'x', document_sha256, received_on, recorded_by, login_issuer, login_subject, now(), " +
                evidence.joinToString { (column, value) -> if (column == nulled) "NULL" else value } + " FROM assembly.absentee_ballot WHERE agenda_item_id = ?::uuid AND signature = 'HANDWRITTEN'",
            m.item,
        )
        for ((column, _) in evidence) {
            assertThatThrownBy { insert(column) }.describedAs(column).isInstanceOf(DataIntegrityViolationException::class.java)
        }
        assertThat(insert(null)).isEqualTo(1)                                                                   // with all of it, the same row goes in: the CHECK fired on the NULL
        assertThatThrownBy {                                                                                    // and a handwritten row carries none of it
            jdbc.update("INSERT INTO assembly.absentee_ballot (id, entrance_id, assembly_id, agenda_item_id, party_id, unit_id, weight, choice, signature, document_ref, document_sha256, received_on, recorded_by, login_issuer, login_subject, recorded_at, qes_provider) SELECT gen_random_uuid(), entrance_id, assembly_id, agenda_item_id, party_id, gen_random_uuid(), 1, 'FOR', 'HANDWRITTEN', 'x', document_sha256, received_on, recorded_by, login_issuer, login_subject, now(), 'test-double' FROM assembly.absentee_ballot WHERE agenda_item_id = ?::uuid AND signature = 'HANDWRITTEN'", m.item)
        }.isInstanceOf(DataIntegrityViolationException::class.java)
    }

    private fun ballots(m: Meeting, item: String = m.item): ResultActions = read("${m.base}/agenda/$item/absentee-ballots")

    /** An item tagged for absent owners and closed, with the third owner's ballot entered by the manager. */
    private fun ballotted(): Meeting = opened(absenteeEligible = true).also { m ->
        signedIn(m.manager) {
            close(m).andExpect(status().isCreated)
            ballot(m, m.owners[2], toSofiaDate(Instant.now()), choice = "AGAINST").andExpect(status().isCreated)
        }
    }

    @Test
    fun `PM-SEC-002 how an absent owner voted is read by the manager and the board - an owner, the ballot's own included, and a stranger are a 403 naming the rule`() {
        val m = ballotted()
        val (ana, boris, absent) = m.owners
        val stored = jdbc.queryForObject("SELECT id::text FROM assembly.absentee_ballot WHERE agenda_item_id = ?::uuid", String::class.java, m.item)
        for (reader in listOf(m.manager, mandated(m, "MB"))) {
            signedIn(reader) {
                ballots(m).andExpect(status().isOk).andExpect(jsonPath("$.length()").value(1))
                    .andExpect(jsonPath("$[0].id").value(stored)).andExpect(jsonPath("$[0].ownerPartyId").value(absent.toString()))
                    .andExpect(jsonPath("$[0].choice").value("AGAINST")).andExpect(jsonPath("$[0].weight").value("25"))
            }
        }
        for (who in listOf(absent, ana, boris, person())) {
            signedIn(who) {
                ballots(m).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-002"))
                    .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("AGAINST"))))
            }
        }
    }

    @Test
    fun `PM-SEC-001 the ballots are read entrance by entrance - another entrance's manager is a 403, its item asked through this one a 404`() {
        val m = ballotted()
        val elsewhere = ballotted()
        signedIn(elsewhere.manager) { ballots(m).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-002")) }
        signedIn(m.manager) {
            ballots(m, elsewhere.item).andExpect(status().isNotFound)
            ballots(m, UUID.randomUUID().toString()).andExpect(status().isNotFound)
        }
    }

    @Test
    fun `PM-GOV-008 the controller reads the absentee ballots and enters none`() {
        val m = ballotted()
        signedIn(mandated(m, "CTL")) {
            ballots(m).andExpect(status().isOk).andExpect(jsonPath("$[0].ownerPartyId").value(m.owners[2].toString()))
            ballot(m, m.owners[2], toSofiaDate(Instant.now())).andExpect(status().isForbidden)
        }
    }

    @Test
    fun `PM-SEC-004 every read of the absentee ballots is entered, apart from the votes' - served or refused, who and when - and an item not there enters nothing`() {
        val m = ballotted()
        val stranger = person()
        val entries = { jdbc.queryForList("SELECT actor, login_subject, agenda_item_id, read_of, outcome, rule_id, at FROM assembly.vote_read WHERE entrance_id = ?::uuid ORDER BY at, id", m.entranceId) }
        assertThat(entries()).isEmpty()                                                                      // entering a ballot reads nothing
        signedIn(m.manager) {
            ballots(m).andExpect(status().isOk)
            read("${m.base}/agenda/${m.item}/votes").andExpect(status().isOk)                                // the votes' read names the votes
        }
        signedIn(m.owners[2]) { ballots(m).andExpect(status().isForbidden) }                                 // their own ballot: refused, and entered so
        signedIn(m.manager) { ballots(m, UUID.randomUUID().toString()).andExpect(status().isNotFound) }      // nothing there, nothing served, nothing entered
        val unknown = UUID.randomUUID()
        signedIn(stranger) { ballots(m, unknown.toString()).andExpect(status().isForbidden) }                // refused before anything is looked up: entered as asked
        ballots(m).andExpect(status().isOk)                                                                  // sign-in switched off: given to nobody, and entered so
        val log = entries()
        assertThat(log.map { listOf(it["actor"], it["login_subject"], it["agenda_item_id"], it["read_of"], it["outcome"], it["rule_id"]) }).containsExactly(
            listOf(m.manager, "login-${m.manager}", UUID.fromString(m.item), "ABSENTEE_BALLOTS", "SERVED", "PM-SEC-001"),
            listOf(m.manager, "login-${m.manager}", UUID.fromString(m.item), "VOTES", "SERVED", "PM-SEC-001"),
            listOf(m.owners[2], "login-${m.owners[2]}", UUID.fromString(m.item), "ABSENTEE_BALLOTS", "REFUSED", "PM-SEC-002"),
            listOf(stranger, "login-$stranger", unknown, "ABSENTEE_BALLOTS", "REFUSED", "PM-SEC-002"),
            listOf(null, null, UUID.fromString(m.item), "ABSENTEE_BALLOTS", "OPEN", null),
        )
        assertThat(log.map { it["at"] as java.sql.Timestamp }).allSatisfy { assertThat(it.toInstant()).isBetween(Instant.now().minusSeconds(60), Instant.now()) }
    }

    private fun merge(m: Meeting, key: String? = UUID.randomUUID().toString()): ResultActions = mvc.perform(post("${m.base}/agenda/${m.item}/absentee-merge", "", key))

    @Test
    fun `PM-VOTE-013 the absentee ballots are merged after day 7 into a decision superseding the provisional one - once, never edited, and only then FINAL`() {
        val today = toSofiaDate(Instant.now())
        val m = opened(absenteeEligible = true)
        signedIn(m.manager) {
            vote(m, m.owners[0], "FOR").andExpect(status().isCreated)           // 50% for, the proxy's 25% votes AGAINST
            vote(m, m.owners[1], "AGAINST").andExpect(status().isCreated)
            close(m).andExpect(status().isCreated).andExpect(jsonPath("$.outcome").value("NOT_PASSED"))    // 50 of all the parts: not 51 (MAJOR_REPAIR, TOTAL)
            postProtocol(m, today).andExpect(status().isCreated)
            ballot(m, m.owners[2], today, choice = "FOR").andExpect(status().isCreated)
            merge(m).andExpect(status().isConflict)                                    // day 7 is not over
        }
        clock.by = Duration.ofDays(12)
        signedIn(m.owners[0]) { merge(m).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001")) }
        val provisional = decisions(m).single()["id"].toString()
        signedIn(m.manager) {
            merge(m).andExpect(status().isCreated)
                .andExpect(jsonPath("$.supersedes").value(provisional)).andExpect(jsonPath("$.represented").value("100"))
                .andExpect(jsonPath("$.tallyFor").value("75")).andExpect(jsonPath("$.tallyAgainst").value("25"))
                .andExpect(jsonPath("$.outcome").value("PASSED")).andExpect(jsonPath("$.result").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("NOT PASSED"))))   // 75 of 100: the ballot turns it
                .andExpect(jsonPath("$.mergedBy").value(m.manager.toString()))
                .andExpect(jsonPath("$.status").value("PROVISIONAL")).andExpect(jsonPath("$.finalOn").isNotEmpty)
            merge(m).andExpect(status().isConflict)                                    // once
        }
        val row = jdbc.queryForMap("SELECT * FROM assembly.merged_decision WHERE agenda_item_id = ?::uuid", m.item)
        val basis = row["basis"].toString()
        assertThat(basis).contains("supersedes $provisional ${decisions(m).single()["basis_hash"]}").contains("absentee ${m.owners[2]}")
        assertThat(row["basis_hash"]).isEqualTo(MessageDigest.getInstance("SHA-256").digest(basis.toByteArray()).joinToString("") { "%02x".format(it) })
        assertThat(decisions(m).single()["outcome"]).isEqualTo("NOT_PASSED")                   // the provisional one stays as it was
        jdbc.update("UPDATE assembly.merged_decision SET outcome = 'NOT_PASSED' WHERE agenda_item_id = ?::uuid", m.item)
        jdbc.update("DELETE FROM assembly.merged_decision WHERE agenda_item_id = ?::uuid", m.item)
        assertThat(jdbc.queryForList("SELECT outcome FROM assembly.merged_decision WHERE agenda_item_id = ?::uuid", m.item).single()["outcome"]).isEqualTo("PASSED")
        assertThatThrownBy { jdbc.execute("TRUNCATE assembly.merged_decision") }.isInstanceOf(DataIntegrityViolationException::class.java)
        clock.by = Duration.ofDays(45)
        signedIn(m.manager) { read("${m.base}/agenda/${m.item}/decision").andExpect(jsonPath("$.status").value("FINAL")).andExpect(jsonPath("$.supersedes").value(provisional)) }
    }

    @Test
    fun `PM-GA-017 absent owners vote only where the sitting decided to hold absentee voting on the item and the minutes record it - otherwise a 409 naming the rule`() {
        val today = toSofiaDate(Instant.now())
        val untagged = opened()
        signedIn(untagged.manager) {
            close(untagged, body = HELD).andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-GA-017"))   // tagging any other item is refused
            assertThat(decisions(untagged)).isEmpty()
        }
        val notHeld = opened(absenteeEligible = true)
        signedIn(notHeld.manager) {
            close(notHeld, body = "").andExpect(status().isCreated).andExpect(jsonPath("$.absenteeHeld").value(false))   // tagged, but the sitting did not decide to hold it
            ballot(notHeld, notHeld.owners[2], today).andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-GA-017"))
            read("${notHeld.base}/minutes").andExpect(jsonPath("$.agenda[0].decision.absenteeHeld").value(false))
            postProtocol(notHeld, today).andExpect(status().isCreated)
        }
        assertThat(ballotRows(notHeld)).isEmpty()
        val held = opened(absenteeEligible = true)
        signedIn(held.manager) {
            close(held).andExpect(status().isCreated).andExpect(jsonPath("$.absenteeHeld").value(true))
            read("${held.base}/minutes").andExpect(jsonPath("$.agenda[0].decision.absenteeHeld").value(true))
            read("${held.base}/minutes/documents").andExpect(jsonPath("$.protocol").value(org.hamcrest.Matchers.containsString("неприсъствено гласуване")))
            ballot(held, held.owners[2], today).andExpect(status().isCreated)                                 // recorded: the ballot is entered
        }
        assertThat(jdbc.queryForObject("SELECT basis FROM assembly.decision WHERE agenda_item_id = ?::uuid", String::class.java, held.item)).contains("absentee voting held")
        assertThat(jdbc.update("UPDATE assembly.decision SET absentee_held = true WHERE agenda_item_id = ?::uuid", notHeld.item)).isZero()   // never edited in later
        clock.by = Duration.ofDays(45)
        signedIn(notHeld.manager) {
            merge(notHeld).andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-GA-017"))       // nothing to merge
            read("${notHeld.base}/agenda/${notHeld.item}/decision").andExpect(jsonPath("$.status").value("FINAL"))   // awaits no ballot
        }
    }

    @Test
    fun `PM-GA-017 an eligible item not merged stays PROVISIONAL past the 30 days - an untagged item has nothing to merge`() {
        val today = toSofiaDate(Instant.now())
        val m = opened(absenteeEligible = true)
        val untagged = opened()
        signedIn(m.manager) { close(m).andExpect(status().isCreated); postProtocol(m, today).andExpect(status().isCreated) }
        signedIn(untagged.manager) { close(untagged).andExpect(status().isCreated) }
        clock.by = Duration.ofDays(45)
        signedIn(m.manager) {
            read("${m.base}/agenda/${m.item}/decision").andExpect(jsonPath("$.status").value("PROVISIONAL")).andExpect(jsonPath("$.finalOn").doesNotExist())
            merge(m).andExpect(status().isCreated).andExpect(jsonPath("$.represented").value("75")).andExpect(jsonPath("$.status").value("FINAL"))   // no ballot: merged all the same
        }
        signedIn(untagged.manager) { merge(untagged).andExpect(status().isConflict) }
    }

    /** A 409 saying the Idempotency-Key was used for another request — not the act's own refusal. */
    private fun reused(result: ResultActions) =
        result.andExpect(status().isConflict).andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("Idempotency-Key")))

    private fun answer(result: ResultActions): JsonNode = json.readTree(result.andReturn().response.contentAsString)

    private fun keyRow(m: Meeting, key: String) =
        jdbc.queryForList("SELECT id::text, operation FROM assembly.vote_request_key WHERE entrance_id = ? AND idempotency_key = ?", m.entranceId, key)

    @Test
    fun `PM-SYS-014 replaying an item's close with its key answers the decision the first made - one decision, and a new key for a closed item is still the 409`() {
        val m = opened()
        val key = UUID.randomUUID().toString()
        signedIn(m.manager) {
            vote(m, m.owners[0], "FOR").andExpect(status().isCreated)
            val first = answer(close(m, key).andExpect(status().isCreated))
            val again = answer(close(m, key).andExpect(status().isCreated))        // the answer was lost, the form sent again
            assertThat(again).isEqualTo(first)
            val refused = UUID.randomUUID().toString()
            close(m, refused).andExpect(status().isConflict)                       // another key: the item is closed (PM-VOTE-014), and no key is kept
            assertThat(keyRow(m, refused)).isEmpty()
        }
        val row = decisions(m).single()
        assertThat(keyRow(m, key).single()["operation"]).isEqualTo("CLOSE_ITEM")
        assertThat(row["request_key_id"].toString()).isEqualTo(keyRow(m, key).single()["id"])
    }

    @Test
    fun `PM-SYS-014 an item's close key is refused for another request or operation, answered only to whoever runs the assembly, and one without an Idempotency-Key is a 400`() {
        val m = opened()
        val key = UUID.randomUUID().toString()
        val today = toSofiaDate(Instant.now())
        signedIn(m.manager) {
            vote(m, m.owners[0], "FOR").andExpect(status().isCreated)
            close(m, " ").andExpect(status().isBadRequest)                         // a blank key, said once the policy has been asked
            close(m, null).andExpect(status().isBadRequest)
            postProtocol(m, today, key).andExpect(status().isCreated)
            reused(close(m, key))                                                  // the key of a posting, not of a close
            assertThat(decisions(m)).isEmpty()
            close(m, key.reversed()).andExpect(status().isCreated)
            reused(vote(m, m.owners[1], "FOR", key = key.reversed()))              // the key of a close, not of a vote
        }
        signedIn(m.owners[0]) {
            close(m, key.reversed()).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001"))   // a replay is answered to who runs the assembly only
            close(m, " ").andExpect(status().isForbidden)                          // the policy is asked before the key
        }
        assertThat(decisions(m)).hasSize(1)
    }

    @Test
    fun `PM-SYS-014 replaying the absentee merge with its key answers the merge the first made - one merge, a refused merge keeps no key, and a new key is still the 409`() {
        val today = toSofiaDate(Instant.now())
        val m = opened(absenteeEligible = true)
        val key = UUID.randomUUID().toString()
        signedIn(m.manager) {
            vote(m, m.owners[0], "FOR").andExpect(status().isCreated)
            close(m).andExpect(status().isCreated)
            postProtocol(m, today).andExpect(status().isCreated)
            merge(m, key).andExpect(status().isConflict)                           // day 7 is not over: nothing merged, nothing kept
        }
        assertThat(keyRow(m, key)).isEmpty()
        clock.by = Duration.ofDays(12)
        signedIn(m.manager) {
            merge(m, null).andExpect(status().isBadRequest)
            val first = answer(merge(m, key).andExpect(status().isCreated))
            val again = answer(merge(m, key).andExpect(status().isCreated))        // the answer was lost, the form sent again
            assertThat(again).isEqualTo(first)
            assertThat(first.get("supersedes").asText()).isEqualTo(decisions(m).single()["id"].toString())
            merge(m).andExpect(status().isConflict)                                // another key: merged once (PM-VOTE-013)
            reused(close(m, key))                                                  // the key of a merge, not of a close
        }
        signedIn(m.owners[0]) { merge(m, key).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001")) }
        val row = jdbc.queryForMap("SELECT id::text, request_key_id::text FROM assembly.merged_decision WHERE agenda_item_id = ?::uuid", m.item)
        assertThat(keyRow(m, key).single()["operation"]).isEqualTo("MERGE_ABSENTEE")
        assertThat(row["request_key_id"]).isEqualTo(keyRow(m, key).single()["id"])
    }

    @Test
    fun `PM-SYS-014 replaying the protocol's posting with its key answers the posting the first made - one posting, and the same key for another day or a new key is a 409`() {
        val m = opened()
        val today = toSofiaDate(Instant.now())
        val key = UUID.randomUUID().toString()
        lateinit var first: JsonNode
        val refusing = UUID.randomUUID().toString()
        signedIn(m.manager) {
            postProtocol(m, LocalDate.parse(today).plusDays(1).toString(), refusing).andExpect(status().isConflict)   // a day to come: refused, no key kept
            postProtocol(m, today, " ").andExpect(status().isBadRequest)
            postProtocol(m, today, null).andExpect(status().isBadRequest)
            first = answer(postProtocol(m, today, key).andExpect(status().isCreated))
            val again = answer(postProtocol(m, today, key).andExpect(status().isCreated))   // the answer was lost, the form sent again
            assertThat(again).isEqualTo(first)
            reused(postProtocol(m, LocalDate.parse(today).minusDays(1).toString(), key))   // the key of another day
            postProtocol(m, today, UUID.randomUUID().toString()).andExpect(status().isConflict).andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Idempotency-Key"))))
            postProtocol(m, today).andExpect(status().isConflict)                  // another key: entered once (PM-GA-023)
            reused(close(m, key))                                                  // the key of a posting, not of a close
        }
        signedIn(m.owners[0]) { postProtocol(m, today, key).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001")) }
        val row = jdbc.queryForMap("SELECT id::text, request_key_id::text FROM assembly.protocol_posting WHERE assembly_id = ?::uuid", m.base.substringAfterLast('/'))
        assertThat(keyRow(m, refusing)).isEmpty()
        assertThat(row["id"]).isEqualTo(first.get("id").asText())
        assertThat(keyRow(m, key).single()["operation"]).isEqualTo("POST_PROTOCOL")
        assertThat(row["request_key_id"]).isEqualTo(keyRow(m, key).single()["id"])
    }

    @Test
    fun `PM-FUND-006 an item closed with a spending mark keeps it - purpose and ceiling, part of the request, never edited - and the port answers it once passed`() {
        val m = opened()
        val key = UUID.randomUUID().toString()
        val mark = """{"spending":{"purpose":"WORKS","ceilingMinor":1250000}}"""
        signedIn(m.manager) {
            vote(m, m.owners[0], "FOR").andExpect(status().isCreated)
            close(m, key, mark).andExpect(status().isCreated).andExpect(jsonPath("$.outcome").value("PASSED")).andExpect(jsonPath("$.spending.purpose").value("WORKS")).andExpect(jsonPath("$.spending.ceilingMinor").value(1250000))
            close(m, key, mark).andExpect(status().isCreated)                                                          // a replay stores nothing more
            close(m, key, """{"spending":{"purpose":"WORKS","ceilingMinor":2500000}}""").andExpect(status().isConflict)   // another mark is another request
        }
        val stored = decisions(m).single()
        assertThat(stored["spending_purpose"] to stored["spending_ceiling_minor"]).isEqualTo("WORKS" to 1_250_000L)
        assertThat(jdbc.update("UPDATE assembly.decision SET spending_ceiling_minor = NULL WHERE agenda_item_id = ?::uuid", m.item)).isZero()
        assertThat(standing.spending(m.entranceId, stored["id"].toString())).isEqualTo(SpendingMark(SpendingPurpose.WORKS, 1_250_000, stored["id"].toString()))
    }

    @Test
    fun `PM-DEBT-010 an item closed with a remission mark keeps it - each unit and its ceiling, part of the request, never edited - and the port answers it once passed`() {
        val m = opened()
        val key = UUID.randomUUID().toString()
        val unit = UUID.randomUUID()
        val mark = """{"remission":{"units":[{"unitId":"$unit","ceilingMinor":30000}]}}"""
        signedIn(m.manager) {
            vote(m, m.owners[0], "FOR").andExpect(status().isCreated)
            close(m, key, mark).andExpect(status().isCreated).andExpect(jsonPath("$.remission.units[0].unitId").value(unit.toString()))
                .andExpect(jsonPath("$.remission.units[0].ceilingMinor").value(30000))
            close(m, key, mark).andExpect(status().isCreated)                                                                    // a replay stores nothing more
            close(m, key, """{"remission":{"units":[{"unitId":"$unit"}]}}""").andExpect(status().isConflict)                   // another mark is another request
        }
        val id = decisions(m).single()["id"].toString()
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assembly.remission_mark WHERE decision_id = ?::uuid", Int::class.java, id)).isEqualTo(1)
        assertThatThrownBy { jdbc.update("UPDATE assembly.remission_mark SET ceiling_minor = NULL WHERE decision_id = ?::uuid", id) }.isInstanceOf(DataIntegrityViolationException::class.java)
        assertThat(standing.remission(m.entranceId, id)).isEqualTo(RemissionMark(listOf(RemittedUnit(unit, 30_000)), id))
    }

    @Test
    fun `PM-VOTE-009 an item closed with a standing authorisation keeps it - cap and last valid day, part of the request, never edited - and the port answers it once final`() {
        val m = opened()
        val key = UUID.randomUUID().toString()
        val mark = """{"standingAuthorisation":{"capMinor":500000,"validUntil":"2999-12-31"}}"""
        signedIn(m.manager) {
            close(m, UUID.randomUUID().toString(), """{"standingAuthorisation":{"capMinor":500000,"validUntil":"2000-01-01"}}""").andExpect(status().isBadRequest)   // lapsed before it is taken
            close(m, UUID.randomUUID().toString(), """{"standingAuthorisation":{"validUntil":"2999-12-31"}}""").andExpect(status().isBadRequest)              // no cap
            vote(m, m.owners[0], "FOR").andExpect(status().isCreated)
            close(m, key, mark).andExpect(status().isCreated).andExpect(jsonPath("$.standingAuthorisation.capMinor").value(500000))
                .andExpect(jsonPath("$.standingAuthorisation.validUntil").value("2999-12-31")).andExpect(jsonPath("$.standingAuthorisation.decisionId").doesNotExist())
            close(m, key, mark).andExpect(status().isCreated)                                                                                  // a replay stores nothing more
            close(m, key, """{"standingAuthorisation":{"capMinor":600000,"validUntil":"2999-12-31"}}""").andExpect(status().isConflict)      // another cap is another request
        }
        val id = decisions(m).single()["id"].toString()
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assembly.standing_authorisation WHERE decision_id = ?::uuid", Int::class.java, id)).isEqualTo(1)
        for (change in listOf("UPDATE assembly.standing_authorisation SET cap_minor = 1", "DELETE FROM assembly.standing_authorisation", "TRUNCATE assembly.standing_authorisation"))
            assertThatThrownBy { jdbc.execute(change) }.describedAs(change).isInstanceOf(DataIntegrityViolationException::class.java)
        val taken = LocalDate.parse(toSofiaDate(clock.instant()))
        assertThat(standing.standingAuthorisation(m.entranceId, id)).isNull()                     // PROVISIONAL: no protocol posted
        signedIn(m.manager) { postProtocol(m, taken.toString()).andExpect(status().isCreated) }
        assertThat(standing.standingAuthorisation(m.entranceId, id)).isNull()                     // still PROVISIONAL while annulment may be sought
        assertThat(standing.standingAuthorisations(m.entranceId, taken)).isEmpty()
        clock.by = Duration.ofDays(45)
        val finalDay = LocalDate.parse(toSofiaDate(clock.instant()))
        val answered = checkNotNull(standing.standingAuthorisation(m.entranceId, id))
        assertThat(answered.capMinor to answered.validUntil).isEqualTo(500_000L to LocalDate.parse("2999-12-31"))
        assertThat(answered.decisionId).isEqualTo(id)
        assertThat(answered.takenOn).isEqualTo(taken)
        assertThat(standing.standingAuthorisations(m.entranceId, finalDay)).containsExactly(answered)
        assertThat(standing.standingAuthorisations(m.entranceId, taken.minusDays(1))).isEmpty()
    }

    /** A money write as nobody — sign-in off, as `registered` does — under a fresh Idempotency-Key. */
    private fun asNobody(path: String, body: String): ResultActions = mvc.perform(
        MockMvcRequestBuilders.post(path).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content(body),
    )

    @Test
    fun `PM-FUND-007 a ceiling is summed over the sitting decision's id and its absentee merge's - a split across the two that passes it is refused`() {
        val today = toSofiaDate(Instant.now())
        val m = opened(absenteeEligible = true)
        signedIn(m.manager) {
            vote(m, m.owners[0], "FOR").andExpect(status().isCreated)
            vote(m, m.owners[1], "FOR").andExpect(status().isCreated)            // 75 of all the parts: passes at the sitting (MAJOR_REPAIR, TOTAL)
            close(m, body = """{"spending":{"purpose":"WORKS","ceilingMinor":30000},"absenteeHeld":true}""").andExpect(status().isCreated).andExpect(jsonPath("$.outcome").value("PASSED"))
            postProtocol(m, today).andExpect(status().isCreated)
            ballot(m, m.owners[2], today, choice = "FOR").andExpect(status().isCreated)
        }
        clock.by = Duration.ofDays(12)
        val sitting = decisions(m).single()["id"].toString()
        signedIn(m.manager) { merge(m).andExpect(status().isCreated).andExpect(jsonPath("$.outcome").value("PASSED")) }
        val merged = jdbc.queryForObject("SELECT id::text FROM assembly.merged_decision WHERE agenda_item_id = ?::uuid", String::class.java, m.item)
        assertThat(standing.spending(m.entranceId, merged)?.decisionId).isEqualTo(sitting)          // one decision under either id (PM-VOTE-013)

        val money = "/api/money/entrances/${m.entranceId}"
        val iban = "BG80BNBG${"%014d".format(System.nanoTime() % 100_000_000_000_000)}"
        asNobody("$money/fund-accounts", """{"iban":"$iban","purpose":"REPAIR_RENEWAL","holderName":"Управител","holderKind":"ASSOCIATION","holderPartyId":"${m.manager}"}""")
            .andExpect(status().isCreated)
        asNobody("$money/payments", """{"unitId":"${m.unit}","amountMinor":90000,"valueDate":"$today","receivedInto":"REPAIR_RENEWAL"}""").andExpect(status().isCreated)
        fun disburse(amount: Long, cited: String) = asNobody("$money/fund/disbursements", """{"amountMinor":$amount,"purpose":"WORKS","decisionId":"$cited"}""")
        disburse(20_000, sitting).andExpect(status().isCreated)
        disburse(10_001, merged).andExpect(status().isConflict)                                     // 20000 + 10001 > 30000, split across the two ids
        disburse(10_000, merged).andExpect(status().isCreated).andExpect(jsonPath("$.decisionId").value(merged))   // the id it cited is kept
        disburse(1, sitting).andExpect(status().isConflict)
    }

    private fun tasks(m: Meeting) = jdbc.queryForList("SELECT * FROM assembly.execution_task WHERE assembly_id = ?::uuid", m.base.substringAfterLast('/'))

    @Test
    fun `PM-GA-025 posting the protocol opens the adopted decision's execution task - due on the term it states, with its basis and versions - none before, none on a replay, never edited`() {
        val m = opened()
        val today = toSofiaDate(Instant.now())
        val key = UUID.randomUUID().toString()
        signedIn(m.manager) {
            vote(m, m.owners[0], "FOR").andExpect(status().isCreated)
            close(m, body = """{"statedTerm":"2027-03-31"}""").andExpect(status().isCreated)
        }
        assertThat(decisions(m).single()["stated_term"].toString()).isEqualTo("2027-03-31")
        assertThat(tasks(m)).isEmpty()                                                                    // not yet announced: no task
        signedIn(m.owners[2]) { read("/api/assembly/entrances/${m.entranceId}/execution-tasks").andExpect(status().isOk).andExpect(jsonPath("$.length()").value(0)) }
        signedIn(m.manager) {
            postProtocol(m, today, key).andExpect(status().isCreated)
            postProtocol(m, today, key).andExpect(status().isCreated)                                     // a replay opens no second task
        }
        val task = tasks(m).single()
        val due = executionDue(today, "2027-03-31")!!
        assertThat(listOf(task["due_on"].toString(), task["basis"], task["basis_hash"], task["law_version"], task["engine_version"]))
            .containsExactly("2027-03-31", due.basis, due.basisHash, zues.law.CATALOGUE_VERSION, zues.law.ENGINE_VERSION)
        assertThat(task["decision_id"]).isEqualTo(decisions(m).single()["id"])
        signedIn(m.owners[2]) {
            read("/api/assembly/entrances/${m.entranceId}/execution-tasks").andExpect(status().isOk)
                .andExpect(jsonPath("$[0].subject").value("Ремонт на покрива")).andExpect(jsonPath("$[0].dueOn").value("2027-03-31"))
                .andExpect(jsonPath("$[0].statedTerm").value("2027-03-31")).andExpect(jsonPath("$[0].basisHash").value(due.basisHash))
                .andExpect(jsonPath("$[0].agendaItemId").value(m.item))
        }
        signedIn(person()) { read("/api/assembly/entrances/${m.entranceId}/execution-tasks").andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001")) }
        assertThat(jdbc.update("UPDATE assembly.execution_task SET due_on = due_on + 30 WHERE id = ?", task["id"])).isZero()
        assertThat(jdbc.update("DELETE FROM assembly.execution_task WHERE id = ?", task["id"])).isZero()
        assertThat(jdbc.update("UPDATE assembly.decision SET stated_term = NULL WHERE agenda_item_id = ?::uuid", m.item)).isZero()
        assertThat(tasks(m).single()["due_on"].toString()).isEqualTo("2027-03-31")
        assertThatThrownBy { jdbc.execute("TRUNCATE assembly.execution_task CASCADE") }.hasMessageContaining("is not emptied")   // its court acts with it: refused all the same
    }

    @Test
    fun `PM-GA-025 a rejected item gets no execution task, and an adopted one stating no term is due 14 days from the posting's day`() {
        val today = toSofiaDate(Instant.now())
        val rejected = opened()
        val adopted = opened()
        signedIn(rejected.manager) {
            vote(rejected, rejected.owners[0], "AGAINST").andExpect(status().isCreated)
            close(rejected).andExpect(status().isCreated).andExpect(jsonPath("$.outcome").value("NOT_PASSED"))
            postProtocol(rejected, today).andExpect(status().isCreated)
        }
        signedIn(adopted.manager) {
            vote(adopted, adopted.owners[0], "FOR").andExpect(status().isCreated)
            close(adopted).andExpect(status().isCreated)
            postProtocol(adopted, today).andExpect(status().isCreated)
        }
        assertThat(tasks(rejected)).isEmpty()
        assertThat(tasks(adopted).single()["due_on"].toString())
            .isEqualTo(statutoryDeadline(today, constantOn("GA_EXECUTION_DAYS", today).value.toInt(), today))
    }

    @Test
    fun `PM-GA-025 an item closed or merged after the protocol's posting gets its task as it is - due from the posting's day`() {
        val today = toSofiaDate(Instant.now())
        val fourteen = statutoryDeadline(today, constantOn("GA_EXECUTION_DAYS", today).value.toInt(), today)
        val late = opened()
        signedIn(late.manager) {
            postProtocol(late, today).andExpect(status().isCreated)
            vote(late, late.owners[0], "FOR").andExpect(status().isCreated)
            close(late).andExpect(status().isCreated)
        }
        assertThat(tasks(late).single()["due_on"].toString()).isEqualTo(fourteen)
        val m = opened(absenteeEligible = true)
        signedIn(m.manager) {
            vote(m, m.owners[0], "FOR").andExpect(status().isCreated)
            vote(m, m.owners[1], "FOR").andExpect(status().isCreated)            // 75 of all the parts: passes at the sitting (MAJOR_REPAIR, TOTAL)
            close(m).andExpect(status().isCreated).andExpect(jsonPath("$.outcome").value("PASSED"))
            postProtocol(m, today).andExpect(status().isCreated)
            ballot(m, m.owners[2], today, choice = "FOR").andExpect(status().isCreated)
        }
        assertThat(tasks(m)).isEmpty()                                                    // tagged for absentee ballots, not merged: not settled
        clock.by = Duration.ofDays(12)
        signedIn(m.manager) { merge(m).andExpect(status().isCreated).andExpect(jsonPath("$.outcome").value("PASSED")) }
        assertThat(tasks(m).single()["due_on"].toString()).isEqualTo(fourteen)           // from the posting's day, not the merge's
    }

    private fun courtAct(m: Meeting, task: Any?, kind: String, on: String, lifts: Any? = null, court: String = "Районен съд София", key: String? = UUID.randomUUID().toString()): ResultActions =
        mvc.perform(post("/api/assembly/entrances/${m.entranceId}/execution-tasks/$task/court-acts",
            """{"kind":"$kind","court":"$court","caseNumber":"1234/2026","actedOn":"$on"${lifts?.let { ""","lifts":"$it"""" } ?: ""}}""", key))

    private fun courtActs(task: Any?) = jdbc.queryForList("SELECT * FROM assembly.execution_court_act WHERE task_id = ?", task)

    @Test
    fun `PM-GA-024 a challenge leaves the execution task running and its due day as it is - a court stay makes it STAYED until it is lifted - entries never edited`() {
        val m = opened()
        val today = toSofiaDate(Instant.now())
        val tomorrow = LocalDate.parse(today).plusDays(1).toString()
        val tasksOf = "/api/assembly/entrances/${m.entranceId}/execution-tasks"
        signedIn(m.manager) {
            vote(m, m.owners[0], "FOR").andExpect(status().isCreated)
            close(m, body = """{"statedTerm":"2027-03-31"}""").andExpect(status().isCreated)
            postProtocol(m, today).andExpect(status().isCreated)
        }
        val task = tasks(m).single()["id"]
        signedIn(m.owners[2]) { courtAct(m, task, "CHALLENGE", today).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001")) }
        signedIn(person()) { courtAct(m, task, "CHALLENGE", today).andExpect(status().isForbidden) }
        val key = UUID.randomUUID().toString()
        signedIn(m.manager) {
            courtAct(m, task, "CHALLENGE", today, key = key).andExpect(status().isCreated).andExpect(jsonPath("$.kind").value("CHALLENGE"))
            courtAct(m, task, "CHALLENGE", today, key = key).andExpect(status().isCreated)                   // a replay enters nothing more
            courtAct(m, task, "STAY", today, court = " ").andExpect(status().isBadRequest)                    // no court named
            courtAct(m, task, "LIFTING", today).andExpect(status().isBadRequest)                              // a lifting names its stay
            courtAct(m, task, "STAY", tomorrow).andExpect(status().isConflict)                                // not yet ordered
            courtAct(m, UUID.randomUUID(), "CHALLENGE", today).andExpect(status().isNotFound)
        }
        assertThat(courtActs(task)).hasSize(1)
        assertThat(tasks(m).single()["due_on"].toString()).isEqualTo("2027-03-31")
        signedIn(m.owners[2]) {
            read(tasksOf).andExpect(jsonPath("$[0].status").value("RUNNING")).andExpect(jsonPath("$[0].dueOn").value("2027-03-31"))
                .andExpect(jsonPath("$[0].courtActs[0].kind").value("CHALLENGE")).andExpect(jsonPath("$[0].courtActs[0].caseNumber").value("1234/2026"))
        }
        val stay = signedIn(m.manager) { json.readTree(courtAct(m, task, "STAY", today).andExpect(status().isCreated).andReturn().response.contentAsString)["id"].asText() }
        signedIn(m.owners[2]) { read(tasksOf).andExpect(jsonPath("$[0].status").value("STAYED")).andExpect(jsonPath("$[0].dueOn").value("2027-03-31")) }
        signedIn(m.manager) {
            courtAct(m, task, "LIFTING", today, lifts = courtActs(task).first { it["kind"] == "CHALLENGE" }["id"]).andExpect(status().isNotFound)   // only a stay is lifted
            courtAct(m, task, "LIFTING", LocalDate.parse(today).minusDays(1).toString(), lifts = stay).andExpect(status().isConflict)   // not before its order
            courtAct(m, task, "LIFTING", today, lifts = stay).andExpect(status().isCreated).andExpect(jsonPath("$.lifts").value(stay))
            courtAct(m, task, "LIFTING", today, lifts = stay).andExpect(status().isConflict)                  // a stay is lifted once
        }
        signedIn(m.owners[2]) {
            read(tasksOf).andExpect(jsonPath("$[0].status").value("RUNNING")).andExpect(jsonPath("$[0].dueOn").value("2027-03-31"))   // lifted the day it was ordered: no day added
                .andExpect(jsonPath("$[0].courtActs.length()").value(3))
        }
        val first = courtActs(task).first { it["kind"] == "CHALLENGE" }
        assertThat(keyRow(m, key).single()["operation"]).isEqualTo("ENTER_COURT_ACT")
        assertThat(jdbc.update("UPDATE assembly.execution_court_act SET acted_on = acted_on - 1 WHERE id = ?", first["id"])).isZero()
        assertThat(jdbc.update("DELETE FROM assembly.execution_court_act WHERE task_id = ?", task)).isZero()
        assertThat(courtActs(task)).hasSize(3)
        assertThatThrownBy { jdbc.execute("TRUNCATE assembly.execution_court_act CASCADE") }.hasMessageContaining("is not emptied")   // its recomputed due day with it: refused all the same
    }

    @Test
    fun `PM-GA-024 on a paper decision's task a challenge leaves the due day as it is - a court stay pauses it and its lifting resumes it with the stayed days`() {
        val m = opened()
        val today = toSofiaDate(Instant.now())
        val ordered = LocalDate.parse(today).minusDays(10).toString()
        val tasksOf = "/api/assembly/entrances/${m.entranceId}/execution-tasks"
        val paper = onPaper(m, ordered, "2027-03-31")
        signedIn(m.manager) {
            mvc.perform(post("/api/assembly/entrances/${m.entranceId}/paper-decisions/$paper/protocol-posting", """{"postedOn":"$ordered","place":"the notice board"}"""))
                .andExpect(status().isCreated)
        }
        val task = jdbc.queryForObject("SELECT id FROM assembly.execution_task WHERE paper_decision_id = ?", UUID::class.java, paper)
        signedIn(m.owners[2]) { courtAct(m, task, "CHALLENGE", ordered).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001")) }
        signedIn(person()) { courtAct(m, task, "CHALLENGE", ordered).andExpect(status().isForbidden) }
        val key = UUID.randomUUID().toString()
        signedIn(m.manager) {
            courtAct(m, task, "CHALLENGE", ordered, key = key).andExpect(status().isCreated).andExpect(jsonPath("$.kind").value("CHALLENGE"))
            courtAct(m, task, "CHALLENGE", ordered, key = key).andExpect(status().isCreated)                 // a replay enters nothing more
        }
        assertThat(courtActs(task)).hasSize(1)
        fun ofPaper() = "$[?(@.decisionId == '$paper')]"
        signedIn(m.owners[2]) { read(tasksOf).andExpect(jsonPath("${ofPaper()}.status").value("RUNNING")).andExpect(jsonPath("${ofPaper()}.dueOn").value("2027-03-31")) }
        val stay = signedIn(m.manager) { json.readTree(courtAct(m, task, "STAY", ordered).andExpect(status().isCreated).andReturn().response.contentAsString)["id"].asText() }
        signedIn(m.owners[2]) { read(tasksOf).andExpect(jsonPath("${ofPaper()}.status").value("STAYED")).andExpect(jsonPath("${ofPaper()}.dueOn").value("2027-03-31")) }
        signedIn(m.manager) {
            courtAct(m, task, "LIFTING", today, lifts = stay).andExpect(status().isCreated).andExpect(jsonPath("$.lifts").value(stay))
            courtAct(m, task, "LIFTING", today, lifts = stay).andExpect(status().isConflict)                 // a stay is lifted once
        }
        val due = statutoryDeadline("2027-03-31", 10, today)
        signedIn(m.owners[2]) {
            read(tasksOf).andExpect(jsonPath("${ofPaper()}.status").value("RUNNING")).andExpect(jsonPath("${ofPaper()}.dueOn").value("2027-03-31"))
                .andExpect(jsonPath("${ofPaper()}.recomputedDue.dueOn").value(due)).andExpect(jsonPath("${ofPaper()}.recomputedDue.stayedDays").value(10))
        }
        assertThat(courtActs(task).map { it["kind"] }).containsExactlyInAnyOrder("CHALLENGE", "STAY", "LIFTING")
        assertThat(jdbc.queryForObject("SELECT due_on FROM assembly.execution_task WHERE id = ?", LocalDate::class.java, task).toString()).isEqualTo("2027-03-31")
    }

    @Test
    fun `PM-GA-025 a lifted stay's days are added to the due day - stored beside the task with its own basis - the task never edited`() {
        val m = opened()
        val today = toSofiaDate(Instant.now())
        val ordered = LocalDate.parse(today).minusDays(10).toString()
        val tasksOf = "/api/assembly/entrances/${m.entranceId}/execution-tasks"
        signedIn(m.manager) {
            vote(m, m.owners[0], "FOR").andExpect(status().isCreated)
            close(m, body = """{"statedTerm":"2027-03-31"}""").andExpect(status().isCreated)
            postProtocol(m, today).andExpect(status().isCreated)
        }
        val task = tasks(m).single()["id"]
        val recomputed = { jdbc.queryForList("SELECT * FROM assembly.execution_due_recomputed WHERE task_id = ?", task) }
        val stay = signedIn(m.manager) { json.readTree(courtAct(m, task, "STAY", ordered).andExpect(status().isCreated).andReturn().response.contentAsString)["id"].asText() }
        assertThat(recomputed()).isEmpty()
        signedIn(m.owners[2]) { read(tasksOf).andExpect(jsonPath("$[0].status").value("STAYED")).andExpect(jsonPath("$[0].recomputedDue").doesNotExist()) }
        val lifting = signedIn(m.manager) { json.readTree(courtAct(m, task, "LIFTING", today, lifts = stay).andExpect(status().isCreated).andReturn().response.contentAsString)["id"].asText() }
        val due = statutoryDeadline("2027-03-31", 10, today)
        val row = recomputed().single()
        assertThat(listOf(row["due_on"].toString(), row["stayed_days"], row["lifting_id"].toString())).containsExactly(due, 10, lifting)
        assertThat(row["basis_hash"]).isEqualTo(MessageDigest.getInstance("SHA-256").digest((row["basis"] as String).toByteArray()).joinToString("") { "%02x".format(it) })
        assertThat(tasks(m).single()["due_on"].toString()).isEqualTo("2027-03-31")                        // the task is never edited
        signedIn(m.owners[2]) {
            read(tasksOf).andExpect(jsonPath("$[0].status").value("RUNNING")).andExpect(jsonPath("$[0].dueOn").value("2027-03-31"))
                .andExpect(jsonPath("$[0].recomputedDue.dueOn").value(due)).andExpect(jsonPath("$[0].recomputedDue.stayedDays").value(10))
                .andExpect(jsonPath("$[0].recomputedDue.liftingId").value(lifting)).andExpect(jsonPath("$[0].recomputedDue.basis").value(row["basis"]))
                .andExpect(jsonPath("$[0].recomputedDue.lawVersion").value(row["law_version"])).andExpect(jsonPath("$[0].recomputedDue.engineVersion").value(row["engine_version"]))
        }
        val again = signedIn(m.manager) {                                                                  // a second stay, ordered and lifted today: counted from the posting's day again
            val second = json.readTree(courtAct(m, task, "STAY", today).andExpect(status().isCreated).andReturn().response.contentAsString)["id"].asText()
            json.readTree(courtAct(m, task, "LIFTING", today, lifts = second).andExpect(status().isCreated).andReturn().response.contentAsString)["id"].asText()
        }
        assertThat(recomputed().map { it["stayed_days"] }).containsExactly(10, 10)
        signedIn(m.owners[2]) { read(tasksOf).andExpect(jsonPath("$[0].recomputedDue.liftingId").value(again)).andExpect(jsonPath("$[0].recomputedDue.dueOn").value(due)) }
        assertThat(jdbc.update("UPDATE assembly.execution_due_recomputed SET due_on = due_on + 1 WHERE task_id = ?", task)).isZero()
        assertThat(jdbc.update("DELETE FROM assembly.execution_due_recomputed WHERE task_id = ?", task)).isZero()
        assertThat(recomputed().map { it["due_on"].toString() }).containsExactly(due, due)
        assertThatThrownBy { jdbc.execute("TRUNCATE assembly.execution_due_recomputed") }.hasMessageContaining("is not emptied")
    }

    /** An expulsion of the third owner — absent, a quarter — passed by the other two: 75 of the 75 left (PM-VOTE-006). */
    private fun expelled(): Pair<Meeting, String> {
        val m = opened(itemType = "EXPULSION", respondent = 2)
        val decision = signedIn(m.manager) {
            vote(m, m.owners[0], "FOR").andExpect(status().isCreated)
            vote(m, m.owners[1], "FOR").andExpect(status().isCreated)
            answer(close(m).andExpect(status().isCreated).andExpect(jsonPath("$.outcome").value("PASSED"))).get("id").asText()
        }
        return m to "/api/assembly/entrances/${m.entranceId}/decisions/$decision/expulsion"
    }

    @Test
    fun `PM-DEBT-005 the expulsion is executed in order - a filing before the warning is a 409, then the warning with its document, then the filing attaching it - never edited`() {
        val (m, base) = expelled()
        val today = toSofiaDate(Instant.now())
        val document = documents.store(zues.app.evidence.StoreDocument(m.entranceId, "party:${m.owners[2]}", "NOTICE", "application/pdf", "предупреждение".toByteArray(), m.manager))
        signedIn(m.owners[0]) {   // an owner reads, records nothing
            mvc.perform(post("$base/warning", """{"givenOn":"$today","documentId":"${document.id}"}""")).andExpect(status().isForbidden)
        }
        signedIn(m.manager) {
            mvc.perform(post("$base/filing", """{"filedOn":"$today","court":"Районен съд София","caseReference":"77/2026"}"""))
                .andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-DEBT-005"))
            mvc.perform(post("$base/warning", """{"givenOn":"$today"}""")).andExpect(status().isBadRequest)
            val key = UUID.randomUUID().toString()
            val warning = answer(mvc.perform(post("$base/warning", """{"givenOn":"$today","documentId":"${document.id}"}""", key)).andExpect(status().isCreated)
                .andExpect(jsonPath("$.warnedPartyId").value(m.owners[2].toString())).andExpect(jsonPath("$.documentHash").value(document.contentHash)))
            mvc.perform(post("$base/warning", """{"givenOn":"$today","documentId":"${document.id}"}""", key)).andExpect(status().isCreated)
                .andExpect(jsonPath("$.id").value(warning.get("id").asText()))   // a replay records nothing more
            mvc.perform(post("$base/filing", """{"filedOn":"$today","court":"Районен съд София","caseReference":"77/2026"}""")).andExpect(status().isCreated)
                .andExpect(jsonPath("$.warning.id").value(warning.get("id").asText())).andExpect(jsonPath("$.warning.documentId").value(document.id.toString()))
        }
        signedIn(m.owners[0]) {
            read(base).andExpect(status().isOk).andExpect(jsonPath("$.respondentPartyId").value(m.owners[2].toString()))
                .andExpect(jsonPath("$.filing.caseReference").value("77/2026")).andExpect(jsonPath("$.filing.warning.documentHash").value(document.contentHash))
        }
        val decision = UUID.fromString(base.substringAfter("/decisions/").substringBefore("/"))
        assertThat(jdbc.queryForList("SELECT kind FROM assembly.expulsion_step WHERE decision_id = ? ORDER BY recorded_at", decision).map { it["kind"] })
            .containsExactly("WARNING", "FILING")
        assertThat(jdbc.update("UPDATE assembly.expulsion_step SET court = 'other' WHERE decision_id = ?", decision)).isZero()
        assertThat(jdbc.update("DELETE FROM assembly.expulsion_step WHERE decision_id = ?", decision)).isZero()
    }

    @Test
    fun `PM-DEBT-005 a decision that is not a passed expulsion takes no warning or filing - a 409 naming the rule`() {
        val m = opened()
        val decision = signedIn(m.manager) {
            vote(m, m.owners[0], "FOR").andExpect(status().isCreated)
            answer(close(m).andExpect(status().isCreated)).get("id").asText()
        }
        val document = documents.store(zues.app.evidence.StoreDocument(m.entranceId, "party:${m.owners[2]}", "NOTICE", "application/pdf", "x".toByteArray(), m.manager))
        signedIn(m.manager) {
            mvc.perform(post("/api/assembly/entrances/${m.entranceId}/decisions/$decision/expulsion/warning", """{"givenOn":"${toSofiaDate(Instant.now())}","documentId":"${document.id}"}"""))
                .andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-DEBT-005"))
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM assembly.expulsion_step WHERE decision_id = ?::uuid", Int::class.java, decision)).isZero()
    }
}
