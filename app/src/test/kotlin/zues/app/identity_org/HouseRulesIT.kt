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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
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
        @Container
        @JvmStatic
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer(DockerImageName.parse("postgres:16"))

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,app,intake,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username", postgres::getUsername)
            registry.add("spring.datasource.password", postgres::getPassword)
        }
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var administration: HouseRulesAdministration
    @Autowired lateinit var store: HouseRulesStore
    @Autowired lateinit var jdbc: JdbcTemplate
    @MockitoSpyBean lateinit var log: HouseRulesActLog      // the real one; one test makes it fail

    private fun entrance(): UUID {
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, ?)", it, "ул. Ред 1") }
        return UUID.randomUUID().also { jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'А', 'GA')", it, condominium) }
    }

    private fun signedIn(subject: String) = jwt().jwt { it.subject(subject).issuer(RULES_REALM_IT) }
    private fun url(entrance: UUID) = "/api/identity/entrances/$entrance/internal-rules"
    private fun send(entrance: UUID, from: String, by: String = "operator-h", text: String = "Чл. 1. Тишина") = mvc.perform(
        post(url(entrance)).contentType(MediaType.APPLICATION_JSON).content("""{"text":"$text","protocolRef":"Протокол № 7","adoptedOn":"2024-02-20","inForceFrom":"$from"}""").with(signedIn(by)),
    )

    @Test
    fun `PM-GOV-017 versions are recorded on the real tables, numbered per entrance, the one before kept as it was`() {
        val block = entrance()
        send(block, "2024-03-01").andExpect(status().isOk).andExpect(jsonPath("$.number").value(1))
        send(block, "2025-07-01", text = "Чл. 1. Друго").andExpect(status().isOk).andExpect(jsonPath("$.number").value(2))
        send(block, "2025-07-01").andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-GOV-017"))
        send(entrance(), "2020-01-01").andExpect(status().isOk).andExpect(jsonPath("$.number").value(1))   // each entrance counts its own

        val (first, second) = store.ofEntrance(block)
        assertThat(listOf(first.number, first.text, first.protocolRef, first.adoptedOn, first.inForceFrom)).containsExactly(1, "Чл. 1. Тишина", "Протокол № 7", LocalDate.parse("2024-02-20"), LocalDate.parse("2024-03-01"))
        assertThat(listOf(second.number, second.text, second.inForceFrom)).containsExactly(2, "Чл. 1. Друго", LocalDate.parse("2025-07-01"))
        for (bad in listOf("15.01.2025", "0001-01-01"))        send(block, "2026-01-01", text = "").andExpect(status().isBadRequest)
        send(UUID.randomUUID(), "2024-03-01").andExpect(status().isNotFound)
    }

    @Test
    fun `PM-SEC-001 only the administrator records, and a refused attempt is entered`() {
        val block = entrance()
        for (who in listOf("reader", "stranger")) send(block, "2024-03-01", who).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001"))
        assertThat(jdbc.queryForList("SELECT act || ' ' || by_subject FROM identity_org.house_rules_act WHERE entrance_id = ?", String::class.java, block))
            .containsExactlyInAnyOrder("RECORD_REFUSED reader", "RECORD_REFUSED stranger")
        assertThat(store.ofEntrance(block)).isEmpty()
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
        assertThat(store.ofEntrance(block)).hasSize(1)
    }
}
