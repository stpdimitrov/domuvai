package zues.app.registry

import zues.app.EntranceScope
import zues.app.Keyring
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.SharedPostgres
import zues.app.policy.Asking
import zues.law.CATALOGUE_VERSION
import zues.law.Constant
import zues.law.ENGINE_VERSION
import zues.law.ZMDT_USERS_STATEMENT_DUE
import zues.law.ZmdtStatementRow
import zues.law.ZmdtStatementTable
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID

/** REG-10 against real PostgreSQL: the ЗМДТ statement and the container applications, stored append-only. Docker-gated. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.mode=off"])
class MunicipalWasteIT {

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

    /** A made-up municipality and day: law's own table is empty, and the IT seeds no real one. */
    @TestConfiguration
    class FixtureDays {
        @Bean
        fun municipalDays() = ZmdtStatementTable(
            listOf(
                ZmdtStatementRow("TST01", "09-09", "a test ordinance", "2026-01-01", null),
                ZmdtStatementRow("TST03", "03-03", "the 2026 ordinance", "2026-01-01", "2026-12-31"),
                ZmdtStatementRow("TST03", "04-04", "the 2027 ordinance", "2027-01-01", "2027-06-30"),
                ZmdtStatementRow("TST03", "05-05", "the mid-2027 ordinance", "2027-07-01", null),
            ),
        )

        // made-up national figures from 2030 on, so the years before them see what law itself holds: none
        @Bean
        fun nationalDay() = NationalDueDay { on ->
            listOf(
                Constant(ZMDT_USERS_STATEMENT_DUE, "07-07", "2030-01-01", "a test", false),
                Constant(ZMDT_USERS_STATEMENT_DUE, "08-08", "2031-01-01", "a test", true),
            ).filter { it.inForceFrom <= on }.maxByOrNull { it.inForceFrom }
        }
    }

    @Autowired lateinit var entries: FilingParticularsEntries
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var keyring: Keyring
    @Autowired lateinit var waste: MunicipalWaste
    @MockitoBean lateinit var decisions: BindingDecisions

    private val nobody = Asking(null, null)
    private val decided = LocalDate.parse("2026-03-10")

    private fun entrance(): UUID {
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, 'ул. Шипка 1')", it) }
        return UUID.randomUUID().also {
            jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'А', 'GA')", it, condominium)
            EntranceScope.within(EntranceScope.System("test")) { keyring.provision(it) }
        }
    }

    private fun flat(entrance: UUID, designation: String, occupants: Int): UUID = UUID.randomUUID().also { unit ->
        jdbc.update("INSERT INTO registry.unit (id, entrance_id, designation, unit_type, ideal_parts_pct) VALUES (?, ?, ?, 'APARTMENT', 0)", unit, entrance, designation)
        repeat(occupants) {
            jdbc.update("INSERT INTO registry.household_member (id, entrance_id, unit_id, valid_from) VALUES (?, ?, ?, '2020-01-01')", UUID.randomUUID(), entrance, unit)
        }
    }

    private fun decision(entrance: UUID, inForce: Boolean = true): UUID = UUID.randomUUID().also {
        whenever(decisions.of(any())).thenReturn(emptyList())
        whenever(decisions.of(entrance)).thenReturn(listOf(BindingDecision(it, decided, "ЗМДТ / контейнери", DecisionSource.PAPER, true, inForce)))
    }

    private fun sha256(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    @Test
    fun `PM-REG-006 the statement of users is generated from the book, stored as the GA adopted it, and the year's task carries no invented due day`() {
        val a = entrance()
        val one = flat(a, "ап. 1", 3)
        val two = flat(a, "ап. 2", 1)
        val adopting = decision(a)
        val asOf = LocalDate.parse("2026-03-01")

        val draft = waste.draft(a, asOf, nobody)
        assertThat(draft.lines).containsExactly(ZmdtStatementLine(one, "ап. 1", 3), ZmdtStatementLine(two, "ап. 2", 1))
        assertThat(draft.totalOccupants).isEqualTo(4)

        // no decision named, or one not in force of this entrance, is refused before anything is stored
        assertThatThrownBy { waste.adopt(a, AdoptZmdtStatement(2027, asOf, null), nobody) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-REG-006")
        assertThatThrownBy { waste.adopt(a, AdoptZmdtStatement(2027, asOf, UUID.randomUUID()), nobody) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("no GA decision in force")

        assertThatThrownBy { waste.adopt(a, AdoptZmdtStatement(2027, decided.plusDays(1), adopting), nobody) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("on or before")
        val adopted = waste.adopt(a, AdoptZmdtStatement(2027, asOf, adopting), nobody)
        assertThat(adopted.lines).isEqualTo(draft.lines)
        assertThat(adopted.decisionId).isEqualTo(adopting)
        assertThat(adopted.lawVersion).isEqualTo(CATALOGUE_VERSION)
        assertThat(adopted.engineVersion).isEqualTo(ENGINE_VERSION)
        val row = jdbc.queryForMap("SELECT basis, basis_hash FROM registry.zmdt_statement WHERE id = ?", adopted.id)
        assertThat(sha256(row["basis"] as String)).isEqualTo(row["basis_hash"]).isEqualTo(adopted.basisHash)

        // a later change of the book does not move what was adopted
        flat(a, "ап. 3", 2)
        val task = waste.task(a, 2027, nobody)
        assertThat(task.adopted.single().lines).isEqualTo(draft.lines)
        assertThat(task.dueOn).isNull()
        assertThat(task.dueNote).contains("TODO(legal): PM-REG-006")
        assertThat(waste.task(a, 2028, nobody).adopted).isEmpty()

        jdbc.update("UPDATE registry.zmdt_statement SET basis = '{}' WHERE id = ?", adopted.id)
        jdbc.update("DELETE FROM registry.zmdt_statement WHERE id = ?", adopted.id)
        assertThat(waste.task(a, 2027, nobody).adopted.single().basisHash).isEqualTo(adopted.basisHash)
    }

    private fun dueWith(code: String?, year: Int = 2027): ZmdtStatementTask {
        val a = entrance()
        if (code != null) EntranceScope.within(EntranceScope.of(a)) { entries.identifiers(a, EnterIdentifiers(municipalityCode = code), nobody) }
        return waste.task(a, year, nobody)
    }

    /** A party holding the manager's office in [entrance] today. */
    private fun manager(entrance: UUID): UUID = UUID.randomUUID().also {
        jdbc.update("INSERT INTO registry.party (id, full_name, entrance_id) VALUES (?, 'Анна Петрова', ?)", it, entrance)
        jdbc.update(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, 'BM', ?, current_date - 30, current_date + 300)",
            UUID.randomUUID(), entrance, it,
        )
    }

    @Test
    fun `PM-REG-006 the row in force on 1 January of the statement's year applies, one adopted later in the year from the next`() {
        assertThat(dueWith("TST03", 2026).dueOn).isEqualTo(LocalDate.parse("2026-03-03"))
        assertThat(dueWith("TST03", 2027).dueOn).isEqualTo(LocalDate.parse("2027-04-04"))
        assertThat(dueWith("TST03", 2028).dueOn).isEqualTo(LocalDate.parse("2028-05-05"))
    }

    @Test
    fun `PM-REG-006 with no municipal row the national constant gives the day, marked unverified while it is`() {
        for (code in listOf(null, "TST02")) {
            val task = dueWith(code, 2030)
            assertThat(task.dueOn).isEqualTo(LocalDate.parse("2030-07-07"))
            assertThat(task.dueNote).isNull()
            assertThat(task.dueBasis).isEqualTo("national $ZMDT_USERS_STATEMENT_DUE (unverified)")
        }
        assertThat(dueWith(null, 2031).dueBasis).isEqualTo("national $ZMDT_USERS_STATEMENT_DUE")
        assertThat(dueWith("TST01", 2030).dueBasis).startsWith("municipality TST01")
    }

    @Test
    fun `PM-REG-006 the year's task is due on the day the entrance's municipality sets, and names the ordinance`() {
        val task = dueWith("TST01")
        assertThat(task.dueOn).isEqualTo(LocalDate.parse("2027-09-09"))
        assertThat(task.dueNote).isNull()
        assertThat(task.dueBasis).isEqualTo("municipality TST01: a test ordinance (unverified)")
    }

    @Test
    fun `PM-REG-006 with no municipality recorded, or no row for it, the task carries no due day`() {
        val none = dueWith(null)
        assertThat(none.dueOn).isNull()
        assertThat(none.dueBasis).isNull()
        assertThat(none.dueNote).isEqualTo(MunicipalWaste.NO_DUE_DAY)

        val unlisted = dueWith("TST02")
        assertThat(unlisted.dueOn).isNull()
        assertThat(unlisted.dueBasis).isNull()
        assertThat(unlisted.dueNote).contains("no municipal deadline recorded for TST02")
    }

    @Test
    fun `PM-REG-006 a municipality code is recorded with who and when, a later one stands, and another form is refused`() {
        val a = entrance()
        val party = EntranceScope.within(EntranceScope.of(a)) { manager(a) }
        val asManager = Asking(null, party)
        EntranceScope.within(EntranceScope.of(a)) {
            entries.identifiers(a, EnterIdentifiers(municipalityCode = "TST02"), asManager)
            assertThat(entries.identifiers(a, EnterIdentifiers(municipalityCode = " TST01 "), asManager).municipalityCode).isEqualTo("TST01")
            for (bad in listOf("tst01", "68134", "TST1", "TST001")) {
                assertThatThrownBy { entries.identifiers(a, EnterIdentifiers(municipalityCode = bad), asManager) }
                    .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-REG-006")
            }
        }
        assertThat(
            jdbc.queryForList(
                "SELECT municipality_code FROM registry.condominium_identifier_entry WHERE entrance_id = ? AND entered_at IS NOT NULL ORDER BY entered_at",
                String::class.java, a,
            ),
        ).containsExactly("TST02", "TST01")
        assertThat(
            jdbc.queryForList("SELECT entered_by FROM registry.condominium_identifier_entry WHERE entrance_id = ?", UUID::class.java, a),
        ).containsExactly(party, party)
        // the database refuses another form too, whatever writes it
        assertThatThrownBy { jdbc.update("UPDATE registry.entrance SET municipality_code = 'tst01' WHERE id = ?", a) }
            .hasMessageContaining("municipality_code")
        assertThatThrownBy {
            jdbc.update(
                "INSERT INTO registry.condominium_identifier_entry (id, condominium_id, entrance_id, municipality_code, entered_at) " +
                    "SELECT ?, condominium_id, id, '68134', now() FROM registry.entrance WHERE id = ?",
                UUID.randomUUID(), a,
            )
        }.hasMessageContaining("municipality_code")
    }

    @Test
    fun `PM-REG-007 a container application is a tracked task with a decision reference and a municipal acknowledgement slot`() {
        val a = entrance()
        val deciding = decision(a)

        assertThatThrownBy { waste.file(a, FileContainerApplication(null, 2, decided), nobody) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-REG-007")
        assertThatThrownBy { waste.file(a, FileContainerApplication(UUID.randomUUID(), 2, decided), nobody) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("no GA decision in force")
        assertThatThrownBy { waste.file(a, FileContainerApplication(deciding, 0, decided), nobody) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { waste.file(a, FileContainerApplication(deciding, 2, decided.minusDays(1)), nobody) }
            .isInstanceOf(IllegalArgumentException::class.java)

        val filed = waste.file(a, FileContainerApplication(deciding, 2, decided.plusDays(5)), nobody)
        assertThat(filed.status).isEqualTo(ContainerApplicationStatus.SUBMITTED)
        assertThat(filed.decisionId).isEqualTo(deciding)
        assertThat(filed.acknowledgement).isNull()

        assertThatThrownBy { waste.acknowledge(a, filed.id, AcknowledgeContainerApplication("  ", decided.plusDays(9)), nobody) }
            .isInstanceOf(IllegalArgumentException::class.java)
        val acknowledged = waste.acknowledge(a, filed.id, AcknowledgeContainerApplication(" вх. № 94-00-12 ", decided.plusDays(9)), nobody)
        assertThat(acknowledged.status).isEqualTo(ContainerApplicationStatus.ACKNOWLEDGED)
        assertThat(acknowledged.acknowledgement).isEqualTo(ContainerAcknowledgement("вх. № 94-00-12", decided.plusDays(9)))
        assertThatThrownBy { waste.acknowledge(a, filed.id, AcknowledgeContainerApplication("again", decided.plusDays(10)), nobody) }
            .isInstanceOf(ContainerAcknowledged::class.java)

        // another entrance's application is not this one's to acknowledge
        val b = entrance()
        assertThatThrownBy { waste.acknowledge(b, filed.id, AcknowledgeContainerApplication("x", decided.plusDays(9)), nobody) }
            .isInstanceOf(NoSuchElementException::class.java)

        jdbc.update("DELETE FROM registry.container_acknowledgement WHERE application_id = ?", filed.id)
        jdbc.update("UPDATE registry.container_application SET containers = 9 WHERE id = ?", filed.id)
        assertThat(waste.applications(a, nobody)).containsExactly(acknowledged)
    }
}
