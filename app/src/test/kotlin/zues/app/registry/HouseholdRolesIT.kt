package zues.app.registry

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.SharedPostgres
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Decision
import zues.app.policy.Held
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.app.policy.Role
import java.time.LocalDate
import java.util.UUID

/**
 * The occupant's role on a real Postgres, through the policy as the application wires it: a household member tied to
 * a party reads their own unit's charges while they live there, and nothing else; an owner who lives in their unit
 * keeps their title's roles. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class HouseholdRolesIT {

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
    @Autowired lateinit var json: ObjectMapper
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var policy: Policy
    @Autowired lateinit var households: HouseholdRoles

    private fun created(path: String, body: String) = json.readTree(
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated).andReturn().response.contentAsString,
    )

    private fun entrance() = UUID.fromString(
        created("/api/registry/entrances", """{"address":"ул. Раковски 1","label":"А","managementForm":"GA"}""").get("entranceId").asText(),
    )

    private fun units(entranceId: UUID): List<UUID> = created(
        "/api/registry/entrances/$entranceId/units",
        """{"units":[{"designation":"ап. 1","unitType":"FLAT","idealParts":"62.5000","separateEntrance":false},
                     {"designation":"ап. 2","unitType":"FLAT","idealParts":"37.5000","separateEntrance":false}]}""",
    ).get("unitIds").map { UUID.fromString(it.asText()) }

    private fun party(name: String, entranceId: UUID) = UUID.fromString(
        created("/api/registry/parties", """{"entranceId":"$entranceId","fullName":"$name","idType":"EGN","idValue":"7501010010"}""").get("partyId").asText(),
    )

    private fun member(entranceId: UUID, unitId: UUID, partyId: UUID?, from: String, to: String? = null) = jdbc.update(
        "INSERT INTO registry.household_member(id, entrance_id, unit_id, party_id, is_child_under_6, valid_from, valid_to) VALUES (gen_random_uuid(), ?, ?, ?, false, ?::date, ?::date)",
        entranceId, unitId, partyId, from, to,
    )

    private fun day(iso: String) = LocalDate.parse(iso)

    @Test
    fun `PM-SEC-002 a tied household member reads their unit's charges while they live there — not another unit's, not the book, the votes or the assemblies`() {
        val block = entrance()
        val (flat1, flat2) = units(block)
        val maria = party("Мария Георгиева", block)
        member(block, flat1, maria, "2026-01-01", "2026-09-01")
        member(block, flat1, null, "2026-01-01")                                              // counted, nobody a login can be
        val occupant = Asking(null, maria)
        fun charges(unit: UUID, on: String) = policy.decide(occupant, Action.READ_UNIT_CHARGES, Resource.OfUnit(block, unit), day(on))

        assertThat(policy.rolesOf(occupant, block, day("2026-05-01"))).containsExactly(Held(Role.OCC, block, setOf(flat1)))
        assertThat(charges(flat1, "2026-05-01")).isEqualTo(Decision(true, "PM-SEC-002", Role.OCC, Policy.MATRIX_VERSION))
        assertThat(charges(flat2, "2026-05-01").allowed).describedAs("another unit").isFalse()
        assertThat(charges(flat1, "2026-09-01").allowed).describedAs("the stay ended").isFalse()
        assertThat(charges(flat1, "2025-12-31").allowed).describedAs("before it began").isFalse()
        for (action in listOf(Action.READ_BOOK, Action.READ_UNIT_BOOK_DATA, Action.READ_VOTES, Action.RECORD_VOTE, Action.READ_ASSEMBLY, Action.READ_FUND, Action.READ_ENTRANCE_ARREARS))
            assertThat(policy.decide(occupant, action, Resource.OfUnit(block, flat1), day("2026-05-01")).allowed).describedAs("$action").isFalse()
        assertThat(policy.rolesOf(occupant, entrance(), day("2026-05-01"))).describedAs("another entrance").isEmpty()
    }

    @Test
    fun `PM-SEC-002 an occupant's stay began on the first day of the continuous household entries in force — none once they left, none in another unit`() {
        val block = entrance()
        val (flat1, flat2) = units(block)
        val maria = party("Мария Георгиева", block)
        member(block, flat1, maria, "2025-01-01", "2026-01-01")                               // an earlier stay, ended
        member(block, flat1, maria, "2026-06-15", "2026-09-01")
        member(block, flat1, maria, "2026-09-01")                                              // adjacent: the same stay, recorded again
        val occupant = Asking(null, maria)

        assertThat(households.stayBegan(occupant, block, flat1, day("2026-07-01"))).isEqualTo(day("2026-06-15"))
        assertThat(households.stayBegan(occupant, block, flat1, day("2026-10-15"))).describedAs("one stay in two rows").isEqualTo(day("2026-06-15"))
        assertThat(households.stayBegan(occupant, block, flat1, day("2025-07-01"))).isEqualTo(day("2025-01-01"))
        assertThat(households.stayBegan(occupant, block, flat1, day("2026-03-01"))).describedAs("between the stays").isNull()
        assertThat(households.stayBegan(occupant, block, flat2, day("2026-07-01"))).describedAs("another unit").isNull()
        assertThat(households.stayBegan(Asking(null, null), block, flat1, day("2026-07-01"))).describedAs("no party").isNull()
    }

    @Test
    fun `PM-BOOK-002 a member with no party holds nothing, and an owner living in their unit keeps the title's roles beside the occupant's`() {
        val block = entrance()
        val (flat1, _) = units(block)
        member(block, flat1, null, "2026-01-01")
        assertThat(policy.rolesOf(Asking(null, party("Никой", block)), block, day("2026-05-01"))).isEmpty()

        val ivan = party("Иван Петров", block)
        created("/api/registry/entrances/$block/units/$flat1/titles", """{"partyId":"$ivan","titleRole":"OWN","share":"1","validFrom":"2026-01-01","validTo":null}""")
        member(block, flat1, ivan, "2026-01-01")
        assertThat(policy.rolesOf(Asking(null, ivan), block, day("2026-05-01")))
            .containsExactlyInAnyOrder(Held(Role.OWN, block, setOf(flat1)), Held(Role.OCC, block, setOf(flat1)))
        assertThat(policy.decide(Asking(null, ivan), Action.READ_UNIT_BOOK_DATA, Resource.OfUnit(block, flat1), day("2026-05-01")).allowed).isTrue()
    }
}
