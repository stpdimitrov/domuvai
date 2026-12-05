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
 * Agreed owner–user rights in the book against real PostgreSQL (PM-BOOK-002, PM-SEC-004): entered over HTTP by the
 * manager, refused to an owner and for a party of another entrance, served in the book by name on its date, a correction
 * in the place of the entry it replaces; an entry is never edited, deleted or emptied. Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class OwnerUserRightsIT {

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

    private fun entry(owner: UUID, user: UUID, terms: String, corrects: UUID? = null) =
        """{"ownerPartyId":"$owner","userPartyId":"$user","agreedOn":"${today.minusDays(10)}","terms":"$terms","documentRef":"нот. акт № 12/2026"${corrects?.let { ",\"corrects\":\"$it\"" } ?: ""}}"""

    @Test
    fun `PM-BOOK-002 PM-SEC-004 an owner–user rights entry persists, is served in the book by name, is corrected by a new entry and never edited, deleted or emptied`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 7", "А", "GA")).entranceId
        val flat = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000"))).single()
        val owner = ownership.registerParty(RegisterParty(entrance, "Иван Петров")).also { logins.tie(realm, "login-owner", it) }
        ownership.assignTitle(entrance, flat, AssignTitle(owner, "OWN", validFrom = "2020-01-01"))
        val user = ownership.registerParty(RegisterParty(entrance, "Мария Иванова"))
        val manager = ownership.registerParty(RegisterParty(entrance, "Петър Колев")).also { logins.tie(realm, "login-manager", it) }
        jdbc.update(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, ?, ?, ?, ?)",
            UUID.randomUUID(), entrance, "BM", manager, today.minusMonths(1), today.plusMonths(11),
        )
        val elsewhere = ownership.registerParty(RegisterParty(registry.registerEntrance(RegisterEntrance("ул. Шипка 9", "Б", "GA")).entranceId, "Друг Човек"))
        val record = { body: String, subject: String -> post("/api/registry/entrances/$entrance/units/$flat/owner-user-rights").contentType("application/json").content(body).by(subject) }
        val count = { jdbc.queryForObject("SELECT count(*) FROM registry.owner_user_rights WHERE entrance_id = ?", Int::class.java, entrance) }

        mvc.perform(record(entry(owner, user, "ползва мазето"), "login-owner")).andExpect(status().isForbidden)
        mvc.perform(record(entry(owner, elsewhere, "ползва мазето"), "login-manager")).andExpect(status().isBadRequest)
        assertThat(count()).isZero()

        val first = mvc.perform(record(entry(owner, user, "ползва мазето"), "login-manager")).andExpect(status().isCreated).andReturn()
            .response.contentAsString.substringAfter("\"entryId\":\"").substringBefore("\"").let(UUID::fromString)
        assertThat(jdbc.queryForObject("SELECT entered_by FROM registry.owner_user_rights WHERE id = ?", UUID::class.java, first)).isEqualTo(manager)
        mvc.perform(record(entry(owner, user, "ползва мазето и тавана", corrects = first), "login-manager")).andExpect(status().isCreated)

        mvc.perform(get("/api/registry/entrances/$entrance/book").param("purpose", "проверка").by("login-manager"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.units[0].ownerUserRights.length()").value(1))
            .andExpect(jsonPath("$.units[0].ownerUserRights[0].terms").value("ползва мазето и тавана"))
            .andExpect(jsonPath("$.units[0].ownerUserRights[0].ownerName").value("Иван Петров"))
            .andExpect(jsonPath("$.units[0].ownerUserRights[0].userName").value("Мария Иванова"))
            .andExpect(jsonPath("$.units[0].ownerUserRights[0].documentRef").value("нот. акт № 12/2026"))

        // an entry is never edited, deleted or emptied — by any caller of the database the application connects as
        assertThat(jdbc.update("UPDATE registry.owner_user_rights SET terms = 'друго' WHERE id = ?", first)).isZero()
        assertThat(jdbc.update("DELETE FROM registry.owner_user_rights WHERE id = ?", first)).isZero()
        assertThat(jdbc.queryForObject("SELECT terms FROM registry.owner_user_rights WHERE id = ?", String::class.java, first)).isEqualTo("ползва мазето")
        assertThat(count()).isEqualTo(2)
        assertThatThrownBy { jdbc.execute("TRUNCATE registry.owner_user_rights") }.hasMessageContaining("not emptied")
    }
}
