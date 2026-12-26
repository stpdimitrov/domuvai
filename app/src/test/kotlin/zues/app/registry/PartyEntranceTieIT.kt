package zues.app.registry

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.io.ClassPathResource
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.identity_org.Logins
import java.time.LocalDate
import java.util.UUID

private const val TIE_REALM_IT = "https://id.example.test/realms/domuvai"

/**
 * REG-ORPHAN (#451, the owner's decision of 2026-12-26, "Link them, list the rest") against real PostgreSQL: a party
 * BOOK-02e left in no entrance is tied to the one entrance its mandates show, the tie recorded with them; one shown in
 * none or several is left alone and listed to the administrator, by id. Docker-gated — runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.issuer-uri=$TIE_REALM_IT", "domuvai.auth.audience=domuvai-api", "domuvai.auth.mode=", "domuvai.auth.admins=operator-t"])
@AutoConfigureMockMvc
class PartyEntranceTieIT {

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
    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var ownership: OwnershipService
    @Autowired lateinit var logins: Logins
    @Autowired lateinit var tie: PartyEntranceTie

    private val run = UUID.randomUUID().toString().take(8)

    private fun <T> system(work: () -> T): T = EntranceScope.within(EntranceScope.System("PartyEntranceTieIT")) { work() }

    private fun entrance(): UUID = registry.registerEntrance(RegisterEntrance("ул. Тиха $run-${UUID.randomUUID()}", "А", "GA")).entranceId

    /** A party as BOOK-02e left it: registered before parties named their entrance, so it has none. */
    private fun orphan(name: String): UUID = UUID.randomUUID().also { id ->
        system {
            jdbc.execute("ALTER TABLE registry.party DROP CONSTRAINT party_registered_in_an_entrance")
            jdbc.update("INSERT INTO registry.party (id, full_name, id_type, id_value) VALUES (?, ?, 'EGN', '7501010010')", id, name)
            jdbc.execute("ALTER TABLE registry.party ADD CONSTRAINT party_registered_in_an_entrance CHECK (entrance_id IS NOT NULL) NOT VALID")
        }
    }

    private fun mandate(entrance: UUID, body: String, party: UUID): UUID = UUID.randomUUID().also { id ->
        system {
            jdbc.update(
                "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, ?, ?, ?, ?)",
                id, entrance, body, party, LocalDate.of(2024, 1, 1), LocalDate.of(2025, 12, 31),
            )
        }
    }

    private fun entranceOf(party: UUID): UUID? = system { jdbc.queryForObject("SELECT entrance_id FROM registry.party WHERE id = ?", UUID::class.java, party) }

    private fun ties(party: UUID): List<Map<String, Any>> = system {
        jdbc.queryForList("SELECT entrance_id, mandate_ids::text AS mandates FROM registry.party_entrance_tie WHERE party_id = ?", party)
    }

    private fun validated(): Boolean = system {
        jdbc.queryForObject("SELECT convalidated FROM pg_constraint WHERE conname = 'party_registered_in_an_entrance'", Boolean::class.java)!!
    }

    private fun signed(subject: String) = jwt().jwt { it.subject(subject).issuer(TIE_REALM_IT) }

    @Test
    fun `PM-BOOK-002 a party in no entrance is tied to the one entrance its mandates show, the tie recorded with them — none or several leave it alone`() {
        val (a, b) = entrance() to entrance()
        val single = orphan("Един мандат")
        val (ended, control) = mandate(a, "BM", single) to mandate(a, "CTL", single)
        val spread = orphan("Два входа").also { mandate(a, "BM", it); mandate(b, "MB", it) }
        val loginOnly = orphan("Само вход").also { logins.tie(TIE_REALM_IT, "login-$run", it) }

        val left = tie.tie()

        assertThat(entranceOf(single)).isEqualTo(a)
        assertThat(ties(single)).singleElement().satisfies({ row ->
            assertThat(row["entrance_id"]).isEqualTo(a)
            assertThat((row["mandates"] as String).trim('{', '}').split(",").map(UUID::fromString)).containsExactlyInAnyOrder(ended, control)
        })
        assertThat(entranceOf(spread)).isNull()                // never guessed
        assertThat(entranceOf(loginOnly)).isNull()             // a login names a party and no entrance
        assertThat(ties(spread) + ties(loginOnly)).isEmpty()
        assertThat(left).contains(UnattachedParty(spread, listOf(a, b).sorted()), UnattachedParty(loginOnly, emptyList()))
        assertThat(left.map { it.partyId }).doesNotContain(single)

        tie.tie()                                              // run again, as at every start: nothing moves, nothing is recorded twice
        assertThat(ties(single)).hasSize(1)
        assertThat(system { jdbc.queryForObject("SELECT count(*) FROM registry.party WHERE id = ?", Int::class.java, spread) }).isEqualTo(1)  // nothing deleted
    }

    @Test
    fun `PM-BOOK-011 the parties left in no entrance are listed to the administrator alone — ids and entrances, never a name or an identity number`() {
        val a = entrance()
        val spread = orphan("Петър Тайнов").also { mandate(a, "BM", it); mandate(entrance(), "BM", it) }
        val manager = ownership.registerParty(RegisterParty(a, "Управител $run")).also { mandate(a, "BM", it); logins.tie(TIE_REALM_IT, "manager-$run", it) }
        assertThat(manager).isNotNull()

        val body = mvc.perform(get("/api/registry/parties/unattached").with(signed("operator-t"))).andExpect(status().isOk).andReturn().response.contentAsString
        val listed = json.readTree(body).single { it["partyId"].asText() == spread.toString() }
        assertThat(listed.fieldNames().asSequence().toList()).containsExactlyInAnyOrder("partyId", "entrancesShown")
        assertThat(listed["entrancesShown"].map { it.asText() }).hasSize(2).contains(a.toString())
        assertThat(body).doesNotContain("Петър Тайнов").doesNotContain("7501010010")

        mvc.perform(get("/api/registry/parties/unattached").with(signed("manager-$run"))).andExpect(status().isForbidden)
        mvc.perform(get("/api/registry/parties/unattached").with(signed("nobody-$run"))).andExpect(status().isForbidden)
    }

    @Test
    fun `PM-BOOK-002 the check that a party names its entrance is validated by the migration only where no party is left without one`() {
        val migration = ClassPathResource("db/migration/V202612262147__party_entrance_tie.sql").getContentAsString(Charsets.UTF_8)
        val validation = migration.substring(migration.lastIndexOf("DO $$"))
        val a = entrance()
        orphan("Без вход")

        system { jdbc.execute(validation) }
        assertThat(validated()).isFalse()                      // the database refuses to validate over a NULL: it stays NOT VALID

        system { jdbc.update("UPDATE registry.party SET entrance_id = ? WHERE entrance_id IS NULL", a) }
        system { jdbc.execute(validation) }
        assertThat(validated()).isTrue()
    }
}
