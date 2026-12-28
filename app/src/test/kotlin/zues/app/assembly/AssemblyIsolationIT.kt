package zues.app.assembly

import zues.app.ordinaryMeetingAt
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.identity_org.Logins
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

private const val ISOLATION_REALM = "https://id.example.test/realms/domuvai"
private const val ISOLATION_ADMIN = "operator-rls"

/**
 * Row-level security on the assembly schema (RLS-03; ADR-002 §2), against real PostgreSQL: another entrance's assemblies,
 * decisions and their marks are not there for a scope that does not name it — read with no filter in the query, or
 * written with its id — and a connection that names no entrance sees no assembly row at all. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.issuer-uri=$ISOLATION_REALM", "domuvai.auth.audience=domuvai-api", "domuvai.auth.mode=", "domuvai.auth.admins=$ISOLATION_ADMIN"])
@AutoConfigureMockMvc
class AssemblyIsolationIT {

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
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var logins: Logins
    @Autowired lateinit var decisions: GaDecisions
    @Autowired lateinit var keys: zues.app.EntranceKeys

    private val paper = """{"decisionText":"Ремонт на покрива","protocolDate":"2026-03-14","protocolRef":"Протокол № 3","archiveLocation":"шкаф в офиса","custodian":"Иван Иванов""""

    private fun as_(subject: String) = jwt().jwt { it.subject(subject).issuer(ISOLATION_REALM) }

    private fun idOf(body: String, field: String = "id") = body.substringAfter("\"$field\":\"").substringBefore('"')

    private class Held(val entrance: UUID, val remitting: String, val authorising: String, val assembly: String, val manager: String)

    /**
     * An entrance with a convened assembly and its agenda, and two paper decisions — one remitting a unit's charges, one a
     * standing authorisation: rows in assembly, agenda_item, paper_decision, vote_request_key, remission_mark and
     * standing_authorisation.
     */
    private fun held(): Held {
        // The books outside assembly, set up as the deployment's own work: their schemas may be under row-level security too.
        val entrance = UUID.randomUUID()
        val manager = UUID.randomUUID()
        EntranceScope.within(EntranceScope.System("test: an entrance, its manager and the manager's login")) {
            val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, ?)", it, "ул. Шипка ${UUID.randomUUID()}") }
            jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'А', 'GA')", entrance, condominium)
            keys.provision(entrance)   // PM-SEC-010: as registration gives it
            jdbc.update("INSERT INTO registry.party (id, full_name, entrance_id) VALUES (?, 'Иван Петров', ?)", manager, entrance)
            logins.tie(ISOLATION_REALM, "login-$manager", manager)
            jdbc.update(
                sofiaDated("INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (gen_random_uuid(), ?, 'BM', ?, current_date - 30, current_date + 300)"),
                entrance, manager,
            )
            val controller = UUID.randomUUID()
            jdbc.update("INSERT INTO registry.party (id, full_name, entrance_id) VALUES (?, 'Мария Иванова', ?)", controller, entrance)
            jdbc.update(
                sofiaDated("INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (gen_random_uuid(), ?, 'CTL', ?, current_date - 30, current_date + 300)"),
                entrance, controller,
            )
        }
        fun recorded(extra: String) = idOf(
            mvc.perform(
                post("/api/assembly/entrances/$entrance/paper-decisions").contentType(MediaType.APPLICATION_JSON).content("$paper,$extra}")
                    .header("Idempotency-Key", UUID.randomUUID().toString()).with(as_(ISOLATION_ADMIN)),
            ).andExpect(status().isCreated).andReturn().response.contentAsString,
        )
        val remitting = recorded(""""remission":{"units":[{"unitId":"${UUID.randomUUID()}","ceilingMinor":50000}]}""")
        val authorising = recorded(""""standingAuthorisation":{"capMinor":500000}""")
        val meets = ordinaryMeetingAt()
        val assemblies = "/api/assembly/entrances/$entrance/assemblies"
        val assembly = idOf(
            mvc.perform(
                post(assemblies).contentType(MediaType.APPLICATION_JSON).with(as_("login-$manager"))
                    .content("""{"convenedBy":"$manager","convenedAs":"BM","scheduledAt":"$meets","place":"фоайето","mode":"IN_PERSON","urgent":false}"""),
            ).andExpect(status().isCreated).andReturn().response.contentAsString,
        )
        // PM-GOV-007: a controller in office, so the agenda starts with their report
        val read = mvc.perform(get("$assemblies/$assembly").with(as_("login-$manager")))
            .andExpect(status().isOk).andExpect(jsonPath("$.agenda[0].templateRef").value(CONTROLLER_REPORT)).andReturn().response.contentAsString
        val report = idOf(read.substringAfter("\"agenda\":["))
        mvc.perform(
            post("$assemblies/$assembly/agenda/$report/removal").contentType(MediaType.APPLICATION_JSON).with(as_("login-$manager"))
                .content("""{"reason":"Контрольорът подаде оставка"}"""),
        ).andExpect(status().isCreated)
        mvc.perform(get("$assemblies/$assembly").with(as_("login-$manager")))
            .andExpect(status().isOk).andExpect(jsonPath("$.agenda.length()").value(0))
            .andExpect(jsonPath("$.removedItems[0].reason").value("Контрольорът подаде оставка"))
        mvc.perform(
            post("$assemblies/$assembly/agenda").contentType(MediaType.APPLICATION_JSON).with(as_("login-$manager"))
                .content("""{"text":"Ремонт на покрива","itemType":"GENERAL"}"""),
        ).andExpect(status().isCreated)
        return Held(entrance, remitting, authorising, assembly, "login-$manager")
    }

    @Test
    fun `PM-SEC-010 a new reason a report left an agenda is stored sealed, never in plaintext`() {
        val held = held()
        val row = EntranceScope.within(EntranceScope.of(held.entrance)) {
            jdbc.queryForMap("SELECT reason, reason_sealed FROM assembly.agenda_removal WHERE entrance_id = ?", held.entrance)
        }
        assertThat(row["reason"]).isNull()
        assertThat(String(row["reason_sealed"] as ByteArray, Charsets.UTF_8)).doesNotContain("Контрольорът", "оставка")
    }

    /** Every assembly table that carries entrance_id — read from the catalogue, so a table added later is in. */
    private fun keyedTables(): List<String> = jdbc.queryForList(
        """SELECT format('%I.%I', c.table_schema, c.table_name) FROM information_schema.columns c
             JOIN information_schema.tables t ON t.table_schema = c.table_schema AND t.table_name = c.table_name
            WHERE c.table_schema = 'assembly' AND c.column_name = 'entrance_id' AND t.table_type = 'BASE TABLE'""",
        String::class.java,
    )

    /** The lines of a decision, which carry no entrance of their own and are reached through it. */
    private val lines = listOf("assembly.remission_mark", "assembly.standing_authorisation")

    private fun linesOf(table: String, paperDecision: String) =
        jdbc.queryForObject("SELECT count(*) FROM $table WHERE paper_decision_id = ?::uuid", Long::class.java, paperDecision)

    @Test
    fun `PM-PMC-007 every assembly table is under a forced policy, and A's scope reads none of B's assemblies, decisions or their lines`() {
        val a = held()
        val b = held()
        val bare = jdbc.queryForList(
            """SELECT format('%I.%I', 'assembly', c.relname) FROM pg_class c WHERE c.relnamespace = 'assembly'::regnamespace AND c.relkind = 'r'
                 AND NOT (c.relrowsecurity AND c.relforcerowsecurity AND EXISTS (SELECT 1 FROM pg_policy p WHERE p.polrelid = c.oid))""",
            String::class.java,
        )
        assertThat(bare).isEmpty()
        val tables = keyedTables()
        assertThat(tables).contains("assembly.assembly", "assembly.agenda_item", "assembly.paper_decision", "assembly.decision", "assembly.vote")
        assertThat(jdbc.queryForList("SELECT format('%I.%I', 'assembly', c.relname) FROM pg_class c WHERE c.relnamespace = 'assembly'::regnamespace AND c.relkind = 'r'", String::class.java))
            .describedAs("a table neither keyed nor a line of a decision").containsExactlyInAnyOrderElementsOf(tables + lines)

        EntranceScope.within(EntranceScope.of(a.entrance)) {
            tables.forEach { table ->
                val seen = jdbc.queryForList("SELECT DISTINCT entrance_id FROM $table", UUID::class.java)   // no WHERE: the database chooses
                assertThat(seen).describedAs(table).doesNotContain(b.entrance).allMatch { it == a.entrance }
            }
            assertThat(linesOf("assembly.remission_mark", b.remitting)).isZero()
            assertThat(linesOf("assembly.standing_authorisation", b.authorising)).isZero()
            assertThat(linesOf("assembly.remission_mark", a.remitting)).isOne()
            assertThat(linesOf("assembly.standing_authorisation", a.authorising)).isOne()
            // the published port, asked for B's decision under B's id, while the connection names A: nothing
            assertThat(decisions.remission(b.entrance, b.remitting)).isNull()
            assertThat(decisions.standingAuthorisation(b.entrance, b.authorising)).isNull()
        }
        EntranceScope.within(EntranceScope.of(b.entrance)) {
            assertThat(decisions.remission(b.entrance, b.remitting)).isNotNull()
            assertThat(decisions.standingAuthorisation(b.entrance, b.authorising)).isNotNull()
        }
        // Through the api: B's path shows B's assembly to B's manager
        mvc.perform(get("/api/assembly/entrances/${b.entrance}/assemblies/${b.assembly}").with(as_(b.manager)))
            .andExpect(status().isOk).andExpect(jsonPath("$.id").value(b.assembly))
    }

    @Test
    fun `PM-PMC-008 a decision naming entrance B, or a remission line on B's decision, written under A's scope is refused by the database`() {
        val a = held()
        val b = held()
        val inB = { EntranceScope.within(EntranceScope.System("test: B's decisions as they stand")) {
            jdbc.queryForObject("SELECT count(*) FROM assembly.paper_decision WHERE entrance_id = ?", Long::class.java, b.entrance) to linesOf("assembly.remission_mark", b.remitting)
        } }
        val before = inB()
        EntranceScope.within(EntranceScope.of(a.entrance)) {
            assertThatThrownBy {
                jdbc.update(
                    """INSERT INTO assembly.paper_decision SELECT (jsonb_populate_record(NULL::assembly.paper_decision,
                         to_jsonb(p) || jsonb_build_object('id', gen_random_uuid(), 'entrance_id', ?::uuid))).*
                         FROM assembly.paper_decision p WHERE p.id = ?::uuid""",
                    b.entrance, a.remitting,
                )
            }.hasStackTraceContaining("violates row-level security policy")
            assertThatThrownBy {
                jdbc.update("INSERT INTO assembly.remission_mark (id, paper_decision_id, unit_id) VALUES (gen_random_uuid(), ?::uuid, gen_random_uuid())", b.remitting)
            }.hasStackTraceContaining("violates row-level security policy")
        }
        assertThat(inB()).isEqualTo(before)
        assertThat(before.first).isPositive()
    }

    @Test
    fun `PM-FUND-005 a standing authorisation to spend from B's fund on B's decision cannot be entered from A's scope - B's fund is spent only on B's decisions`() {
        val a = held()
        val b = held()
        EntranceScope.within(EntranceScope.of(a.entrance)) {
            assertThatThrownBy {
                jdbc.update("INSERT INTO assembly.standing_authorisation (id, paper_decision_id, cap_minor) VALUES (gen_random_uuid(), ?::uuid, 1)", b.remitting)
            }.hasStackTraceContaining("violates row-level security policy")
        }
        EntranceScope.within(EntranceScope.System("test: B's remitting decision authorises nothing")) {
            assertThat(linesOf("assembly.standing_authorisation", b.remitting)).isZero()
        }
    }

    @Test
    fun `PM-SEC-001 a connection that names no entrance sees no assembly row at all`() {
        held()
        val tables = keyedTables() + lines
        EntranceScope.within(EntranceScope.None) {
            tables.forEach { table ->
                assertThat(jdbc.queryForObject("SELECT count(*) FROM $table", Long::class.java)).describedAs(table).isZero()
            }
        }
        EntranceScope.within(EntranceScope.System("test: the rows are there")) {
            (listOf("assembly.assembly", "assembly.agenda_item", "assembly.agenda_removal", "assembly.paper_decision") + lines)
                .forEach { table -> assertThat(jdbc.queryForObject("SELECT count(*) FROM $table", Long::class.java)).describedAs(table).isPositive() }
        }
    }
}
