package zues.app.policy

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegistryService
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Row-level security on the policy schema (ADR-002 §2), against real PostgreSQL: an entrance's subject requests,
 * breaches and personal-data acts are invisible to another entrance's scope and to no scope at all, and a row naming
 * another entrance is refused. The rows are written through [PersonalDataStore]. Every policy table carries
 * entrance_id, so none is covered by a parent. Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
class PolicyIsolationIT {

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

    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var store: PersonalDataStore

    private val received = LocalDate.of(2026, 3, 2)
    private val at = Instant.parse("2026-03-02T10:00:00Z")
    private val login = Login("https://id.example.test/realms/domuvai", "manager")

    /** An entrance with a row in every policy table. */
    private fun entranceWithRecords(): UUID {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Раковски 1", "А", "GA")).entranceId
        EntranceScope.within(EntranceScope.of(entrance)) {   // the sealed columns are written under the entrance's key
            val request = UUID.randomUUID()
            store.addRequest(entrance, request, SubjectRight.ACCESS, received, "вх. № 1", at)
            store.addAnswer(entrance, request, received, at)
            val incident = UUID.randomUUID()
            store.addIncident(entrance, incident, at, "изгубен лаптоп", at)
            store.addReport(entrance, incident, at, at)
            store.act("REQUEST_RECORDED", entrance, request, login, "PM-SEC-007", at)
        }
        return entrance
    }

    /** Every policy table that carries entrance_id — read from the catalogue, so a table added later is in. */
    private fun scopedTables(): List<String> = jdbc.queryForList(
        """SELECT format('%I.%I', c.table_schema, c.table_name) FROM information_schema.columns c
             JOIN information_schema.tables t ON t.table_schema = c.table_schema AND t.table_name = c.table_name
            WHERE c.table_schema = 'policy' AND c.column_name = 'entrance_id' AND t.table_type = 'BASE TABLE'""",
        String::class.java,
    )

    @Test
    fun `PM-PMC-007 every policy table is under a forced policy, and A's scope reads none of B's rows - zero, not filtered in code`() {
        val a = entranceWithRecords()
        val b = entranceWithRecords()
        val tables = scopedTables()
        val bare = jdbc.queryForList(
            """SELECT c.relname::text FROM pg_class c WHERE c.relnamespace = 'policy'::regnamespace AND c.relkind IN ('r', 'p')
                 AND NOT (c.relrowsecurity AND c.relforcerowsecurity AND EXISTS (SELECT 1 FROM pg_policy p WHERE p.polrelid = c.oid))""",
            String::class.java,
        )
        assertThat(tables).contains(
            "policy.subject_request", "policy.subject_request_answer", "policy.personal_data_act",
            "policy.breach_incident", "policy.breach_report",
        )
        assertThat(bare).describedAs("every policy table is under a forced policy").isEmpty()

        EntranceScope.within(EntranceScope.of(a)) {
            tables.forEach { table ->
                val seen = jdbc.queryForList("SELECT DISTINCT entrance_id FROM $table", UUID::class.java)   // no WHERE: the database chooses
                assertThat(seen).describedAs(table).containsExactly(a)
            }
            // The same through the module's own reads: asked for B's records under A's scope, the database hands over none
            assertThat(store.requests(b, received)).isEmpty()
            assertThat(store.incidents(b, at)).isEmpty()
            assertThat(store.requests(a, received)).hasSize(1)
        }
    }

    @Test
    fun `PM-PMC-007 a policy row naming entrance B, written under A's scope, is refused by the database`() {
        val a = entranceWithRecords()
        val b = entranceWithRecords()
        val sealed = "decode(repeat('00', 40), 'hex')"
        EntranceScope.within(EntranceScope.of(a)) {
            // a sealed value of B is refused before the database: B's key is not used under A's scope
            listOf<() -> Unit>(
                { store.addRequest(b, UUID.randomUUID(), SubjectRight.ERASURE, received, "чуждо", at) },
                { store.addIncident(b, UUID.randomUUID(), at, "чуждо", at) },
            ).forEach { write -> assertThatThrownBy { write() }.hasMessageContaining("outside this work's scope") }
            listOf<() -> Unit>(
                { jdbc.update("INSERT INTO policy.subject_request (id, entrance_id, kind, received_on, reference_sealed, recorded_at) VALUES (?, ?, 'ERASURE', '2026-03-02', $sealed, now())", UUID.randomUUID(), b) },
                { jdbc.update("INSERT INTO policy.breach_incident (id, entrance_id, detected_at, description_sealed, recorded_at) VALUES (?, ?, '2026-03-02T10:00:00Z', $sealed, now())", UUID.randomUUID(), b) },
                { store.addAnswer(b, UUID.randomUUID(), received, at) },
                { store.addReport(b, UUID.randomUUID(), at, at) },
                { store.act("REFUSED", b, null, login, "PM-SEC-007", at) },
            ).forEach { write ->
                assertThatThrownBy { write() }.hasStackTraceContaining("violates row-level security policy")
            }
        }
    }

    @Test
    fun `PM-SEC-001 a connection that names no entrance sees no policy row at all`() {
        entranceWithRecords()
        val tables = scopedTables()
        EntranceScope.within(EntranceScope.None) {
            tables.forEach { table ->
                assertThat(jdbc.queryForObject("SELECT count(*) FROM $table", Long::class.java)).describedAs(table).isZero()
            }
        }
        EntranceScope.within(EntranceScope.System("test: the rows are there")) {
            tables.forEach { table ->
                assertThat(jdbc.queryForObject("SELECT count(*) FROM $table", Long::class.java)).describedAs(table).isPositive()
            }
        }
    }
}
