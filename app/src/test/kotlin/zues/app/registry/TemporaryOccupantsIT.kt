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
 * Temporary occupants in the book against real PostgreSQL (PM-BOOK-002, PM-SEC-004): entered over HTTP by the manager,
 * refused to an owner and for a stay that ends before it began, served in the book by display name, a correction in the
 * place of the entry it replaces; an entry is never edited, deleted or emptied. Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class TemporaryOccupantsIT {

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

    private fun entry(name: String, corrects: UUID? = null) =
        """{"displayName":"$name","from":"${today.minusDays(10)}","to":"${today.minusDays(3)}"${corrects?.let { ",\"corrects\":\"$it\"" } ?: ""}}"""

    @Test
    fun `PM-BOOK-002 PM-SEC-004 a temporary occupant persists, is served in the book by display name, is corrected by a new entry and never edited, deleted or emptied`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 7", "А", "GA")).entranceId
        val flat = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000"))).single()
        val owner = ownership.registerParty(RegisterParty(entrance, "Иван Петров")).also { logins.tie(realm, "login-owner", it) }
        ownership.assignTitle(entrance, flat, AssignTitle(owner, "OWN", validFrom = "2020-01-01"))
        val manager = ownership.registerParty(RegisterParty(entrance, "Петър Колев")).also { logins.tie(realm, "login-manager", it) }
        jdbc.update(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, ?, ?, ?, ?)",
            UUID.randomUUID(), entrance, "BM", manager, today.minusMonths(1), today.plusMonths(11),
        )
        val record = { body: String, subject: String -> post("/api/registry/entrances/$entrance/units/$flat/temporary-occupants").contentType("application/json").content(body).by(subject) }
        val count = { jdbc.queryForObject("SELECT count(*) FROM registry.temporary_occupant WHERE entrance_id = ?", Int::class.java, entrance) }

        mvc.perform(record(entry("Георги Стойнов"), "login-owner")).andExpect(status().isForbidden)
        mvc.perform(record("""{"displayName":"Георги","from":"${today}","to":"${today.minusDays(1)}"}""", "login-manager")).andExpect(status().isBadRequest)
        assertThat(count()).isZero()

        val first = mvc.perform(record(entry("Георги Стойнов"), "login-manager")).andExpect(status().isCreated).andReturn()
            .response.contentAsString.substringAfter("\"entryId\":\"").substringBefore("\"").let(UUID::fromString)
        assertThat(jdbc.queryForObject("SELECT entered_by FROM registry.temporary_occupant WHERE id = ?", UUID::class.java, first)).isEqualTo(manager)
        mvc.perform(record(entry("Георги Стоянов", corrects = first), "login-manager")).andExpect(status().isCreated)

        mvc.perform(get("/api/registry/entrances/$entrance/book").param("purpose", "проверка").by("login-manager"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.units[0].temporaryOccupants.length()").value(1))
            .andExpect(jsonPath("$.units[0].temporaryOccupants[0].displayName").value("Георги Стоянов"))
            .andExpect(jsonPath("$.units[0].temporaryOccupants[0].from").value(today.minusDays(10).toString()))
            .andExpect(jsonPath("$.units[0].temporaryOccupants[0].to").value(today.minusDays(3).toString()))

        // an entry is never edited, deleted or emptied — by any caller of the database the application connects as
        assertThat(jdbc.update("UPDATE registry.temporary_occupant SET display_name = 'друго' WHERE id = ?", first)).isZero()
        assertThat(jdbc.update("DELETE FROM registry.temporary_occupant WHERE id = ?", first)).isZero()
        assertThat(jdbc.queryForObject("SELECT display_name FROM registry.temporary_occupant WHERE id = ?", String::class.java, first)).isEqualTo("Георги Стойнов")
        assertThat(count()).isEqualTo(2)
        assertThatThrownBy { jdbc.execute("TRUNCATE registry.temporary_occupant") }.hasMessageContaining("not emptied")
    }
}
