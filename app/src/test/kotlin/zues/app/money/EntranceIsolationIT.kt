package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.assembly.GaDecisions
import java.util.UUID

/**
 * Row-level security on the money schema (RLS-01; ADR-002 §2, ADR-003 point 4), against real PostgreSQL: the database
 * itself refuses another entrance's rows — read with no filter in the query, written with another entrance's id — and a
 * connection that names no entrance sees nothing. The login is the container's superuser, so this also shows that the
 * application never reads money as the login outside a SYSTEM scope. Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class EntranceIsolationIT {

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
    @Autowired lateinit var tariffs: TariffVersions
    @Autowired lateinit var jdbc: JdbcTemplate
    @MockitoBean lateinit var decisions: GaDecisions
    @MockitoBean lateinit var floors: FundFloors     // not this IT's subject: no fund floor is checked (PM-FUND-002) — TariffVersionIT checks the law's

    @BeforeEach
    fun everyCitedDecisionPassed() { whenever(decisions.passed(any(), any())).thenReturn(true); decisions.carriesSplitKeys() }

    /** An entrance with two flats, its September billed, a payment taken and its report corrected: rows in charge_run, charge_line, posting, payment, tariff_version, monthly_report(_correction). */
    private fun billedEntrance(): Pair<UUID, UUID> {
        val entrance = id(post("/api/registry/entrances", """{"address":"ул. Шипка 3","label":"А","managementForm":"GA"}"""), "entranceId")
        val units = json.readTree(
            body(post("/api/registry/entrances/$entrance/units", """{"units":[
                {"designation":"ап. 1","unitType":"FLAT","idealParts":"60.0000","separateEntrance":false},
                {"designation":"ап. 2","unitType":"FLAT","idealParts":"40.0000","separateEntrance":false}]}""")),
        ).get("unitIds").map { UUID.fromString(it.asText()) }
        val run = tariffs.adopted(entrance, period = "2026-09", legalDate = "2026-09-01", lines = listOf(AdoptedLine("MANAGEMENT", "BY_IDEAL_PARTS", totalMinor = 10_000)))
        mvc.perform(post("/api/money/entrances/$entrance/charge-runs").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(run)))
            .andExpect(status().isCreated)
        mvc.perform(
            post("/api/money/entrances/$entrance/payments").header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"unitId":"${units[0]}","amountMinor":1000,"receivedInto":"CASH","valueDate":"2026-09-10"}"""),
        ).andExpect(status().isCreated)
        // a month's report and a correction of it (PM-SYS-012): rows in monthly_report and monthly_report_correction
        mvc.perform(post("/api/money/entrances/$entrance/monthly-reports/2026-09")).andExpect(status().isCreated)
        mvc.perform(
            post("/api/money/entrances/$entrance/payments").header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"unitId":"${units[0]}","amountMinor":500,"receivedInto":"CASH","valueDate":"2026-09-12"}"""),
        ).andExpect(status().isCreated)
        mvc.perform(post("/api/money/entrances/$entrance/monthly-reports/2026-09/corrections", """{"reason":"a late receipt"}"""))
            .andExpect(status().isCreated)
        return entrance to units[0]
    }

    private fun post(path: String, content: String) = post(path).contentType(MediaType.APPLICATION_JSON).content(content)
    private fun body(request: org.springframework.test.web.servlet.RequestBuilder) =
        mvc.perform(request).andExpect(status().isCreated).andReturn().response.contentAsString
    private fun id(request: org.springframework.test.web.servlet.RequestBuilder, field: String) = UUID.fromString(json.readTree(body(request)).get(field).asText())

    /** Every money table that carries entrance_id — read from the catalogue, so a table added later is in. */
    private fun moneyTables(): List<String> = jdbc.queryForList(
        """SELECT format('%I.%I', c.table_schema, c.table_name) FROM information_schema.columns c
             JOIN information_schema.tables t ON t.table_schema = c.table_schema AND t.table_name = c.table_name
            WHERE c.table_schema = 'money' AND c.column_name = 'entrance_id' AND t.table_type = 'BASE TABLE'""",
        String::class.java,
    )

    @Test
    fun `PM-PMC-007 every money table is under a forced policy, and A's scope reads none of B's rows - zero, not filtered in code`() {
        val (a, _) = billedEntrance()
        val (b, _) = billedEntrance()
        val tables = moneyTables()
        val bare = jdbc.queryForList(
            """SELECT c.oid::regclass::text FROM pg_class c WHERE c.relnamespace = 'money'::regnamespace AND c.relkind = 'r'
                 AND NOT (c.relrowsecurity AND c.relforcerowsecurity AND EXISTS (SELECT 1 FROM pg_policy p WHERE p.polrelid = c.oid))""",
            String::class.java,
        )
        assertThat(tables).contains("money.posting", "money.charge_run", "money.payment")
        assertThat(bare).isEmpty()

        EntranceScope.within(EntranceScope.of(a)) {
            tables.forEach { table ->
                val seen = jdbc.queryForList("SELECT DISTINCT entrance_id FROM $table", UUID::class.java)   // no WHERE: the database chooses
                assertThat(seen).describedAs(table).doesNotContain(b).allMatch { it == a }
            }
            assertThat(jdbc.queryForObject("SELECT count(*) FROM money.posting", Long::class.java)).isPositive()
        }
        // The same through the api: B's path shows B's runs, and A's scope never shows B's
        mvc.perform(get("/api/money/entrances/$b/charge-runs")).andExpect(status().isOk).andExpect(jsonPath("$.length()").value(1))
        EntranceScope.within(EntranceScope.of(a)) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM money.charge_run WHERE entrance_id = ?", Long::class.java, b)).isZero()
        }
    }

    @Test
    fun `PM-PMC-008 a posting naming entrance B written under A's scope is refused by the database`() {
        val (a, _) = billedEntrance()
        val (b, flatOfB) = billedEntrance()
        // A copy of one of A's postings, every column kept but its id, its entrance and its unit — B's
        val crossing = """INSERT INTO money.posting
            SELECT (jsonb_populate_record(NULL::money.posting,
                      to_jsonb(p) || jsonb_build_object('id', gen_random_uuid(), 'entrance_id', ?::uuid, 'unit_id', ?::uuid))).*
              FROM money.posting p WHERE p.entrance_id = ? LIMIT 1"""
        val inB = { EntranceScope.within(EntranceScope.System("test: B's ledger as it stands")) { jdbc.queryForObject("SELECT count(*) FROM money.posting WHERE entrance_id = ?", Long::class.java, b) } }
        val before = inB()
        EntranceScope.within(EntranceScope.of(a)) {
            assertThatThrownBy { jdbc.update(crossing, b, flatOfB, a) }.hasStackTraceContaining("violates row-level security policy")
        }
        assertThat(inB()).isEqualTo(before).isPositive()
    }

    @Test
    fun `PM-FUND-005 a leg of A's journal cannot land in B's ledger, even on A's own unit - one ledger per entrance`() {
        val (a, _) = billedEntrance()
        val (b, _) = billedEntrance()
        EntranceScope.within(EntranceScope.of(a)) {
            assertThatThrownBy {
                jdbc.update(
                    """INSERT INTO money.posting SELECT (jsonb_populate_record(NULL::money.posting,
                         to_jsonb(p) || jsonb_build_object('id', gen_random_uuid(), 'entrance_id', ?::uuid))).*
                         FROM money.posting p WHERE p.entrance_id = ? LIMIT 1""",
                    b, a,
                )
            }.hasStackTraceContaining("violates row-level security policy")
        }
    }

    /**
     * A copy of one of [from]'s multi-leg journals under a new journal id, every leg balanced as stored; the first leg
     * (by id) moved to [moveTo] and [itsUnit] when given. One statement, so the deferred balance check sees every leg.
     */
    private fun copyJournal(journal: UUID, from: UUID, moveTo: UUID? = null, itsUnit: UUID? = null): Int = jdbc.update(
        """INSERT INTO money.posting
           SELECT (jsonb_populate_record(NULL::money.posting, to_jsonb(p)
                     || jsonb_build_object('id', gen_random_uuid(), 'journal_id', ?::uuid)
                     || CASE WHEN ?::uuid IS NOT NULL AND row_number() OVER (ORDER BY p.id) = 1
                             THEN jsonb_build_object('entrance_id', ?::uuid, 'unit_id', CASE WHEN p.unit_id IS NULL THEN NULL ELSE ?::uuid END)
                             ELSE '{}'::jsonb END)).*
             FROM money.posting p
            WHERE p.journal_id = (SELECT journal_id FROM money.posting WHERE entrance_id = ?
                                   GROUP BY journal_id HAVING count(*) >= 2 ORDER BY journal_id LIMIT 1)""",
        journal, moveTo, moveTo, itsUnit, from,
    )

    private fun legsOf(journal: UUID) = jdbc.queryForList(
        "SELECT entrance_id, amount_minor FROM money.posting WHERE journal_id = ?", journal,
    )

    @Test
    fun `PM-PMC-008 a SYSTEM-scoped journal with a leg in B and its other legs in A is refused by the database, though it balances`() {
        val (a, _) = billedEntrance()
        val (b, flatOfB) = billedEntrance()
        val system = EntranceScope.System("test: a writer RLS does not stop")
        val journal = UUID.randomUUID()
        EntranceScope.within(system) {
            assertThatThrownBy { copyJournal(journal, from = a, moveTo = b, itsUnit = flatOfB) }
                .hasStackTraceContaining("posting_journal_one_entrance")
            assertThat(legsOf(journal)).isEmpty()
        }
    }

    @Test
    fun `PM-FUND-005 the same journal kept in one entrance is stored in a SYSTEM scope, and still balances to zero`() {
        val (a, _) = billedEntrance()
        val journal = UUID.randomUUID()
        EntranceScope.within(EntranceScope.System("test: a journal of one entrance")) {
            assertThat(copyJournal(journal, from = a)).isGreaterThanOrEqualTo(2)
            val legs = legsOf(journal)
            assertThat(legs).allMatch { it["entrance_id"] == a }
            assertThat(legs.sumOf { (it["amount_minor"] as Number).toLong() }).isZero()
        }
    }

    @Test
    fun `PM-SEC-001 a connection that names no entrance sees no money row at all`() {
        billedEntrance()
        val tables = moneyTables()
        EntranceScope.within(EntranceScope.None) {
            tables.forEach { table ->
                assertThat(jdbc.queryForObject("SELECT count(*) FROM $table", Long::class.java)).describedAs(table).isZero()
            }
        }
        EntranceScope.within(EntranceScope.System("test: the rows are there")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM money.posting", Long::class.java)).isPositive()
        }
    }
}
