package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.PersonalField
import zues.app.SharedPostgres
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegistryService
import java.sql.DriverManager
import java.sql.SQLException
import java.util.UUID

/**
 * Assembly's personal values written before the field cipher, sealed by the one-off command (PM-SEC-010, ADR-017 §2.3),
 * read from the raw rows by a connection outside the application. The rows are inserted as they stood before, with their
 * references' triggers off: only the entrance has to exist, for its key. Docker-gated — runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.mode=off"])
class AssemblySealingIT {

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
    @Autowired lateinit var sealing: AssemblyFieldsToSeal
    @Autowired lateinit var rows: AssemblyRows

    /** One legacy row: its table, key column, sealed column, field and plaintext. */
    private class Legacy(val table: String, val key: String, val column: String, val field: PersonalField, val value: String, val id: UUID = UUID.randomUUID())

    private fun <T> connected(work: (java.sql.Connection) -> T): T =
        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use(work)

    private fun update(statement: String): Int = connected { c -> c.createStatement().use { it.executeUpdate(statement) } }

    private fun raw(row: Legacy): Pair<String?, ByteArray?> = connected { c ->
        c.createStatement().use { s ->
            s.executeQuery("SELECT ${row.column}, ${row.column}_sealed FROM ${row.table} WHERE ${row.key} = '${row.id}'").use { it.next(); it.getString(1) to it.getBytes(2) }
        }
    }

    /** The rows as they stood before the cipher: plaintext, and nothing sealed. */
    private fun legacy(entrance: UUID): List<Legacy> {
        val all = listOf(
            Legacy("assembly.paper_decision", "id", "custodian", PAPER_DECISION_CUSTODIAN, "Иван Иванов"),
            Legacy("assembly.protocol_archive", "id", "custodian", ARCHIVE_CUSTODIAN, "Мария Петрова"),
            Legacy("assembly.proxy", "id", "bar_registration", BAR_REGISTRATION, "САК 1234567"),
            Legacy("assembly.vote", "id", "correction", VOTE_CORRECTION, "Иван гласува против"),
            Legacy("assembly.agenda_removal", "agenda_item_id", "reason", REMOVAL_REASON, "контрольорът подаде оставка"),
        )
        val (paper, archive, proxy, vote, removal) = all
        val x = "'${UUID.randomUUID()}'"
        connected { c ->
            c.createStatement().use { s ->
                s.execute("SET session_replication_role = replica")
                s.execute("INSERT INTO assembly.paper_decision (id, entrance_id, decision_text, protocol_date, protocol_ref, archive_location, custodian, basis, basis_hash, law_version, engine_version, recorded_at, deciding_body) " +
                    "VALUES ('${paper.id}', '$entrance', 'т', '2026-03-14', '№ 3', 'шкаф', '${paper.value}', 'основание', '${"a".repeat(64)}', 'l', 'e', now(), 'GENERAL_ASSEMBLY')")
                s.execute("INSERT INTO assembly.protocol_archive (id, entrance_id, assembly_id, location, custodian, recorded_by, login_issuer, login_subject, recorded_at, request_key_id) " +
                    "VALUES ('${archive.id}', '$entrance', $x, 'шкаф', '${archive.value}', $x, 'i', 's', now(), $x)")
                s.execute("INSERT INTO assembly.proxy (id, entrance_id, assembly_id, principal_party_id, agent_party_id, agent_kind, scope, form, registered_at, login_issuer, login_subject, recorded_by, authorisation_hash, bar_registration) " +
                    "VALUES ('${proxy.id}', '$entrance', $x, $x, '${UUID.randomUUID()}', 'THIRD_PARTY', 'WHOLE_AGENDA', 'LAWYER_AUTHORISATION', now(), 'i', 's', '${UUID.randomUUID()}', '${"b".repeat(64)}', '${proxy.value}')")
                s.execute("INSERT INTO assembly.vote (id, entrance_id, assembly_id, agenda_item_id, session_no, party_id, unit_id, weight, choice, channel, cast_at, reverses, correction, recorded_by, login_issuer, login_subject) " +
                    "VALUES ('${vote.id}', '$entrance', $x, $x, 1, $x, $x, 50, 'FOR', 'IN_PERSON', now(), $x, '${vote.value}', $x, 'i', 's')")
                s.execute("INSERT INTO assembly.agenda_removal (agenda_item_id, entrance_id, assembly_id, ordinal, text, template_ref, reason, removed_by, login_issuer, login_subject, removed_at) " +
                    "VALUES ('${removal.id}', '$entrance', $x, 1, 'доклад', 'CONTROLLER_REPORT', '${removal.value}', $x, 'i', 's', now())")
            }
        }
        return all
    }

    /** The vote's table answers a refused update by changing nothing; the others raise. */
    private fun refused(row: Legacy, set: String) {
        val statement = "UPDATE ${row.table} SET $set WHERE ${row.key} = '${row.id}'"
        if (row.table == "assembly.vote") assertThat(update(statement)).describedAs(statement).isZero()
        else assertThatThrownBy { update(statement) }.describedAs(statement).isInstanceOf(SQLException::class.java)
    }

    @Test
    fun `PM-SEC-010 sealing existing rows twice changes nothing`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка ${UUID.randomUUID()}", "А", "GA")).entranceId
        val all = legacy(entrance)
        val guarded = all.filter { it.table != "assembly.proxy" }   // a proxy's table never refused an update
        val shaped = "'\\x${"00".repeat(40)}'::bytea"
        // on a plaintext row: another value, or the sealing shape with another column changed, is not let through
        guarded.forEach {
            refused(it, "${it.column} = 'друг'")
            refused(it, "${it.column} = NULL, ${it.column}_sealed = $shaped, entrance_id = '${UUID.randomUUID()}'")
            assertThat(raw(it).first).isEqualTo(it.value)
        }
        val system = EntranceScope.System("AssemblySealingIT: the one-off sealing")

        assertThat(EntranceScope.within(system) { sealing.sealExisting() }).isEqualTo(all.size)
        val once = all.map { row ->
            val (plain, sealed) = raw(row)
            assertThat(plain).describedAs(row.table).isNull()
            assertThat(String(sealed!!, Charsets.UTF_8)).doesNotContain(row.value.substringBefore(' '))
            assertThat(EntranceScope.within(EntranceScope.of(entrance)) { rows.open(entrance, row.field, sealed, null) }).isEqualTo(row.value)
            sealed.toList()
        }
        assertThat(EntranceScope.within(system) { sealing.sealExisting() }).isZero()
        assertThat(all.map { raw(it).second!!.toList() }).isEqualTo(once)
        // on a sealed row: neither another sealed value nor the plaintext back
        guarded.forEach {
            refused(it, "${it.column}_sealed = $shaped")
            refused(it, "${it.column} = 'друг', ${it.column}_sealed = NULL")
        }
        assertThat(all.map { raw(it).second!!.toList() }).isEqualTo(once)
    }
}
