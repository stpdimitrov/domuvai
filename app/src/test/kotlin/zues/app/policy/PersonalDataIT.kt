package zues.app.policy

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
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.SharedPostgres
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegistryService
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

private const val PRIVACY_REALM_IT = "https://id.example.test/realms/domuvai"

/** Data subjects' requests and breaches over HTTP on a real Postgres, sign-in configured (PM-SEC-007, PM-SEC-008, PM-SEC-004). Docker-gated. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.issuer-uri=$PRIVACY_REALM_IT", "domuvai.auth.audience=domuvai-api", "domuvai.auth.mode=", "domuvai.auth.admins=operator-p"])
@AutoConfigureMockMvc
class PersonalDataIT {

    companion object {
        @JvmStatic
        val postgres = SharedPostgres.database()

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,app,intake,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
        }
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var sealing: PersonalDataToSeal
    @Autowired lateinit var cipher: FieldCipher
    @Autowired lateinit var registry: RegistryService

    /** Registered, so the entrance holds its key: what is recorded for it is sealed under it (PM-SEC-010). */
    private fun entrance(): UUID = registry.registerEntrance(RegisterEntrance("ул. Тайна ${UUID.randomUUID()}", "А", "GA")).entranceId

    /** A login tied to a party holding [body] in [of] today. */
    private fun office(of: UUID, body: String, subject: String) {
        val party = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.party (id, entrance_id, full_name) VALUES (?, ?, 'Елена Попова')", it, of) }
        mvc.perform(post("/api/identity/logins").contentType(MediaType.APPLICATION_JSON).content("""{"subject":"$subject","partyId":"$party"}""").with(signedIn("operator-p"))).andExpect(status().isOk)
        jdbc.update("INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, ?, ?, current_date - 30, current_date + 300)", UUID.randomUUID(), of, body, party)
    }

    private fun signedIn(subject: String) = jwt().jwt { it.subject(subject).issuer(PRIVACY_REALM_IT) }
    private fun send(path: String, by: String, body: String) = mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body).with(signedIn(by)))
    private fun acts(entrance: UUID) = jdbc.queryForList("SELECT act FROM policy.personal_data_act WHERE entrance_id = ? ORDER BY at, act", String::class.java, entrance)

    @Test
    fun `PM-SEC-007 a request is recorded by the manager with its 30-day clock, read by the controller, answered once - late when past its day`() {
        val block = entrance()
        office(block, "BM", "manager-$block")
        office(block, "CTL", "controller-$block")
        val url = "/api/policy/entrances/$block/subject-requests"
        send(url, "manager-$block", """{"kind":"ERASURE","receivedOn":"2026-03-02","reference":"вх. № 12"}""").andExpect(status().isOk)
            .andExpect(jsonPath("$.dueOn").value("2026-04-01")).andExpect(jsonPath("$.late").value(true)).andExpect(jsonPath("$.rule").value("PM-SEC-007"))
        val id = jdbc.queryForObject("SELECT id FROM policy.subject_request WHERE entrance_id = ?", UUID::class.java, block)
        send("$url/$id/answer", "controller-$block", """{"answeredOn":"2026-03-20"}""").andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-007"))
        send("$url/$id/answer", "manager-$block", """{"answeredOn":"2026-03-01"}""").andExpect(status().isBadRequest)   // before its receipt
        send("$url/$id/answer", "manager-$block", """{"answeredOn":"2026-03-20"}""").andExpect(status().isOk).andExpect(jsonPath("$.late").value(false))
        send("$url/$id/answer", "manager-$block", """{"answeredOn":"2026-03-21"}""").andExpect(status().isConflict)
        mvc.perform(get(url).with(signedIn("controller-$block"))).andExpect(status().isOk)
            .andExpect(jsonPath("$[0].kind").value("ERASURE")).andExpect(jsonPath("$[0].answeredOn").value("2026-03-20"))
        send(url, "manager-$block", """{"kind":"ACCESS","receivedOn":"2999-01-01","reference":"вх. № 13"}""").andExpect(status().isBadRequest)
        assertThat(acts(block)).contains("REQUEST_RECORDED", "REQUEST_ANSWERED", "REQUESTS_READ", "REFUSED")
    }

    @Test
    fun `PM-SEC-008 a breach is recorded with the clock started at detection, reportable 72 hours on, reported once - an owner is refused and the refusal kept`() {
        val block = entrance()
        office(block, "MB", "board-$block")
        val owner = "owner-$block"   // signed in, holding nothing here
        val detected = Instant.now().minus(80, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS)
        val url = "/api/policy/entrances/$block/breaches"
        send(url, owner, """{"detectedAt":"$detected","description":"списъкът с длъжници изпратен до грешен адрес"}""").andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-008"))
        send(url, "board-$block", """{"detectedAt":"$detected","description":"списъкът с длъжници изпратен до грешен адрес"}""").andExpect(status().isOk)
            .andExpect(jsonPath("$.reportableBy").value(detected.plus(72, ChronoUnit.HOURS).toString())).andExpect(jsonPath("$.late").value(true))
        val id = jdbc.queryForObject("SELECT id FROM policy.breach_incident WHERE entrance_id = ?", UUID::class.java, block)
        send("$url/$id/report", "board-$block", """{"reportedAt":"${detected.plus(70, ChronoUnit.HOURS)}"}""").andExpect(status().isOk).andExpect(jsonPath("$.late").value(false))
        send("$url/$id/report", "board-$block", """{"reportedAt":"${detected.plus(71, ChronoUnit.HOURS)}"}""").andExpect(status().isConflict)
        mvc.perform(get(url).with(signedIn(owner))).andExpect(status().isForbidden)
        assertThat(acts(block)).contains("BREACH_RECORDED", "BREACH_REPORTED", "REFUSED")
    }

    @Test
    fun `PM-SEC-004 the entries are never changed or removed, and another entrance's scope sees none of them`() {
        val a = entrance()
        val b = entrance()
        office(a, "BM", "manager-$a")
        send("/api/policy/entrances/$a/subject-requests", "manager-$a", """{"kind":"ACCESS","receivedOn":"2026-03-02","reference":"вх. № 1"}""").andExpect(status().isOk)
        assertThatThrownBy { jdbc.update("UPDATE policy.subject_request SET reference = 'друго' WHERE entrance_id = ?", a) }.hasMessageContaining("never changed or removed")
        send("/api/policy/entrances/$a/breaches", "manager-$a", """{"detectedAt":"2026-03-02T08:00:00Z","description":"изгубен списък"}""").andExpect(status().isOk)
        assertThatThrownBy { jdbc.update("UPDATE policy.breach_incident SET detected_at = now() WHERE entrance_id = ?", a) }.hasMessageContaining("never changed or removed")
        assertThatThrownBy { jdbc.update("DELETE FROM policy.personal_data_act WHERE entrance_id = ?", a) }.hasMessageContaining("never changed or removed")
        EntranceScope.within(EntranceScope.of(b)) {
            listOf("subject_request", "breach_incident", "personal_data_act").forEach { table ->
                assertThat(jdbc.queryForObject("SELECT count(*) FROM policy.$table WHERE entrance_id = ?", Long::class.java, a)).describedAs(table).isZero()
            }
        }
        val bare = jdbc.queryForList(
            "SELECT c.relname FROM pg_class c WHERE c.relnamespace = 'policy'::regnamespace AND c.relkind = 'r' AND NOT (c.relrowsecurity AND c.relforcerowsecurity)", String::class.java,
        )
        assertThat(bare).isEmpty()
    }

    private fun raw(table: String, column: String, entrance: UUID): Pair<String?, ByteArray?> =
        jdbc.queryForObject("SELECT $column, ${column}_sealed FROM $table WHERE entrance_id = ?", { rs, _ -> rs.getString(1) to rs.getBytes(2) }, entrance)!!

    private fun storedSealed(table: String, column: String, field: PersonalField, entrance: UUID, value: String) {
        val (plain, sealed) = raw(table, column, entrance)
        assertThat(plain).isNull()
        assertThat(String(sealed!!, Charsets.UTF_8)).doesNotContain(value.substringBefore(' '))
        assertThat(EntranceScope.within(EntranceScope.of(entrance)) { cipher.open(entrance, field, sealed) }).isEqualTo(value)
    }

    @Test
    fun `PM-SEC-010 a new reference is stored sealed, never in plaintext`() {
        val block = entrance()
        office(block, "BM", "manager-$block")
        val reference = "Иванов, вх. № 7"
        send("/api/policy/entrances/$block/subject-requests", "manager-$block", """{"kind":"ACCESS","receivedOn":"2026-03-02","reference":"$reference"}""")
            .andExpect(status().isOk).andExpect(jsonPath("$.reference").value(reference))
        storedSealed("policy.subject_request", "reference", REQUEST_REFERENCE, block, reference)
    }

    @Test
    fun `PM-SEC-010 a new description is stored sealed, never in plaintext`() {
        val block = entrance()
        office(block, "BM", "manager-$block")
        val description = "Петрова получи чужд списък"
        send("/api/policy/entrances/$block/breaches", "manager-$block", """{"detectedAt":"2026-03-02T08:00:00Z","description":"$description"}""")
            .andExpect(status().isOk).andExpect(jsonPath("$.description").value(description))
        storedSealed("policy.breach_incident", "description", INCIDENT_DESCRIPTION, block, description)
    }

    @Test
    fun `PM-SEC-010 sealing existing rows twice changes nothing`() {
        val block = entrance()
        office(block, "BM", "manager-$block")
        // the rows as they stood before the cipher: plaintext, and nothing sealed
        jdbc.update("INSERT INTO policy.subject_request (id, entrance_id, kind, received_on, reference, recorded_at) VALUES (?, ?, 'ACCESS', '2026-03-02', 'Иванов 1', now())", UUID.randomUUID(), block)
        jdbc.update("INSERT INTO policy.breach_incident (id, entrance_id, detected_at, description, recorded_at) VALUES (?, ?, '2026-03-02T08:00:00Z', 'Петрова 2', now())", UUID.randomUUID(), block)
        val tables = listOf("subject_request" to "reference", "breach_incident" to "description")
        val shaped = "decode(repeat('00', 40), 'hex')"
        fun refused(table: String, set: String) {
            assertThatThrownBy { jdbc.update("UPDATE policy.$table SET $set WHERE entrance_id = ?", block) }.describedAs(set).hasMessageContaining("never changed or removed")
        }
        // a request's scoped role holds neither right: only the login itself seals, and nobody removes
        tables.forEach { (table, _) ->
            listOf("UPDATE", "DELETE").forEach { right ->
                assertThat(jdbc.queryForObject("SELECT has_table_privilege('domuvai_scoped', 'policy.$table', '$right')", Boolean::class.java))
                    .describedAs("$right on $table").isFalse()
            }
            assertThatThrownBy { jdbc.update("DELETE FROM policy.$table WHERE entrance_id = ?", block) }.describedAs("DELETE on $table").hasMessageContaining("never changed or removed")
        }
        // on a plaintext row: another value, or the sealing shape with another column changed, is not let through
        tables.forEach { (table, column) ->
            refused(table, "$column = 'друг'")
            refused(table, "$column = NULL, ${column}_sealed = $shaped, recorded_at = now()")
        }
        val system = EntranceScope.System("PersonalDataIT: the one-off sealing")

        assertThat(EntranceScope.within(system) { sealing.sealExisting() }).isGreaterThanOrEqualTo(2)
        storedSealed("policy.subject_request", "reference", REQUEST_REFERENCE, block, "Иванов 1")
        storedSealed("policy.breach_incident", "description", INCIDENT_DESCRIPTION, block, "Петрова 2")
        val once = tables.map { (table, column) -> raw("policy.$table", column, block).second!!.toList() }
        assertThat(EntranceScope.within(system) { sealing.sealExisting() }).isZero()
        // on a sealed row: neither another sealed value nor the plaintext back
        tables.forEach { (table, column) ->
            refused(table, "${column}_sealed = $shaped")
            refused(table, "$column = 'друг', ${column}_sealed = NULL")
        }
        assertThat(tables.map { (table, column) -> raw("policy.$table", column, block).second!!.toList() }).isEqualTo(once)
        mvc.perform(get("/api/policy/entrances/$block/breaches").with(signedIn("manager-$block"))).andExpect(status().isOk)
            .andExpect(jsonPath("$[0].description").value("Петрова 2"))
    }
}
