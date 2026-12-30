package zues.app.compliance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationEventPublisher
import org.springframework.dao.DataAccessException
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.identity_org.Logins
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegisterParty
import zues.app.registry.RegisterUnit
import zues.app.registry.OwnershipService
import zues.app.registry.RegistryService
import zues.kernel.PreconditionOutcome
import zues.kernel.toSofiaDate
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Row-level security on the compliance schema (RLS-05; ADR-002 §2, ADR-003 point 4), against real PostgreSQL: every
 * compliance row of an entrance — raised by the night's sweep (SYSTEM), kept by the deviation listener on its own thread,
 * entered by a request — is invisible to another entrance's scope and to no scope at all, and a row naming another
 * entrance is refused. The login is the container's superuser. Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class ComplianceIsolationIT {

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
    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var ownership: OwnershipService
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var logins: Logins
    @Autowired lateinit var sweep: ComplianceSweep
    @Autowired lateinit var filings: MunicipalFilings
    @Autowired lateinit var events: ApplicationEventPublisher
    @Autowired lateinit var transactions: TransactionTemplate
    @Autowired lateinit var declarations: AssociationActivityRepository
    @Autowired lateinit var reportTasks: AssociationReportTaskRepository

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    private class Entrance(val id: UUID, val task: UUID)

    /** An entrance with a row in every compliance table that carries entrance_id, and its filing met. */
    private fun entranceWithCompliance(): Entrance {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 9", "А", "GA")).entranceId
        registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000")))
        val manager = ownership.registerParty(RegisterParty(entrance, "Мария Иванова"))
        val controller = ownership.registerParty(RegisterParty(entrance, "Петър Колев"))
        val login = "login-${UUID.randomUUID()}".also { logins.tie(realm, it, controller) }
        for ((body, party) in listOf("BM" to manager, "CTL" to controller)) {
            jdbc.update(
                "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref) VALUES (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), entrance, body, party, today.minusMonths(1), today.plusMonths(11), "Протокол ОС 1",
            )
        }
        sweep.run()                                                                  // statutory_task, as the night does (SYSTEM)
        val task = filings.of(entrance, today).single().task.id
        mvc.perform(get("/api/compliance/entrances/$entrance/filings/$task/packet").with(jwt().jwt { it.subject(login).issuer(realm) }))
            .andExpect(status().isOk)                                                // filing_contact_read, written in the request's scope
        filings.lodge(entrance, task, LodgeFiling(today, PaperworkPrecondition.LATE_UPLOAD.code, "acknowledgement to follow"), manager)   // filing_lodged
        filings.acknowledge(entrance, task, AcknowledgeFiling("АО-1", null, today), manager)   // filing_acknowledgement, statutory_task_met
        val taken = DeviationTaken(
            UUID.randomUUID(), entrance, "assembly", "convene", UUID.randomUUID(),
            PreconditionOutcome.Deviation(PaperworkPrecondition.LATE_UPLOAD.code, "late", manager.toString(), Instant.now().truncatedTo(ChronoUnit.MICROS)),
        )
        transactions.executeWithoutResult { events.publishEvent(taken) }             // precondition_deviation, kept on the listener's thread
        jdbc.update("INSERT INTO compliance.task (id, entrance_id, obligation_code, rule_id, due_date) VALUES (?, ?, 'X', 'PM-REG-001', ?)", UUID.randomUUID(), entrance, today)
        jdbc.update("INSERT INTO compliance.registry_filing (id, entrance_id, registry) VALUES (?, ?, 'MUNICIPAL')", UUID.randomUUID(), entrance)
        jdbc.update(
            "INSERT INTO compliance.cashbox_report (id, entrance_id, audited_on, period_from, period_to, findings, document_id, filed_by, filed_at, basis, basis_hash, law_version, engine_version) " +
                "VALUES (?, ?, ?, ?, ?, 'x', ?, ?, now(), 'x', repeat('0', 64), 'x', 'x')",
            UUID.randomUUID(), entrance, today, today, today, UUID.randomUUID(), controller,
        )
        jdbc.update(
            "INSERT INTO compliance.founding_filing (id, entrance_id, step, happened_on, document_id, recorded_by, recorded_at, basis, basis_hash, law_version, engine_version) " +
                "VALUES (?, ?, 'REGISTER_FILED', ?, ?, ?, now(), 'x', repeat('0', 64), 'x', 'x')",
            UUID.randomUUID(), entrance, today, UUID.randomUUID(), manager,
        )
        jdbc.update(
            "INSERT INTO compliance.obligation_record (id, entrance_id, task_id, owner_role, recorded_by, recorded_at, basis, basis_hash, law_version, engine_version) " +
                "VALUES (?, ?, ?, 'BM', ?, now(), 'x', repeat('0', 64), 'x', 'x')",
            UUID.randomUUID(), entrance, task, manager,
        )
        jdbc.update(
            "INSERT INTO compliance.association_activity (id, entrance_id, activity_year, beyond_primary, document_id, recorded_by, recorded_at, basis, basis_hash, law_version, engine_version) " +
                "VALUES (?, ?, 2000, false, ?, ?, now(), 'x', repeat('0', 64), 'x', 'x')",
            UUID.randomUUID(), entrance, UUID.randomUUID(), manager,
        )
        jdbc.update(
            "INSERT INTO compliance.association_report_task (id, entrance_id, activity_year, basis, basis_hash, law_version, engine_version, raised_at) " +
                "VALUES (?, ?, 2000, 'x', repeat('0', 64), 'x', 'x', now())",
            UUID.randomUUID(), entrance,
        )
        val notice = UUID.randomUUID()
        jdbc.update(
            "INSERT INTO compliance.demotion_notice (id, class_log_id, entrance_id, capability, previous_class, new_class, demoted_on, model_provider, model_id, " +
                "model_version, released, corrected, correction_threshold, measured_over, basis, basis_hash, law_version, engine_version, created_at) " +
                "VALUES (?, ?, ?, 'DISPLAY_TALLY', 'AUTONOMOUS', 'HUMAN_RELEASE', ?, 'x', 'x', 'x', 1, 1, 'x', 'x', 'x', repeat('0', 64), 'x', 'x', now())",
            notice, UUID.randomUUID(), entrance, today,
        )
        jdbc.update(
            "INSERT INTO compliance.escalation_notice (id, escalation_id, entrance_id, escalated_at, basis, basis_hash, law_version, engine_version, created_at) " +
                "VALUES (?, ?, ?, now(), 'x', repeat('0', 64), 'x', 'x', now())",
            UUID.randomUUID(), UUID.randomUUID(), entrance,
        )
        jdbc.update("INSERT INTO compliance.demotion_notice_seen (notice_id, entrance_id, seen_by_issuer, seen_by_subject, role, seen_at) VALUES (?, ?, 'i', 's', 'BM', now())", notice, entrance)
        repeat(200) {
            if (jdbc.queryForObject("SELECT count(*) FROM compliance.precondition_deviation WHERE id = ?", Long::class.java, taken.deviationId)!! > 0) return Entrance(entrance, task)
            Thread.sleep(50)
        }
        throw AssertionError("the deviation listener kept nothing for $entrance: its scope did not name the event's entrance")
    }

    /** Every compliance table that carries entrance_id — read from the catalogue, so a table added later is in. */
    private fun scopedTables(): List<String> = jdbc.queryForList(
        """SELECT format('%I.%I', c.table_schema, c.table_name) FROM information_schema.columns c
             JOIN information_schema.tables t ON t.table_schema = c.table_schema AND t.table_name = c.table_name
            WHERE c.table_schema = 'compliance' AND c.column_name = 'entrance_id' AND t.table_type = 'BASE TABLE'""",
        String::class.java,
    )

    @Test
    fun `PM-PMC-007 every compliance table is under a forced policy, and A's scope reads none of B's rows - zero, not filtered in code`() {
        val a = entranceWithCompliance()
        val b = entranceWithCompliance()
        val tables = scopedTables()
        val bare = jdbc.queryForList(
            """SELECT c.relname::text FROM pg_class c WHERE c.relnamespace = 'compliance'::regnamespace AND c.relkind = 'r'
                 AND NOT (c.relrowsecurity AND c.relforcerowsecurity AND EXISTS (SELECT 1 FROM pg_policy p WHERE p.polrelid = c.oid))""",
            String::class.java,
        )
        assertThat(tables).containsExactlyInAnyOrder(
            "compliance.task", "compliance.registry_filing", "compliance.precondition_deviation", "compliance.statutory_task",
            "compliance.filing_acknowledgement", "compliance.filing_contact_read", "compliance.cashbox_report",
            "compliance.founding_filing", "compliance.obligation_record", "compliance.filing_lodged",
            "compliance.demotion_notice", "compliance.demotion_notice_seen", "compliance.escalation_notice",
            "compliance.association_activity", "compliance.association_report_task",
        )
        assertThat(bare).describedAs("no entrance_id, and not reached through a parent: the night's record only").containsExactly("sweep_run")

        EntranceScope.within(EntranceScope.of(a.id)) {
            tables.forEach { table ->
                val seen = jdbc.queryForList("SELECT DISTINCT entrance_id FROM $table", UUID::class.java)   // no WHERE: the database chooses
                assertThat(seen).describedAs(table).containsExactly(a.id)
            }
            assertThat(jdbc.queryForList("SELECT task_id FROM compliance.statutory_task_met", UUID::class.java)).contains(a.task).doesNotContain(b.task)
        }
        // The same through compliance's own reads: asked for B's filings under A's scope, the database hands over none
        EntranceScope.within(EntranceScope.of(a.id)) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM compliance.statutory_task WHERE entrance_id = ?", Long::class.java, b.id)).isZero()
            assertThat(filings.of(b.id, today)).isEmpty()
        }
    }

    @Test
    fun `PM-PMC-007 a compliance row naming entrance B, written under A's scope, is refused by the database`() {
        val a = entranceWithCompliance()
        val b = entranceWithCompliance()
        EntranceScope.within(EntranceScope.of(a.id)) {
            assertThatThrownBy {
                jdbc.update("INSERT INTO compliance.registry_filing (id, entrance_id, registry) VALUES (?, ?, 'MUNICIPAL')", UUID.randomUUID(), b.id)
            }.hasStackTraceContaining("violates row-level security policy")
            // B's task is invisible to A's scope, so a met row for it has no parent A may reach
            assertThatThrownBy {
                jdbc.update("INSERT INTO compliance.statutory_task_met (task_id, met_on, basis, recorded_at) VALUES (?, ?, 'x', now())", b.task, today)
            }.hasStackTraceContaining("row-level security")
        }
    }

    @Test
    fun `PM-SEC-001 a connection that names no entrance sees no compliance row at all`() {
        entranceWithCompliance()
        val tables = scopedTables() + "compliance.statutory_task_met"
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

    @Test
    fun `PM-REG-012 the declaration and its task are kept - no update, delete or truncate, one per entrance and year, unseen by another`() {
        val a = entranceWithCompliance()
        val b = entranceWithCompliance()
        EntranceScope.within(EntranceScope.System("test: the records as their keeper")) {
            for (table in listOf("compliance.association_activity", "compliance.association_report_task")) {
                val row = { jdbc.queryForList("SELECT * FROM $table WHERE entrance_id = ?", a.id) }
                val before = row()
                assertThat(before).describedAs(table).hasSize(1)
                jdbc.update("UPDATE $table SET basis = 'changed' WHERE entrance_id = ?", a.id)
                jdbc.update("DELETE FROM $table WHERE entrance_id = ?", a.id)
                assertThat(row()).describedAs(table).isEqualTo(before)
                assertThatThrownBy { jdbc.execute("TRUNCATE $table") }.describedAs(table).isInstanceOf(DataAccessException::class.java)
                assertThatThrownBy {
                    jdbc.update("INSERT INTO $table SELECT (jsonb_populate_record(t, jsonb_build_object('id', gen_random_uuid()))).* FROM $table t WHERE entrance_id = ?", a.id)
                }.describedAs(table).isInstanceOf(DuplicateKeyException::class.java).hasMessageContaining("_once")
            }
        }
        assertThat(reportTasks.insertIfAbsent(UUID.randomUUID(), a.id, 2000, "x", "0".repeat(64), "x", "x", Timestamp.from(Instant.now()))).isZero()
        EntranceScope.within(EntranceScope.of(b.id)) {
            assertThat(reportTasks.findByEntranceId(a.id)).isEmpty()
            assertThat(declarations.findByEntranceId(a.id)).isEmpty()
        }
    }
}
