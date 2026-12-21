package zues.app.registry

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataAccessException
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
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
 * Who files a declaration for the book, against real PostgreSQL — through the sign-in, the titles and mandates that give
 * roles, and the policy (PM-BOOK-003, PM-BOOK-005, ADR-002). Docker-gated — runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class DeclarationFilingIT {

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
    @Autowired lateinit var json: ObjectMapper
    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var ownership: OwnershipService
    @Autowired lateinit var logins: Logins
    @Autowired lateinit var jdbc: JdbcTemplate

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    private val aside by lazy { registry.registerEntrance(RegisterEntrance("ул. Другаде 1", "Б", "GA")).entranceId }   // BOOK-02e: a party is registered in an entrance
    private fun person(name: String, subject: String, entrance: UUID = aside): UUID = ownership.registerParty(RegisterParty(entrance, name)).also { logins.tie(realm, subject, it) }

    private fun mandate(entrance: UUID, body: String, party: UUID) {
        jdbc.update(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, ?, ?, ?, ?)",
            UUID.randomUUID(), entrance, body, party, today.minusMonths(1), today.plusMonths(11),
        )
    }

    private fun file(entrance: UUID, unit: UUID, by: String, named: UUID? = null): ResultActions = mvc.perform(
        post("/api/registry/entrances/$entrance/book/declarations").with(jwt().jwt { it.subject(by).issuer(realm) })
            .contentType(MediaType.APPLICATION_JSON)
            .content("""{"unitId":"$unit"${named?.let { ""","partyId":"$it"""" } ?: ""}}"""),
    )

    private fun filed(id: String): Pair<UUID, UUID?> = jdbc.queryForMap("SELECT party_id, filed_by FROM registry.book_declaration WHERE id = ?::uuid", id)
        .let { it["party_id"] as UUID to it["filed_by"] as UUID? }

    private fun id(result: ResultActions) = json.readTree(result.andExpect(status().isCreated).andReturn().response.contentAsString).get("id").asText()

    @Test
    fun `PM-BOOK-003 an owner or a user files their own declaration for a unit they hold, and nobody else's`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Витоша 2", "А", "GA")).entranceId
        val (flat1, flat2) = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "60.0000"), RegisterUnit("ап. 2", "APARTMENT", idealParts = "40.0000")))
        val owner = person("Иван Петров", "owner", entrance)
        val other = person("Георги Стоянов", "other-owner", entrance)
        val user = person("Анна Петрова", "user", entrance)
        ownership.assignTitle(entrance, flat1, AssignTitle(owner, "OWN", validFrom = "2020-01-01"))
        ownership.assignTitle(entrance, flat2, AssignTitle(other, "OWN", validFrom = "2020-01-01"))
        ownership.assignTitle(entrance, flat1, AssignTitle(user, "USR", validFrom = "2020-01-01"))

        assertThat(filed(id(file(entrance, flat1, "owner")))).isEqualTo(owner to owner)          // their own, filed by themselves
        assertThat(filed(id(file(entrance, flat1, "user")))).isEqualTo(user to user)
        file(entrance, flat2, "owner").andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-BOOK-003"))   // a unit they do not hold
        file(entrance, flat1, "owner", named = other).andExpect(status().isForbidden)            // in somebody else's name
        file(entrance, UUID.randomUUID(), "owner").andExpect(status().isForbidden)               // a unit not there: told nothing
        file(entrance, flat1, "a-login-tied-to-nobody").andExpect(status().isForbidden)
    }

    @Test
    fun `PM-BOOK-005 the manager or the board record a declaration handed in, in the name of an owner or user of the unit — the controller and the cashier do not`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Витоша 4", "А", "GA")).entranceId
        val (flat1) = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000")))
        val owner = person("Иван Петров", "r-owner", entrance)
        ownership.assignTitle(entrance, flat1, AssignTitle(owner, "OWN", validFrom = "2020-01-01"))
        val manager = person("Мария Иванова", "r-manager").also { mandate(entrance, "BM", it) }
        val board = person("Радка Тонева", "r-board").also { mandate(entrance, "MB", it) }
        person("Елена Колева", "r-controller").also { mandate(entrance, "CTL", it) }
        person("Стефан Илиев", "r-cashier").also { mandate(entrance, "CSH", it) }

        assertThat(filed(id(file(entrance, flat1, "r-manager", named = owner)))).isEqualTo(owner to manager)   // the filer is on the record
        assertThat(filed(id(file(entrance, flat1, "r-board", named = owner)))).isEqualTo(owner to board)
        file(entrance, flat1, "r-controller", named = owner).andExpect(status().isForbidden)
        file(entrance, flat1, "r-cashier", named = owner).andExpect(status().isForbidden)
        file(entrance, UUID.randomUUID(), "r-manager", named = owner).andExpect(status().isNotFound)          // the manager may be told
        file(entrance, flat1, "r-manager", named = person("Петя Колева", "r-nobody-here")).andExpect(status().isNotFound)   // holds no title on it
        file(entrance, flat1, "r-manager", named = UUID.randomUUID()).andExpect(status().isNotFound)           // the same answer for no such party
        file(entrance, flat1, "r-manager").andExpect(status().isForbidden)                                     // no office is a declarant of its own
    }

    private fun decide(entrance: UUID, declaration: String, by: String, outcome: String = "APPROVED"): ResultActions = mvc.perform(
        post("/api/registry/entrances/$entrance/book/declarations/$declaration/decision").with(jwt().jwt { it.subject(by).issuer(realm) })
            .contentType(MediaType.APPLICATION_JSON).content("""{"outcome":"$outcome","reason":"сверена с нотариалния акт"}"""),
    )

    private fun overdue(entrance: UUID, on: LocalDate, by: String): ResultActions = mvc.perform(
        get("/api/registry/entrances/$entrance/book/declarations/overdue").param("on", on.toString()).with(jwt().jwt { it.subject(by).issuer(realm) }),
    )

    private fun approvalEntrance(tag: String): Triple<UUID, UUID, UUID> {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Витоша $tag", "А", "GA")).entranceId
        val (flat1) = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000")))
        val owner = person("Иван Петров", "$tag-owner", entrance)
        ownership.assignTitle(entrance, flat1, AssignTitle(owner, "OWN", validFrom = today.minusMonths(2).toString()))  // long past due
        person("Мария Иванова", "$tag-manager").also { mandate(entrance, "BM", it) }
        person("Елена Колева", "$tag-controller").also { mandate(entrance, "CTL", it) }
        return Triple(entrance, flat1, owner)
    }

    @Test
    fun `PM-BOOK-009 a declaration a resident files online lands pending, and counts once the manager approves it`() {
        val (entrance, flat1, owner) = approvalEntrance("9a")
        val filedByOwner = file(entrance, flat1, "9a-owner").andExpect(status().isCreated).andExpect(jsonPath("$.state").value("PENDING"))
        val id = json.readTree(filedByOwner.andReturn().response.contentAsString).get("id").asText()
        overdue(entrance, today, "9a-manager").andExpect(status().isOk)
            .andExpect(jsonPath("$[0].partyName").value("Иван Петров")).andExpect(jsonPath("$[0].pending").value(true))   // filed, not entered

        decide(entrance, id, "9a-owner").andExpect(status().isForbidden)            // not their own to approve
        decide(entrance, id, "9a-controller").andExpect(status().isForbidden)       // the controller writes nothing
        decide(entrance, id, "9a-manager").andExpect(status().isCreated)
            .andExpect(jsonPath("$.state").value("APPROVED")).andExpect(jsonPath("$.reason").value("сверена с нотариалния акт"))
        decide(entrance, id, "9a-manager", "REJECTED").andExpect(status().isConflict)   // answered once

        overdue(entrance, today, "9a-manager").andExpect(status().isOk).andExpect(jsonPath("$.length()").value(0))
        mvc.perform(get("/api/registry/entrances/$entrance/book/declarations").param("unitId", flat1.toString()).with(jwt().jwt { it.subject("9a-controller").issuer(realm) }))
            .andExpect(status().isOk).andExpect(jsonPath("$[0].state").value("APPROVED")).andExpect(jsonPath("$[0].partyId").value(owner.toString()))

        val recorded = id(file(entrance, flat1, "9a-manager", named = owner))      // recorded by the manager: entered as filed
        decide(entrance, recorded, "9a-manager").andExpect(status().isConflict)
    }

    @Test
    fun `PM-SEC-004 the answer to a declaration is a row of its own that cannot be changed or deleted, and the filed declaration is unchanged`() {
        val (entrance, flat1, _) = approvalEntrance("9b")
        val id = json.readTree(file(entrance, flat1, "9b-owner").andReturn().response.contentAsString).get("id").asText()
        val before = jdbc.queryForMap("SELECT * FROM registry.book_declaration WHERE id = ?::uuid", id)
        decide(entrance, id, "9b-manager", "REJECTED").andExpect(status().isCreated).andExpect(jsonPath("$.state").value("REJECTED"))

        assertThat(jdbc.queryForMap("SELECT * FROM registry.book_declaration WHERE id = ?::uuid", id)).isEqualTo(before)
        jdbc.update("UPDATE registry.book_declaration_decision SET outcome = 'APPROVED' WHERE declaration_id = ?::uuid", id)
        jdbc.update("DELETE FROM registry.book_declaration_decision WHERE declaration_id = ?::uuid", id)
        assertThat(jdbc.queryForList("SELECT outcome FROM registry.book_declaration_decision WHERE declaration_id = ?::uuid", String::class.java, id))
            .containsExactly("REJECTED")
        assertThatThrownBy { jdbc.execute("TRUNCATE registry.book_declaration_decision") }.isInstanceOf(DataAccessException::class.java)
        overdue(entrance, today, "9b-manager").andExpect(jsonPath("$[0].pending").value(false))   // rejected: still owed
    }

    private fun listed(entrance: UUID, unit: UUID?, by: String): ResultActions = mvc.perform(
        get("/api/registry/entrances/$entrance/book/declarations").apply { unit?.let { param("unitId", it.toString()) } }
            .with(jwt().jwt { it.subject(by).issuer(realm) }),
    )

    @Test
    fun `PM-BOOK-009 an owner who filed online reads where their own unit's declaration stands — pending, then approved`() {
        val (entrance, flat1, owner) = approvalEntrance("9c")
        val id = id(file(entrance, flat1, "9c-owner"))
        listed(entrance, flat1, "9c-owner").andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].state").value("PENDING")).andExpect(jsonPath("$[0].partyId").value(owner.toString()))
        decide(entrance, id, "9c-manager").andExpect(status().isCreated)
        listed(entrance, flat1, "9c-owner").andExpect(status().isOk).andExpect(jsonPath("$[0].state").value("APPROVED"))
        assertThat(jdbc.queryForList("SELECT outcome FROM registry.book_access WHERE entrance_id = ? AND kind = 'DECLARATIONS_LIST' AND actor = ?", String::class.java, entrance, owner))
            .containsExactly("SERVED", "SERVED")   // the owner's read is entered in the book's access log like anybody's
    }

    @Test
    fun `PM-SEC-002 an owner reads no other unit's declarations nor the whole entrance's, and a user of the unit reads none`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Витоша 9d", "А", "GA")).entranceId
        val (flat1, flat2) = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "60.0000"), RegisterUnit("ап. 2", "APARTMENT", idealParts = "40.0000")))
        val owner = person("Иван Петров", "9d-owner", entrance)
        ownership.assignTitle(entrance, flat1, AssignTitle(owner, "OWN", validFrom = today.minusMonths(2).toString()))
        person("Мария Иванова", "9d-manager").also { mandate(entrance, "BM", it) }
        val other = person("Петър Стоянов", "9d-other", entrance)
        ownership.assignTitle(entrance, flat2, AssignTitle(other, "OWN", validFrom = today.minusMonths(2).toString()))
        ownership.assignTitle(entrance, flat1, AssignTitle(person("Гергана Илиева", "9d-user", entrance), "USR", validFrom = today.minusMonths(2).toString()))
        file(entrance, flat2, "9d-other").andExpect(status().isCreated)

        listed(entrance, flat2, "9d-owner").andExpect(status().isForbidden)                  // a neighbour's unit
        listed(entrance, null, "9d-owner").andExpect(status().isForbidden)                   // the whole entrance
        listed(entrance, UUID.randomUUID(), "9d-owner").andExpect(status().isForbidden)      // no such unit: told nothing more
        listed(entrance, flat1, "9d-user").andExpect(status().isForbidden)                   // a user is not among the book's readers
        listed(entrance, flat2, "9d-manager").andExpect(status().isOk).andExpect(jsonPath("$[0].partyId").value(other.toString()))
        assertThat(jdbc.queryForList("SELECT outcome FROM registry.book_access WHERE entrance_id = ? AND kind = 'DECLARATIONS_LIST' AND actor = ?", String::class.java, entrance, owner))
            .containsOnly("REFUSED").hasSize(3)
    }
}
