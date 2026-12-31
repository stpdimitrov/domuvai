package zues.app.registry

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.http.MediaType
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.web.servlet.HandlerMapping
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.RequestEntranceScope
import zues.app.SharedPostgres
import zues.app.identity_org.Logins
import zues.app.identity_org.PartyNames
import zues.app.policy.Asking
import zues.app.policy.Login
import java.util.UUID

private const val REGISTRY_RLS_REALM_IT = "https://id.example.test/realms/domuvai"
private const val REGISTRY_RLS_ADMIN = "operator-reg-rls"

/**
 * Row-level security on the registry schema (RLS-02; ADR-002 §2), against real PostgreSQL: another entrance's registry
 * rows are neither read — with no filter in the query — nor written, a connection that names no entrance sees none, and
 * the paths that name no entrance still find their rows in the scope they are given. The login is the container's
 * superuser, so this also shows the application never reads the registry as the login outside a SYSTEM scope.
 * Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.issuer-uri=$REGISTRY_RLS_REALM_IT", "domuvai.auth.audience=domuvai-api", "domuvai.auth.mode=", "domuvai.auth.admins=$REGISTRY_RLS_ADMIN"])
@AutoConfigureMockMvc
class RegistryIsolationIT {

    companion object {
        @JvmStatic
        val postgres = SharedPostgres.database()

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,intake,app,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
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
    @Autowired lateinit var registrations: Registrations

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
        assertThat(bare).containsExactlyInAnyOrder("entrance", "reverted_import")   // condominium: through its entrances (REG-13)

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
        val tables = registryTables() + "registry.book_disclosure_unit" + "registry.condominium"
        EntranceScope.within(EntranceScope.None) {
            tables.forEach { table ->
                assertThat(jdbc.queryForObject("SELECT count(*) FROM $table", Long::class.java)).describedAs(table).isZero()
            }
        }
        EntranceScope.within(EntranceScope.System("test: the rows are there")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM registry.title", Long::class.java)).isPositive()
        }
    }

    private fun condominiumOf(entrance: UUID): UUID =
        jdbc.queryForObject("SELECT condominium_id FROM registry.entrance WHERE id = ?", UUID::class.java, entrance)!!

    @Test
    fun `PM-PMC-007 A's scope reads its own building and none of B's, and cannot change, remove or found one it reaches through no entrance`() {
        val a = booked()
        val b = booked()
        val condominiumA = condominiumOf(a.entrance)
        val condominiumB = condominiumOf(b.entrance)
        EntranceScope.within(EntranceScope.of(a.entrance)) {
            // no WHERE: the database chooses
            assertThat(jdbc.queryForList("SELECT id FROM registry.condominium", UUID::class.java)).containsExactly(condominiumA)
            assertThat(jdbc.queryForObject("SELECT count(*) FROM registry.condominium WHERE id = ?", Long::class.java, condominiumB)).isZero()
            assertThat(jdbc.update("UPDATE registry.condominium SET cadastral_id = 'чужд' WHERE id = ?", condominiumB)).isZero()
            assertThat(jdbc.update("DELETE FROM registry.condominium WHERE id = ?", condominiumB)).isZero()
            assertThatThrownBy { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (gen_random_uuid(), 'ул. Ничия 1')") }
                .hasStackTraceContaining("violates row-level security policy")
            // its own building: read and written through its entrance
            assertThat(jdbc.update("UPDATE registry.condominium SET cadastral_id = 'свой' WHERE id = ?", condominiumA)).isEqualTo(1)
        }
        EntranceScope.within(EntranceScope.System("test: B's building as it stands")) {
            assertThat(jdbc.queryForObject("SELECT cadastral_id FROM registry.condominium WHERE id = ?", String::class.java, condominiumB)).isNull()
        }
    }

    @Test
    fun `PM-PMC-007 a building and its first entrance are registered from a request naming no entrance, and a second entrance joins it`() {
        // the real path: POST /api/registry/entrances names no entrance, so the request's scope is None
        fun posted(body: String): EntranceCreated = json.readTree(
            mvc.perform(
                post("/api/registry/entrances").with(jwt().jwt { it.subject(REGISTRY_RLS_ADMIN).issuer(REGISTRY_RLS_REALM_IT) })
                    .contentType(MediaType.APPLICATION_JSON).content(body),
            ).andExpect(status().isCreated).andReturn().response.contentAsString,
        ).let { EntranceCreated(UUID.fromString(it["entranceId"].asText()), UUID.fromString(it["condominiumId"].asText())) }
        val first = posted("""{"address":"ул. Нова $run","label":"А","managementForm":"GA"}""")
        val second = posted("""{"condominiumId":"${first.condominiumId}","label":"Б","managementForm":"GA"}""")
        assertThat(second.condominiumId).isEqualTo(first.condominiumId)
        val administrator = Asking(Login(REGISTRY_RLS_REALM_IT, REGISTRY_RLS_ADMIN), null)
        EntranceScope.within(EntranceScope.None) {
            assertThatThrownBy { registrations.entrance(RegisterEntrance(null, "В", "GA", UUID.randomUUID()), administrator) }
                .isInstanceOf(NoSuchElementException::class.java)
            // the building is still seen by none but its entrances
            assertThat(jdbc.queryForObject("SELECT count(*) FROM registry.condominium WHERE id = ?", Long::class.java, first.condominiumId)).isZero()
        }
        EntranceScope.within(EntranceScope.of(second.entranceId)) {
            assertThat(jdbc.queryForObject("SELECT address FROM registry.condominium WHERE id = ?", String::class.java, first.condominiumId)).isEqualTo("ул. Нова $run")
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
    fun `PM-SEC-002 an occupant's units are read from the household across the database's policy, theirs only`() {
        val a = booked()
        booked()
        val occupant = ownership.registerParty(RegisterParty(a.entrance, "Обитател $run"))
        EntranceScope.within(EntranceScope.of(a.entrance)) {
            jdbc.update(
                "INSERT INTO registry.household_member (id, entrance_id, unit_id, party_id, is_child_under_6, valid_from) VALUES (gen_random_uuid(), ?, ?, ?, false, DATE '2020-01-01')",
                a.entrance, a.flat, occupant,
            )
        }
        logins.tie(REGISTRY_RLS_REALM_IT, "occupant-$run", occupant)
        val body = mvc.perform(get("/api/registry/me/units").with(jwt().jwt { it.subject("occupant-$run").issuer(REGISTRY_RLS_REALM_IT) }))
            .andExpect(status().isOk).andReturn().response.contentAsString
        assertThat(json.readTree(body).map { UUID.fromString(it["unitId"].asText()) to it["titleRole"].asText() }).containsExactly(a.flat to "OCC")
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
