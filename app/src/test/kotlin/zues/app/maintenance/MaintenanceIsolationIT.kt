package zues.app.maintenance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.ConnectionCallback
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import java.util.UUID

/**
 * Row-level security on the maintenance schema (MNT-13, in RLS-07's shape; ADR-002 §2), against real PostgreSQL: one
 * entrance's rows are invisible to another entrance's scope and to no scope at all, and a row naming another entrance is
 * refused. A row is seeded in every table with foreign keys and triggers off — what is proven here is the policy, not the
 * register's integrity; a table added later has no seed and fails the first test. Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
class MaintenanceIsolationIT {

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

    @Autowired lateinit var jdbc: JdbcTemplate

    /** One valid row per table: the columns after entrance_id, and their values. `#` is a fresh id of the row's own. */
    private val rows: Map<String, Pair<String, String>> = run {
        val hash = "repeat('0', 64)"
        val stamped = "basis, basis_hash, law_version, engine_version"
        val stamps = "'{}', $hash, '1.9', '0'"
        mapOf(
            "access_answer" to ("request_id, answer, answered_on, recorded_at" to "'#', 'GRANTED', current_date, now()"),
            "access_escalation" to ("request_id, escalated_on, note, recorded_at" to "'#', current_date, 'x', now()"),
            "access_mayor_order" to ("request_id, ordered_on, document_id, recorded_at" to "'#', current_date, '#', now()"),
            "access_mayor_request" to ("request_id, refusal_record_document_id, refusal_recorded_on, signing_owners, requested_on, recorded_at" to
                "'#', '#', current_date, ARRAY['#']::uuid[], current_date, now()"),
            "access_request" to ("id, work_order_id, unit_id, purpose, notice_given_on, answer_due_on, access_on, recorded_at" to
                "'#', '#', '#', 'SURVEY', current_date, current_date, current_date, now()"),
            "asset" to ("id, asset_type, description, recorded_at" to "'#', 'LIFT', 'x', now()"),
            "asset_contract" to ("id, asset_id, contractor, valid_from, recorded_at" to "'#', '#', 'x', current_date, now()"),
            "asset_inspection" to ("id, asset_id, inspected_on, inspector, document_id, outcome, next_due_on, task_id, recorded_at" to
                "'#', '#', current_date, 'x', '#', 'PASSED', current_date, '#', now()"),
            "feature_profile" to ("id, playground, green_area, parking, recorded_at" to "'#', true, false, false, now()"),
            "defect_report" to ("id, reported_by, common_part, description, photo_document_ids, reported_on, recorded_at" to
                "'#', '#', 'x', 'x', ARRAY['#']::uuid[], current_date, now()"),
            "defect_report_entry" to ("defect_report_id, seq, status, recorded_at" to "'#', 1, 'RESOLVED', now()"),
            "defect_sla_setting" to ("id, urgency, effective_from, days, recorded_at" to "'#', 'URGENT', current_date, 0, now()"),
            "energy_programme" to ("id, programme_name, programme_ref, source, applied_on, association_agreement_id, association_name, bulstat_code, recorded_at, $stamped" to
                "'#', 'x', 'x', 'EU', current_date, '#', 'x', '000000000', now(), $stamps"),
            "energy_programme_stage" to ("programme_id, stage, on_day, document_ids, work_order_ids, recorded_at" to
                "'#', 'AUDIT', current_date, ARRAY['#']::uuid[], '{}', now()"),
            "joint_meeting_representative" to ("agreement_id, participant_entrance_id, seq, name, present" to "'#', '#', 1, 'x', false"),
            "plaintext_left_log" to ("id, what, row_id, columns" to "'#', 'compliance.statutory_task', '#', ARRAY['basis']"),
            "passport_measure" to ("passport_id, seq, description, due_on, fund_estimate_minor, task_id" to "'#', 1, 'x', current_date, 1, '#'"),
            "repair_plan" to ("id, version, decision_id, adopted_on, from_year, to_year, recorded_at, $stamped" to
                "'#', 1, '#', current_date, 2027, 2027, now(), $stamps"),
            "repair_plan_item" to ("plan_id, seq, common_part, works, works_class, planned_year, estimate_minor" to
                "'#', 1, 'x', 'REPAIR', 'NECESSARY', 2027, 1"),
            "share_agreement" to ("id, facility_id, purpose, separate_condominiums, basis_kind, rule_id, recorded_at, $stamped" to
                "'#', '#', 'OTHER', false, 'SEPARATE', 'PM-ORG-010', now(), $stamps"),
            "share_participant" to ("agreement_id, participant_entrance_id, share_pct, decision_id" to "'#', '#', 100, 'x'"),
            "shared_facility" to ("id, asset_id, name, recorded_at" to "'#', '#', 'x', now()"),
            "shared_facility_disclosure" to ("id, facility_id, to_entrance_id, read_at" to "'#', '#', '#', now()"),
            "technical_passport" to ("id, decision_id, issued_on, issuer, document_id, recorded_at" to "'#', 'x', current_date, 'x', '#', now()"),
            "tender_approval" to ("work_order_id, body, decision_ref, quote_id, approved_on, quotes_attached, recorded_at, $stamped" to
                "'#', 'GENERAL_ASSEMBLY', 'x', '#', current_date, 1, now(), $stamps"),
            "tender_setting" to ("id, effective_from, threshold_minor, quotes_required, recorded_at" to "'#', current_date, 0, 1, now()"),
            "violation" to ("id, kind, description, observed_on, photo_document_ids, recorded_at" to
                "'#', 'SEIZURE_OF_COMMON_PARTS', 'x', current_date, ARRAY['#']::uuid[], now()"),
            "violation_step" to ("violation_id, status, on_day, recorded_at" to "'#', 'REMEDIED', current_date, now()"),
            "work_completion" to ("work_order_id, contractor, completed_on, warranty_months, recorded_at" to "'#', 'x', current_date, 1, now()"),
            "work_order" to ("id, description, work_class, raised_on, recorded_at" to "'#', 'x', 'NECESSARY', current_date, now()"),
            "work_order_entry" to ("work_order_id, seq, status, rule_id, recorded_at" to "'#', 1, 'RAISED', 'PM-MNT-001', now()"),
            "work_quote" to ("id, work_order_id, contractor, amount_minor, document_id, recorded_at" to "'#', '#', 'x', 1, '#', now()"),
        )
    }

    private fun insert(table: String, entrance: UUID): String {
        val (columns, values) = rows.getValue(table)
        return "INSERT INTO maintenance.$table (entrance_id, $columns) VALUES ('$entrance', ${values.replace("#", UUID.randomUUID().toString())})"
    }

    /** An entrance with a row in every maintenance table. */
    private fun entranceWithMaintenance(): UUID {
        val entrance = UUID.randomUUID()
        EntranceScope.within(EntranceScope.System("test: seed")) {
            jdbc.execute(ConnectionCallback { c ->
                c.createStatement().use { s ->
                    s.execute("SET session_replication_role = replica")
                    try {
                        rows.keys.forEach { s.execute(insert(it, entrance)) }
                    } finally {
                        s.execute("SET session_replication_role = DEFAULT")
                    }
                }
            })
        }
        return entrance
    }

    /** Every maintenance table that carries entrance_id — read from the catalogue, so a table added later is in. */
    private fun scopedTables(): List<String> = jdbc.queryForList(
        """SELECT c.table_name::text FROM information_schema.columns c
             JOIN information_schema.tables t ON t.table_schema = c.table_schema AND t.table_name = c.table_name
            WHERE c.table_schema = 'maintenance' AND c.column_name = 'entrance_id' AND t.table_type = 'BASE TABLE'""",
        String::class.java,
    )

    @Test
    fun `PM-PMC-007 every maintenance table is under a forced policy, and A's scope reads none of B's rows - zero, not filtered in code`() {
        val bare = jdbc.queryForList(
            """SELECT c.relname::text FROM pg_class c WHERE c.relnamespace = 'maintenance'::regnamespace AND c.relkind IN ('r', 'p')
                 AND NOT (c.relrowsecurity AND c.relforcerowsecurity AND EXISTS (SELECT 1 FROM pg_policy p WHERE p.polrelid = c.oid))""",
            String::class.java,
        )
        assertThat(bare).describedAs("every maintenance table is under a forced policy").isEmpty()
        assertThat(scopedTables()).containsExactlyInAnyOrderElementsOf(rows.keys)
        val a = entranceWithMaintenance()
        val b = entranceWithMaintenance()
        EntranceScope.within(EntranceScope.of(a)) {
            scopedTables().forEach { table ->
                val seen = jdbc.queryForList("SELECT DISTINCT entrance_id FROM maintenance.$table", UUID::class.java)   // no WHERE: the database chooses
                assertThat(seen).describedAs(table).containsExactly(a).doesNotContain(b)
            }
        }
    }

    @Test
    fun `PM-PMC-008 a maintenance row naming entrance B, written under A's scope, is refused by the database`() {
        val a = entranceWithMaintenance()
        val b = entranceWithMaintenance()
        EntranceScope.within(EntranceScope.of(a)) {
            scopedTables().forEach { table ->
                assertThatThrownBy { jdbc.update(insert(table, b)) }.describedAs(table).hasStackTraceContaining("violates row-level security policy")
            }
        }
    }

    @Test
    fun `PM-SEC-001 a connection that names no entrance sees no maintenance row at all`() {
        entranceWithMaintenance()
        EntranceScope.within(EntranceScope.None) {
            scopedTables().forEach { table ->
                assertThat(jdbc.queryForObject("SELECT count(*) FROM maintenance.$table", Long::class.java)).describedAs(table).isZero()
            }
        }
        EntranceScope.within(EntranceScope.System("test: the rows are there")) {
            scopedTables().forEach { table ->
                assertThat(jdbc.queryForObject("SELECT count(*) FROM maintenance.$table", Long::class.java)).describedAs(table).isPositive()
            }
        }
    }
}
