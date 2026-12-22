package zues.app.identity_org

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.reset
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.SharedPostgres
import zues.app.policy.Asking
import zues.app.policy.Login
import java.time.LocalDate
import java.util.UUID

private const val RULES_REALM_IT = "https://id.example.test/realms/domuvai"

/** Versions of the internal rules over HTTP on a real Postgres, sign-in configured and one administrator named (PM-GOV-017, PM-SEC-001, PM-SEC-004). Docker-gated. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.issuer-uri=$RULES_REALM_IT", "domuvai.auth.audience=domuvai-api", "domuvai.auth.mode=", "domuvai.auth.admins=operator-h"])
@AutoConfigureMockMvc
class HouseRulesIT {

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
    @Autowired lateinit var administration: HouseRulesAdministration
    @Autowired lateinit var reading: HouseRulesReading
    @Autowired lateinit var jdbc: JdbcTemplate
    @MockitoSpyBean lateinit var log: HouseRulesActLog      // the real one; one test makes it fail

    private fun entrance(): UUID {
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, ?)", it, "ул. Ред 1") }
        return UUID.randomUUID().also { jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'А', 'GA')", it, condominium) }
    }

    private fun controller(of: UUID, subject: String) {
        val party = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.party (id, entrance_id, full_name) VALUES (?, ?, 'Мария Иванова')", it, of) }
        mvc.perform(post("/api/identity/logins").contentType(MediaType.APPLICATION_JSON).content("""{"subject":"$subject","partyId":"$party"}""").with(signedIn("operator-h"))).andExpect(status().isOk)
        jdbc.update("INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, 'CTL', ?, current_date - 30, current_date + 300)", UUID.randomUUID(), of, party)
    }

    private fun signedIn(subject: String) = jwt().jwt { it.subject(subject).issuer(RULES_REALM_IT) }
    private fun url(entrance: UUID) = "/api/identity/entrances/$entrance/internal-rules"
    private fun send(entrance: UUID, from: String, by: String = "operator-h", text: String = "Чл. 1. Тишина") = mvc.perform(
        post(url(entrance)).contentType(MediaType.APPLICATION_JSON).content("""{"text":"$text","protocolRef":"Протокол № 7","adoptedOn":"2024-02-20","inForceFrom":"$from"}""").with(signedIn(by)),
    )
    private fun read(entrance: UUID, by: String, on: String? = null) = mvc.perform(get(url(entrance)).apply { if (on != null) param("on", on) }.with(signedIn(by)))

    @Test
    fun `PM-GOV-017 versions are recorded, read and resolved on a date on the real tables, a day before a later version's answered as it was`() {
        val block = entrance()
        controller(block, "reader-$block")
        send(block, "2024-03-01").andExpect(status().isOk).andExpect(jsonPath("$.number").value(1))
        read(block, "reader-$block", "2025-01-15").andExpect(status().isOk).andExpect(jsonPath("$[0].number").value(1))
        send(block, "2025-07-01", text = "Чл. 1. Друго").andExpect(status().isOk).andExpect(jsonPath("$.number").value(2))
        send(block, "2025-07-01").andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-GOV-017"))
        send(entrance(), "2024-02-20").andExpect(status().isOk).andExpect(jsonPath("$.number").value(1))   // each entrance counts its own

        read(block, "reader-$block", "2025-01-15").andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].number").value(1)).andExpect(jsonPath("$[0].text").value("Чл. 1. Тишина"))
        read(block, "operator-h", "2025-07-01").andExpect(jsonPath("$[0].number").value(2)).andExpect(jsonPath("$[0].protocolRef").value("Протокол № 7")).andExpect(jsonPath("$[0].adoptedOn").value("2024-02-20"))
        read(block, "reader-$block", "2024-02-29").andExpect(status().isNotFound)
        read(block, "reader-$block").andExpect(status().isOk).andExpect(jsonPath("$.length()").value(2)).andExpect(jsonPath("$[1].inForceFrom").value("2025-07-01")).andExpect(jsonPath("$[0].textSha256").isNotEmpty)
        assertThat(reading.inForceOn(block, LocalDate.parse("2025-06-30"))?.number).isEqualTo(1)
        for (bad in listOf("15.01.2025", "0001-01-01")) read(block, "reader-$block", bad).andExpect(status().isBadRequest)
        send(block, "2026-01-01", text = "").andExpect(status().isBadRequest)
        send(UUID.randomUUID(), "2024-03-01").andExpect(status().isNotFound)
    }

    @Test
    fun `PM-DEBT-011 a version permits listing the owing units only when it says so, and the entry keeps what it said`() {
        val block = entrance()
        send(block, "2024-03-01").andExpect(status().isOk).andExpect(jsonPath("$.debtorUnitsMayBePosted").value(false))      // unsaid: not permitted
        mvc.perform(
            post(url(block)).contentType(MediaType.APPLICATION_JSON).with(signedIn("operator-h"))
                .content("""{"text":"Чл. 9. Списък","protocolRef":"Протокол № 8","adoptedOn":"2024-02-20","inForceFrom":"2025-01-01","debtorUnitsMayBePosted":true}"""),
        ).andExpect(status().isOk).andExpect(jsonPath("$.debtorUnitsMayBePosted").value(true))

        assertThat(reading.inForceOn(block, LocalDate.parse("2024-12-31"))?.debtorUnitsMayBePosted).isFalse()
        assertThat(reading.inForceOn(block, LocalDate.parse("2025-01-01"))?.debtorUnitsMayBePosted).isTrue()
        assertThat(jdbc.queryForList("SELECT debtor_units_may_be_posted FROM identity_org.house_rules_act WHERE entrance_id = ? AND act = 'RECORDED' ORDER BY number", Boolean::class.java, block))
            .containsExactly(false, true)
    }

    @Test
    fun `PM-GOV-017 over HTTP a version in force before its adoption is a 400 naming the rule, and nothing is recorded — from its adoption day it is kept`() {
        val block = entrance()
        for (from in listOf("2024-02-19", "2020-01-01"))
            send(block, from).andExpect(status().isBadRequest).andExpect(jsonPath("$.rule").value("PM-GOV-017")).andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("2024-02-20")))
        assertThat(reading.inForceOn(block, LocalDate.parse("2030-01-01"))).isNull()
        send(block, "2024-02-20").andExpect(status().isOk).andExpect(jsonPath("$.inForceFrom").value("2024-02-20"))
        send(block, "2024-02-21").andExpect(status().isOk).andExpect(jsonPath("$.number").value(2))
    }

    @Test
    fun `PM-GOV-016 over HTTP an entrance is missing its internal rules until a version is in force, and the answer is never a 404`() {
        val block = entrance()
        controller(block, "reader-$block")
        fun standing(by: String = "reader-$block", on: String? = null) = mvc.perform(get("${url(block)}/standing").apply { if (on != null) param("on", on) }.with(signedIn(by)))

        standing().andExpect(status().isOk).andExpect(jsonPath("$.missing").value(true)).andExpect(jsonPath("$.rule").value("PM-GOV-016"))
            .andExpect(jsonPath("$.on").isNotEmpty).andExpect(jsonPath("$.version").doesNotExist())
        send(block, "2024-03-01").andExpect(status().isOk)
        standing(on = "2024-02-29").andExpect(status().isOk).andExpect(jsonPath("$.on").value("2024-02-29")).andExpect(jsonPath("$.missing").value(true)).andExpect(jsonPath("$.version").doesNotExist())
        for (who in listOf("reader-$block", "operator-h"))
            standing(who).andExpect(status().isOk).andExpect(jsonPath("$.missing").value(false)).andExpect(jsonPath("$.version.number").value(1))
                .andExpect(jsonPath("$.version.inForceFrom").value("2024-03-01")).andExpect(jsonPath("$.version.text").doesNotExist())
        standing("stranger").andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001"))
        standing(on = "15.01.2025").andExpect(status().isBadRequest)
    }

    @Test
    fun `PM-SEC-001 only the administrator records, a stranger reads nothing, and a refused attempt is entered`() {
        val block = entrance()
        controller(block, "reader-$block")
        for (who in listOf("reader-$block", "stranger")) send(block, "2024-03-01", who).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001"))
        read(block, "stranger").andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001"))
        assertThat(jdbc.queryForList("SELECT act || ' ' || by_subject FROM identity_org.house_rules_act WHERE entrance_id = ?", String::class.java, block))
            .containsExactlyInAnyOrder("RECORD_REFUSED reader-$block", "RECORD_REFUSED stranger")
        assertThat(reading.inForceOn(block, LocalDate.parse("2030-01-01"))).isNull()
    }

    @Test
    fun `PM-SEC-004 a version and its entry are never edited or deleted, the hash is of the text, and no entry means no version`() {
        val block = entrance()
        send(block, "2024-03-01").andExpect(status().isOk)
        assertThat(jdbc.queryForMap("SELECT act, number, protocol_ref, by_issuer, by_subject, rule_id FROM identity_org.house_rules_act WHERE entrance_id = ?", block).values)
            .containsExactly("RECORDED", 1, "Протокол № 7", RULES_REALM_IT, "operator-h", "PM-SEC-001")
        for (table in listOf("house_rules_version", "house_rules_act")) for (change in listOf("UPDATE identity_org.$table SET protocol_ref = 'друг'", "DELETE FROM identity_org.$table", "TRUNCATE identity_org.$table"))
            assertThatThrownBy { jdbc.update(change) }.describedAs(change).isInstanceOf(DataIntegrityViolationException::class.java).hasMessageContaining("never changed or removed")
        val insert = "INSERT INTO identity_org.house_rules_version (id, entrance_id, number, text, text_sha256, protocol_ref, adopted_on, in_force_from, recorded_at) VALUES (gen_random_uuid(), ?, ?, 'а', %s, 'п', '2026-01-01', ?::date, now())"
        val hash = "encode(sha256(convert_to('а', 'UTF8')), 'hex')"
        for ((sql, number, from) in listOf(Triple(insert.format("repeat('a', 64)"), 2, "2026-01-01"), Triple(insert.format(hash), 1, "2026-01-01"), Triple(insert.format(hash), 2, "2024-03-01")))
            assertThatThrownBy { jdbc.update(sql, block, number, from) }.describedAs("$sql $number $from").isInstanceOf(DataIntegrityViolationException::class.java)

        doThrow(IllegalStateException("no entry")).whenever(log).record(any(), any(), anyOrNull(), any(), anyOrNull())
        val operator = Asking(Login(RULES_REALM_IT, "operator-h"), null)
        assertThatThrownBy { administration.record(operator, block, RecordHouseRules("б", "п", LocalDate.parse("2026-01-01"), LocalDate.parse("2026-02-01"))) }.hasMessage("no entry")
        reset(log)
        assertThat(reading.inForceOn(block, LocalDate.parse("2030-01-01"))?.number).isEqualTo(1)
    }
}
