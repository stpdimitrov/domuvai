package zues.app.intake

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegistryService
import java.util.UUID

/**
 * Row-level security on the intake schema (RLS-06; ADR-002 §2, ADR-003 point 4), against real PostgreSQL: an entrance's
 * import — recorded by a request on its entrance's path, committed and read back by paths that name only the import, and
 * settled by intake's listeners on their own threads — is invisible to another entrance's scope and to no scope at all, and
 * a row naming another entrance is refused. The login is the container's superuser. Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class IntakeIsolationIT {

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
    @Autowired lateinit var imports: ImportService
    @Autowired lateinit var jdbc: JdbcTemplate

    private class Entrance(val id: UUID, val import: UUID)

    // A reproduced sheet: 60/40 of a 10 000-minor maintenance total → 6000/4000, cent-exact.
    private val sheet = """{"period":"2026-05","legalDate":"2026-05-01",
        "lines":[{"stream":"MAINTENANCE","key":"BY_IDEAL_PARTS","decisionId":"GA-2026-1","totalMinor":10000}],
        "csv":"designation,ideal_parts,occupants,fee_minor\nап. 1,60.0000,2,6000\nап. 2,40.0000,1,4000"}"""

    /**
     * An entrance with an import recorded and committed through the api: the commit's path names only the import, and the
     * registry's answer is settled by intake's listener on another thread — the import reads COMMITTED only if both found it.
     */
    private fun entranceWithImport(): Entrance {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Раковски 1", "А", "GA")).entranceId
        val created = mvc.perform(post("/api/intake/entrances/$entrance/imports").contentType(MediaType.APPLICATION_JSON).content(sheet))
            .andExpect(status().isCreated).andReturn().response.contentAsString
        mvc.perform(post("/api/intake/entrances/$entrance/fee-sheet/reproductions").contentType(MediaType.APPLICATION_JSON).content(sheet))
            .andExpect(status().isCreated)                                               // a go-live reproduction too (INT-GOLIVE)
        val import = UUID.fromString(json.readTree(created).get("importId").asText())
        mvc.perform(
            post("/api/intake/imports/$import/commit").contentType(MediaType.APPLICATION_JSON)
                .content("""{"committedBy":"${UUID.randomUUID()}","sheet":$sheet}"""),
        ).andExpect(status().isOk)
        var seen: String? = null
        repeat(200) {
            seen = json.readTree(mvc.perform(get("/api/intake/imports/$import")).andExpect(status().isOk).andReturn().response.contentAsString)
                .get("status").asText()
            if (seen == "COMMITTED") return Entrance(entrance, import)
            Thread.sleep(50)
        }
        throw AssertionError("import $import is $seen, not COMMITTED: the outcome listener's scope did not name the event's entrance")
    }

    /** Every intake table that carries entrance_id — read from the catalogue, so a table added later is in. */
    private fun scopedTables(): List<String> = jdbc.queryForList(
        """SELECT format('%I.%I', c.table_schema, c.table_name) FROM information_schema.columns c
             JOIN information_schema.tables t ON t.table_schema = c.table_schema AND t.table_name = c.table_name
            WHERE c.table_schema = 'intake' AND c.column_name = 'entrance_id' AND t.table_type = 'BASE TABLE'""",
        String::class.java,
    )

    @Test
    fun `PM-PMC-007 every intake table is under a forced policy, and A's scope reads none of B's rows - zero, not filtered in code`() {
        val a = entranceWithImport()
        val b = entranceWithImport()
        val bare = jdbc.queryForList(
            """SELECT c.relname::text FROM pg_class c WHERE c.relnamespace = 'intake'::regnamespace AND c.relkind = 'r'
                 AND NOT (c.relrowsecurity AND c.relforcerowsecurity AND EXISTS (SELECT 1 FROM pg_policy p WHERE p.polrelid = c.oid))""",
            String::class.java,
        )
        val tables = scopedTables()
        assertThat(tables).containsExactlyInAnyOrder("intake.fee_import", "intake.fee_sheet_reproduction")
        assertThat(bare).describedAs("every intake table carries entrance_id and is under its policy").isEmpty()

        EntranceScope.within(EntranceScope.of(a.id)) {
            tables.forEach { table ->
                val seen = jdbc.queryForList("SELECT DISTINCT entrance_id FROM $table", UUID::class.java)   // no WHERE: the database chooses
                assertThat(seen).describedAs(table).containsExactly(a.id)
            }
            // The same through intake's own read: B's import, asked for by its id under A's scope, is not there
            assertThat(jdbc.queryForObject("SELECT count(*) FROM intake.fee_import WHERE id = ?", Long::class.java, b.import)).isZero()
            assertThatThrownBy { imports.find(b.import) }.isInstanceOf(NoSuchElementException::class.java)
            assertThat(imports.find(a.import).entranceId).isEqualTo(a.id)
        }
    }

    @Test
    fun `PM-PMC-007 an intake row naming entrance B, written or changed under A's scope, is refused by the database`() {
        val a = entranceWithImport()
        val b = entranceWithImport()
        EntranceScope.within(EntranceScope.of(a.id)) {
            assertThatThrownBy {
                jdbc.update(
                    "INSERT INTO intake.fee_import (id, entrance_id, status, source_sha, rows_parsed, differing, violations) VALUES (?, ?, 'REPRODUCED', 'x', 0, 0, 0)",
                    UUID.randomUUID(), b.id,
                )
            }.hasStackTraceContaining("violates row-level security policy")
            assertThatThrownBy { jdbc.update("UPDATE intake.fee_import SET entrance_id = ? WHERE id = ?", b.id, a.import) }
                .hasStackTraceContaining("violates row-level security policy")
            assertThat(jdbc.update("UPDATE intake.fee_import SET status = 'REVERTED' WHERE id = ?", b.import)).isZero()   // B's row is not there to change
        }
        EntranceScope.within(EntranceScope.System("test: B's import is untouched")) {
            assertThat(jdbc.queryForObject("SELECT status FROM intake.fee_import WHERE id = ?", String::class.java, b.import)).isEqualTo("COMMITTED")
        }
    }

    @Test
    fun `PM-SEC-001 a connection that names no entrance sees no intake row at all`() {
        entranceWithImport()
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
