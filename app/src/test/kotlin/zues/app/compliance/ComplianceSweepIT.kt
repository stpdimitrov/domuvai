package zues.app.compliance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.SharedPostgres
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegistryService
import zues.kernel.toSofiaDate
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * The sweep against real PostgreSQL (PM-SYS-011): an entrance with no assembly gets its year's task once, with its
 * basis, however often the sweep runs; the run is recorded; nothing it wrote is edited, deleted or emptied
 * (PM-SEC-004); and the api, started without the worker switch, schedules nothing. Docker-gated — runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
class ComplianceSweepIT {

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

    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var sweep: ComplianceSweep
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var context: ApplicationContext

    @Test
    fun `PM-SYS-011 PM-SEC-004 the sweep raises an entrance's year task once, records its runs, and never edits, deletes or empties them`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 5", "А", "GA")).entranceId
        val runsBefore = jdbc.queryForObject("SELECT count(*) FROM compliance.sweep_run", Int::class.java)!!   // the class's other test sweeps this database too
        val first = sweep.run()
        sweep.run()
        val today = first.sweptOn

        val tasks = sweep.of(entrance, today)
        assertThat(tasks).hasSize(1)
        assertThat(tasks.single().task.subject).isEqualTo(today.year.toString())
        assertThat(tasks.single().task.dueOn).isEqualTo(LocalDate.of(today.year, 12, 31))
        assertThat(tasks.single().state).isEqualTo(TaskState.UPCOMING)
        assertThat(first.failed).isZero()
        assertThat(jdbc.queryForObject("SELECT count(*) FROM compliance.sweep_run", Int::class.java)).isEqualTo(runsBefore + 2)

        val id = tasks.single().task.id
        assertThat(jdbc.update("UPDATE compliance.statutory_task SET due_on = due_on + 1 WHERE id = ?", id)).isZero()
        assertThat(jdbc.update("DELETE FROM compliance.statutory_task WHERE id = ?", id)).isZero()
        assertThat(jdbc.update("DELETE FROM compliance.sweep_run")).isZero()
        listOf("statutory_task_met", "statutory_task", "sweep_run").forEach { table ->
            assertThatThrownBy { jdbc.execute("TRUNCATE compliance.$table CASCADE") }.hasMessageContaining("not emptied")
        }

        assertThat(context.getBeanNamesForType(NightlySweep::class.java)).isEmpty()
    }

    @Test
    fun `PM-PMC-003 a firm's mandate with no liability insurance on record raises one gap task, due the day found, kept once`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 7", "Б", "GA")).entranceId
        val firm = UUID.randomUUID().also {
            // the firm's own mandate, written here as it rests on its delegation decision (as PmRegistrationIT does)
            jdbc.update("INSERT INTO identity_org.management_mandate (id, entrance_id, body, valid_from, valid_to, delegation_decision_id) VALUES (?, ?, 'PMC', current_date - 30, current_date + 300, 'decision')", it, entrance)
        }
        val first = sweep.run()
        sweep.run()
        val insurance = sweep.of(entrance, first.sweptOn).filter { it.task.ruleId == ComplianceSweep.PMC_INSURANCE }
        assertThat(insurance).hasSize(1)
        assertThat(insurance.single().task.subject).isEqualTo("$firm/GAP/${first.sweptOn}")
        assertThat(insurance.single().task.dueOn).isEqualTo(first.sweptOn)
        assertThat(insurance.single().task.basis).contains("NON_COMPLIANT", "GAP", "PMC_INSURANCE_CONCLUDE_DAYS")
    }

    @Test
    fun `PM-GOV-004 a manager's mandate within its reminder period raises one election task, due the day the term ends`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 9", "В", "GA")).entranceId
        val today = LocalDate.parse(toSofiaDate(Instant.now()))
        val ends = today.plusDays(30)                                                     // inside MANDATE_ELECTION_REMINDER_DAYS
        val mandate = UUID.randomUUID().also {
            jdbc.update("INSERT INTO identity_org.management_mandate (id, entrance_id, body, valid_from, valid_to) VALUES (?, ?, 'BM', ?, ?)", it, entrance, ends.minusYears(2), ends)
        }
        val first = sweep.run()
        sweep.run()
        val elections = sweep.of(entrance, first.sweptOn).filter { it.task.ruleId == ComplianceSweep.GOV_ELECTION }
        assertThat(elections).hasSize(1)
        assertThat(elections.single().task.subject).isEqualTo(mandate.toString())
        assertThat(elections.single().task.dueOn).isEqualTo(ends)
        assertThat(elections.single().state).isEqualTo(TaskState.UPCOMING)
        assertThat(elections.single().task.basis).contains("ELECTION_DUE", "MANDATE_ELECTION_REMINDER_DAYS")
    }

    @Test
    fun `PM-GOV-007 a controller in office raises one cashbox audit task for the year, and its report is kept as filed`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 11", "Г", "GA")).entranceId
        val party = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.party (id, entrance_id, full_name) VALUES (?, ?, 'Петя Колева')", it, entrance) }
        jdbc.update("INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, 'CTL', ?, current_date - 30, current_date + 300)", UUID.randomUUID(), entrance, party)
        val first = sweep.run()
        sweep.run()
        val audits = sweep.of(entrance, first.sweptOn).filter { it.task.ruleId == ComplianceSweep.GOV_CASHBOX }
        assertThat(audits).hasSize(1)
        assertThat(audits.single().task.subject).isEqualTo(first.sweptOn.year.toString())
        assertThat(audits.single().task.dueOn).isEqualTo(LocalDate.of(first.sweptOn.year, 12, 31))
        assertThat(audits.single().task.basis).contains("CASHBOX_AUDITS_PER_YEAR 1", "чл. 24 ЗУЕС")
        val report = UUID.randomUUID()
        jdbc.update(
            "INSERT INTO compliance.cashbox_report (id, entrance_id, audited_on, period_from, period_to, findings, document_id, filed_by, filed_at, basis, basis_hash, law_version, engine_version) " +
                "VALUES (?, ?, current_date, current_date - 365, current_date, 'in order', ?, ?, now(), 'b', ?, '1.9', '0.27.0')",
            report, entrance, UUID.randomUUID(), party, "0".repeat(64),
        )
        jdbc.update("UPDATE compliance.cashbox_report SET findings = 'changed' WHERE id = ?", report)
        jdbc.update("DELETE FROM compliance.cashbox_report WHERE id = ?", report)
        assertThat(jdbc.queryForObject("SELECT findings FROM compliance.cashbox_report WHERE id = ?", String::class.java, report)).isEqualTo("in order")
    }

    @Test
    fun `PM-BOOK-003 an owner past day 15 with no declaration gets one overdue task`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 13", "Д", "GA")).entranceId
        val unit = UUID.randomUUID()
        val party = UUID.randomUUID()
        jdbc.update("INSERT INTO registry.unit (id, entrance_id, designation, unit_type, ideal_parts_pct) VALUES (?, ?, 'ап. 1', 'APARTMENT', 100)", unit, entrance)
        jdbc.update("INSERT INTO registry.party (id, entrance_id, full_name) VALUES (?, ?, 'Петя Колева')", party, entrance)
        jdbc.update("INSERT INTO registry.title (id, entrance_id, unit_id, party_id, title_role, share, valid_from) VALUES (?, ?, ?, ?, 'OWN', 1, current_date - 60)", UUID.randomUUID(), entrance, unit, party)
        val first = sweep.run()
        sweep.run()
        val owed = sweep.of(entrance, first.sweptOn).single { it.task.ruleId == ComplianceSweep.BOOK_DECLARATION }
        assertThat(owed.state).isEqualTo(TaskState.OVERDUE)
        assertThat(owed.task.subject).startsWith("$unit/$party/")
    }
}

