package zues.app.registry

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.web.servlet.HandlerMapping
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import zues.app.EntranceScope
import zues.app.RequestEntranceScope
import zues.app.identity_org.Logins
import zues.app.identity_org.PartyNames
import zues.app.policy.Asking
import zues.app.policy.Login
import java.util.UUID

private const val REGISTRY_RLS_REALM_IT = "https://id.example.test/realms/domuvai"

/**
 * Row-level security on the registry schema (RLS-02; ADR-002 §2), against real PostgreSQL: another entrance's registry
 * rows are neither read — with no filter in the query — nor written, a connection that names no entrance sees none, and
 * the paths that name no entrance still find their rows in the scope they are given. The login is the container's
 * superuser, so this also shows the application never reads the registry as the login outside a SYSTEM scope.
 * Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.issuer-uri=$REGISTRY_RLS_REALM_IT", "domuvai.auth.audience=domuvai-api", "domuvai.auth.mode="])
@AutoConfigureMockMvc
class RegistryIsolationIT {

    companion object {
        @Container
        @JvmStatic
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer(DockerImageName.parse("postgres:16"))

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,intake,app,public"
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
    @Autowired lateinit var requestScope: RequestEntranceScope
    @Autowired lateinit var names: PartyNames

    private val run = UUID.randomUUID().toString().take(8)

    private data class Booked(val entrance: UUID, val flat: UUID, val owner: UUID)

    /** An entrance with one flat and its owner in the book: rows in unit, party and title. */
    private fun booked(): Booked {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка $run-${UUID.randomUUID()}", "А", "GA")).entranceId
        val flat = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000"))).single()
        val owner = ownership.registerParty(RegisterParty(entrance, "Собственик $run"))
        ownership.assignTitle(entrance, flat, AssignTitle(owner, "OWN", "1"))
        return Booked(entrance, flat, owner)
    }

    /** Every registry table that carries entrance_id — read from the catalogue, so a table added later is in. */
    private fun registryTables(): List<String> = jdbc.queryForList(
        """SELECT format('%I.%I', c.table_schema, c.table_name) FROM information_schema.columns c
             JOIN information_schema.tables t ON t.table_schema = c.table_schema AND t.table_name = c.table_name
            WHERE c.table_schema = 'registry' AND c.column_name = 'entrance_id' AND t.table_type = 'BASE TABLE'""",
        String::class.java,
    )

    @Test
    fun `PM-PMC-007 every registry table with entrance_id is under a forced policy, and A's scope reads none of B's rows - zero, not filtered in code`() {
        val a = booked()
        val b = booked()
        val tables = registryTables()
        // A table outside the policy is one the migration names, each reached without a key of its own — or the event
        // registry's own outbox, made at start in the first schema of the search path, which holds no book entry
        val bare = jdbc.queryForList(
            """SELECT c.relname::text FROM pg_class c WHERE c.relnamespace = 'registry'::regnamespace AND c.relkind = 'r' AND c.relname <> 'event_publication'
                 AND NOT (c.relrowsecurity AND c.relforcerowsecurity AND EXISTS (SELECT 1 FROM pg_policy p WHERE p.polrelid = c.oid))""",
            String::class.java,
        )
        assertThat(tables).contains("registry.unit", "registry.title", "registry.party", "registry.household_member")
        assertThat(bare).containsExactlyInAnyOrder("entrance", "condominium", "reverted_import")

        EntranceScope.within(EntranceScope.of(a.entrance)) {
            tables.forEach { table ->
                val seen = jdbc.queryForList("SELECT DISTINCT entrance_id FROM $table", UUID::class.java)   // no WHERE: the database chooses
                assertThat(seen).describedAs(table).doesNotContain(b.entrance).allMatch { it == a.entrance }
            }
            assertThat(jdbc.queryForObject("SELECT count(*) FROM registry.title", Long::class.java)).isEqualTo(1)
            assertThat(jdbc.queryForObject("SELECT count(*) FROM registry.unit WHERE id = ?", Long::class.java, b.flat)).isZero()
        }
    }

    @Test
    fun `PM-PMC-007 a title over B's flat written under A's scope is refused by the database`() {
        val a = booked()
        val b = booked()
        EntranceScope.within(EntranceScope.of(a.entrance)) {
            assertThatThrownBy {
                jdbc.update(
                    "INSERT INTO registry.title (id, entrance_id, unit_id, party_id, title_role, share, valid_from) VALUES (gen_random_uuid(), ?, ?, ?, 'OWN', 1, current_date)",
                    b.entrance, b.flat, b.owner,
                )
            }.hasStackTraceContaining("violates row-level security policy")
        }
        EntranceScope.within(EntranceScope.System("test: B's book as it stands")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM registry.title WHERE entrance_id = ?", Long::class.java, b.entrance)).isEqualTo(1)
        }
    }

    @Test
    fun `PM-SEC-001 a connection that names no entrance sees no registry row at all`() {
        booked()
        val tables = registryTables() + "registry.book_disclosure_unit"
        EntranceScope.within(EntranceScope.None) {
            tables.forEach { table ->
                assertThat(jdbc.queryForObject("SELECT count(*) FROM $table", Long::class.java)).describedAs(table).isZero()
            }
        }
        EntranceScope.within(EntranceScope.System("test: the rows are there")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM registry.title", Long::class.java)).isPositive()
        }
    }

    @Test
    fun `PM-PMC-007 a path naming a unit is scoped to its entrance, and a person's own units are read in their titles' entrances only`() {
        val a = booked()
        booked()
        val path = MockHttpServletRequest().apply { setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, mapOf("unitId" to a.flat.toString())) }
        assertThat(EntranceScope.within(EntranceScope.None) { requestScope.of(path) }).isEqualTo(EntranceScope.of(a.entrance))

        logins.tie(REGISTRY_RLS_REALM_IT, "owner-$run", a.owner)
        val body = mvc.perform(get("/api/registry/me/units").with(jwt().jwt { it.subject("owner-$run").issuer(REGISTRY_RLS_REALM_IT) }))
            .andExpect(status().isOk).andReturn().response.contentAsString
        assertThat(json.readTree(body).map { UUID.fromString(it["unitId"].asText()) }).containsExactly(a.flat)
    }

    @Test
    fun `PM-PMC-007 B's manager registered in A's book is named beside B's mandates in B's scope - and only the ids B's own rows carry`() {
        val a = booked()
        val b = booked()
        // the e2e's seed: the person signing in owns in A and manages B (PM-GOV-006 does not limit a manager to B's owners)
        jdbc.update(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (gen_random_uuid(), ?, 'BM', ?, date '2020-01-01', date '2099-01-01')",
            b.entrance, a.owner,
        )
        val manager = Asking(Login(REGISTRY_RLS_REALM_IT, "manager-$run"), a.owner)
        val named = EntranceScope.within(EntranceScope.of(b.entrance)) { names.named(b.entrance, manager, listOf(a.owner), "test: the mandates read") }
        assertThat(named).isEqualTo(mapOf(a.owner to "Собственик $run"))
        // and still none of A's book through B's scope
        EntranceScope.within(EntranceScope.of(b.entrance)) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM registry.party WHERE id = ?", Long::class.java, a.owner)).isZero()
        }
    }
}
