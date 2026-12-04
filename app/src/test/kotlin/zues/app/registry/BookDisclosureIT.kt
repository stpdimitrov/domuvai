package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import zues.app.identity_org.Logins
import zues.kernel.toSofiaDate
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * The book disclosed to the Ministry of Interior against real PostgreSQL (PM-SEC-003): the record persists with its
 * basis, officer and units and is entered in the access log; the extract holds the units it names; a request missing a
 * field stores nothing; the record is never edited, deleted or emptied (PM-SEC-004); the policy refuses an owner, and
 * the controller reads the list. Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class BookDisclosureIT {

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
    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var ownership: OwnershipService
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var logins: Logins

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    private fun MockHttpServletRequestBuilder.by(subject: String) = with(jwt().jwt { it.subject(subject).issuer(realm) })

    private fun mandate(entrance: UUID, body: String, party: UUID) {
        jdbc.update(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, ?, ?, ?, ?)",
            UUID.randomUUID(), entrance, body, party, today.minusMonths(1), today.plusMonths(11),
        )
    }

    private fun request(legalBasis: String?, units: List<UUID>) =
        """{"requestingBody":"МВР — 03 РУ София","officerName":"инсп. Георги Георгиев","officerPosition":"разузнавач",
            |${legalBasis?.let { "\"legalBasis\":\"$it\"," } ?: ""}"requestReference":"рег. № 1234","requestDate":"${today.minusDays(2)}",
            |"allUnits":false,"unitIds":[${units.joinToString { "\"$it\"" }}]}""".trimMargin()

    private fun count(table: String, entrance: UUID) = jdbc.queryForObject("SELECT count(*) FROM registry.$table WHERE entrance_id = ?", Int::class.java, entrance)

    @Test
    fun `PM-SEC-003 PM-SEC-004 a disclosure persists with its basis, officer and units, answers with their extract only, and is never edited, deleted or emptied`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 5", "А", "GA")).entranceId
        val (flat1, flat2) = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "60.0000"), RegisterUnit("ап. 2", "APARTMENT", idealParts = "40.0000")))
        val owner = ownership.registerParty(RegisterParty(entrance, "Иван Петров")).also { logins.tie(realm, "login-owner", it) }
        ownership.assignTitle(entrance, flat1, AssignTitle(owner, "OWN", validFrom = "2020-01-01"))
        mandate(entrance, "BM", ownership.registerParty(RegisterParty(entrance, "Мария Иванова")).also { logins.tie(realm, "login-manager", it) })
        mandate(entrance, "CTL", ownership.registerParty(RegisterParty(entrance, "Петър Колев")).also { logins.tie(realm, "login-controller", it) })
        val disclose = { body: String, subject: String -> post("/api/registry/entrances/$entrance/book/disclosures").contentType("application/json").content(body).by(subject) }

        // missing the legal basis: a 400 naming the rule, and nothing stored
        mvc.perform(disclose(request(null, listOf(flat2)), "login-manager")).andExpect(status().isBadRequest).andExpect(jsonPath("$.rule").value("PM-SEC-003"))
        // an owner: refused by the policy, entered as refused
        mvc.perform(disclose(request("чл. 7, ал. 4 ЗУЕС", listOf(flat2)), "login-owner")).andExpect(status().isForbidden)
        assertThat(count("book_disclosure", entrance)).isZero()

        mvc.perform(disclose(request("чл. 7, ал. 4 ЗУЕС", listOf(flat2)), "login-manager"))
            .andExpect(status().isCreated)
            .andExpect(jsonPath("$.disclosure.legalBasis").value("чл. 7, ал. 4 ЗУЕС"))
            .andExpect(jsonPath("$.extract.units.length()").value(1))
            .andExpect(jsonPath("$.extract.units[0].designation").value("ап. 2"))
        val id = jdbc.queryForObject("SELECT id FROM registry.book_disclosure WHERE entrance_id = ?", UUID::class.java, entrance)!!
        assertThat(jdbc.queryForList("SELECT unit_id FROM registry.book_disclosure_unit WHERE book_disclosure = ?", UUID::class.java, id)).containsExactly(flat2)
        assertThat(jdbc.queryForObject("SELECT officer_name || ' / ' || officer_position FROM registry.book_disclosure WHERE id = ?", String::class.java, id))
            .isEqualTo("инсп. Георги Георгиев / разузнавач")
        assertThat(jdbc.queryForList("SELECT outcome FROM registry.book_access WHERE entrance_id = ? AND kind = 'DISCLOSURE' ORDER BY at", String::class.java, entrance))
            .containsExactly("REFUSED", "SERVED")

        // the record is never edited, deleted or emptied — by any caller of the database the application connects as
        jdbc.update("UPDATE registry.book_disclosure SET legal_basis = 'друго' WHERE id = ?", id)
        jdbc.update("DELETE FROM registry.book_disclosure_unit WHERE book_disclosure = ?", id)
        jdbc.update("DELETE FROM registry.book_disclosure WHERE id = ?", id)
        assertThat(jdbc.queryForObject("SELECT legal_basis FROM registry.book_disclosure WHERE id = ?", String::class.java, id)).isEqualTo("чл. 7, ал. 4 ЗУЕС")
        assertThat(jdbc.queryForObject("SELECT count(*) FROM registry.book_disclosure_unit WHERE book_disclosure = ?", Int::class.java, id)).isEqualTo(1)
        jdbc.update("UPDATE registry.book_disclosure_unit SET unit_id = ? WHERE book_disclosure = ?", flat1, id)
        assertThat(jdbc.queryForList("SELECT unit_id FROM registry.book_disclosure_unit WHERE book_disclosure = ?", UUID::class.java, id)).containsExactly(flat2)
        assertThatThrownBy { jdbc.execute("TRUNCATE registry.book_disclosure_unit") }.hasMessageContaining("not emptied")
        assertThatThrownBy { jdbc.execute("TRUNCATE registry.book_disclosure CASCADE") }.hasMessageContaining("not emptied")

        // the list: to the manager and the controller, not to an owner
        mvc.perform(get("/api/registry/entrances/$entrance/book/disclosures").by("login-controller"))
            .andExpect(status().isOk).andExpect(jsonPath("$[0].officerName").value("инсп. Георги Георгиев")).andExpect(jsonPath("$[0].unitIds[0]").value(flat2.toString()))
        mvc.perform(get("/api/registry/entrances/$entrance/book/disclosures").by("login-owner")).andExpect(status().isForbidden)
    }
}
