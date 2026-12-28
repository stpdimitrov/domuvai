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
    @Autowired lateinit var pendingAgenda: PendingAgenda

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
            Legacy("assembly.agenda_item", "id", "necessary_reason", NECESSARY_REASON, "покривът на Стоян тече"),
            Legacy("assembly.assembly", "id", "urgency_reason", URGENCY_REASON, "тръбата на Мария се спука"),
        )
        val (paper, archive, proxy, vote, removal) = all
        val (necessary, urgency) = all.takeLast(2)
        val x = "'${UUID.randomUUID()}'"
        connected { c ->
            c.createStatement().use { s ->
                s.execute("SET session_replication_role = replica")
                // the record the legacy one corrects: nothing of it is left in plaintext, so the command passes it by
                s.execute("INSERT INTO assembly.paper_decision (id, entrance_id, decision_text_sealed, protocol_date, protocol_ref, archive_location, custodian_sealed, basis, basis_hash, law_version, engine_version, recorded_at, deciding_body) " +
                    "VALUES ($x, '$entrance', decode(repeat('00', 40), 'hex'), '2026-03-13', '№ 2', 'шкаф', decode(repeat('00', 40), 'hex'), 'основание', '${"a".repeat(64)}', 'l', 'e', now(), 'GENERAL_ASSEMBLY')")
                s.execute("INSERT INTO assembly.paper_decision (id, entrance_id, decision_text, supersedes, correction_reason, protocol_date, protocol_ref, archive_location, custodian, basis, basis_hash, law_version, engine_version, recorded_at, deciding_body) " +
                    "VALUES ('${paper.id}', '$entrance', 'т', $x, 'Петър сгреши', '2026-03-14', '№ 3', 'шкаф', '${paper.value}', 'основание', '${"a".repeat(64)}', 'l', 'e', now(), 'GENERAL_ASSEMBLY')")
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
        connected { c ->
            c.createStatement().use { s ->
                s.execute("SET session_replication_role = replica")
                s.execute("INSERT INTO assembly.agenda_item (id, entrance_id, assembly_id, ordinal, text, item_type, majority_rule_id, necessary_reason) " +
                    "VALUES ('${necessary.id}', '$entrance', '${urgency.id}', 1, 'покривът над ап. на Стоян', 'MAJOR_REPAIR', 'r', '${necessary.value}')")
                s.execute("INSERT INTO assembly.assembly (id, entrance_id, convened_by, convened_as, place, scheduled_at, mode, status, urgent, urgency_reason, convened_login_issuer, convened_login_subject, deciding_body) " +
                    "VALUES ('${urgency.id}', '$entrance', $x, 'BM', 'фоайе', now(), 'IN_PERSON', 'DRAFT', true, '${urgency.value}', 'i', 's', 'GENERAL_ASSEMBLY')")
            }
        }
        // the same paper row also holds its text and why it corrected another (replica: the other need not exist)
        val text = Legacy("assembly.paper_decision", "id", "decision_text", DECISION_TEXT, "т", paper.id)
        val why = Legacy("assembly.paper_decision", "id", "correction_reason", CORRECTION_REASON, "Петър сгреши", paper.id)
        val pending = Legacy("assembly.pending_agenda_item", "id", "text", PENDING_TEXT, "Ратифициране: теч над Петър")
        update(
            "INSERT INTO assembly.pending_agenda_item (id, entrance_id, source_ref, text, rule_id, recorded_at) " +
                "VALUES ('${pending.id}', '$entrance', 'wo-1', '${pending.value}', 'PM-MNT-003', now())",
        )
        val words = Legacy("assembly.agenda_item", "id", "text", AGENDA_TEXT, "покривът над ап. на Стоян", necessary.id)
        val posted = Legacy("assembly.notice_posting", "id", "stated_agenda", POSTED_AGENDA, "1. Теч над Петър")
        val content = Legacy("assembly.notice_release", "id", "content", RELEASED_CONTENT, "ПОКАНА: теч над Петър")
        val stated = Legacy("assembly.notice_release", "id", "stated_agenda", RELEASED_AGENDA, "1. Теч над Петър", content.id)
        connected { c ->
            c.createStatement().use { s ->
                s.execute("SET session_replication_role = replica")
                s.execute("INSERT INTO assembly.notice_posting (id, entrance_id, assembly_id, posted_at, convenor_party_id, co_signatory_party_id, photo_hash, " +
                    "stated_scheduled_at, stated_place, stated_agenda, recorded_at, login_issuer, login_subject) VALUES ('${posted.id}', '$entrance', $x, now(), $x, '${UUID.randomUUID()}', " +
                    "'${"c".repeat(64)}', now(), 'фоайе', '${posted.value}', now(), 'i', 's')")
                s.execute("INSERT INTO assembly.notice_release (id, entrance_id, assembly_id, proposal_id, proposed_hash, content, content_hash, released_by, login_issuer, " +
                    "login_subject, role_held, stated_scheduled_at, stated_place, stated_agenda, released_at, basis, basis_hash, law_version, engine_version) " +
                    "VALUES ('${content.id}', '$entrance', $x, $x, '${"a".repeat(64)}', '${content.value}', encode(sha256(convert_to('${content.value}', 'UTF8')), 'hex'), $x, " +
                    "'i', 's', 'BM', now(), 'фоайе', '${stated.value}', now(), '{}', '${"a".repeat(64)}', 'l', 'e')")
            }
        }
        return all + text + why + words + posted + content + stated + pending
    }

    /** [statement] on a connection scoped as [entrances] names, as [role] where one is given. */
    private fun asScope(entrances: String, role: String?, statement: String): Int = connected { c ->
        c.createStatement().use { s ->
            s.execute("SELECT set_config('app.entrances', '$entrances', false)")
            role?.let { s.execute("SET ROLE $it") }
            s.executeUpdate(statement)
        }
    }

    /** The vote's and the posting act's tables answer a refused update by changing nothing; the others raise. */
    private fun refused(row: Legacy, set: String) {
        val statement = "UPDATE ${row.table} SET $set WHERE ${row.key} = '${row.id}'"
        if (row.table in setOf("assembly.vote", "assembly.notice_posting")) assertThat(update(statement)).describedAs(statement).isZero()
        else assertThatThrownBy { update(statement) }.describedAs(statement).isInstanceOf(SQLException::class.java)
    }

    @Test
    fun `PM-SEC-010 a new pending_agenda_item text is stored sealed, never in plaintext`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка ${UUID.randomUUID()}", "А", "GA")).entranceId
        val item = EntranceScope.within(EntranceScope.of(entrance)) { pendingAgenda.propose(entrance, "wo-new", "Ратифициране: теч над Петър", "PM-MNT-003") }
        assertThat(item.text).isEqualTo("Ратифициране: теч над Петър")
        val (plain, sealed) = raw(Legacy("assembly.pending_agenda_item", "id", "text", PENDING_TEXT, "", item.pendingItemId))
        assertThat(plain).isNull()
        assertThat(String(sealed!!, Charsets.UTF_8)).doesNotContain("Петър")
    }

    @Test
    fun `PM-SEC-010 sealing existing rows twice changes nothing`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка ${UUID.randomUUID()}", "А", "GA")).entranceId
        val all = legacy(entrance)
        val guarded = all.filter { it.table !in setOf("assembly.proxy", "assembly.agenda_item", "assembly.assembly") }   // a proxy's table never refused an update
        val shaped = "'\\x${"00".repeat(40)}'::bytea"
        val pending = all.last()
        // Rule: PM-SEC-010 — a pending item lets through the sealing alone: in the SYSTEM scope, nothing else changed, never deleted
        val sealPending = "UPDATE assembly.pending_agenda_item SET text = NULL, text_sealed = $shaped"
        refused(pending, "text = NULL, text_sealed = $shaped")
        listOf("$sealPending, source_ref = 'друг'", "$sealPending, rule_id = 'PM-GA-001'", "$sealPending, entrance_id = '${UUID.randomUUID()}'").forEach { statement ->
            assertThatThrownBy { asScope("SYSTEM", null, "$statement WHERE id = '${pending.id}'") }.describedAs(statement).isInstanceOf(SQLException::class.java).hasMessageContaining("append-only")
        }
        listOf("DELETE FROM assembly.pending_agenda_item WHERE id = '${pending.id}'", "TRUNCATE assembly.pending_agenda_item CASCADE").forEach { statement ->
            assertThatThrownBy { asScope("SYSTEM", null, statement) }.describedAs(statement).isInstanceOf(SQLException::class.java).hasMessageContaining("append-only")
            assertThatThrownBy { asScope(entrance.toString(), "domuvai_scoped", statement) }.describedAs(statement).isInstanceOf(SQLException::class.java)
        }
        assertThat(raw(pending).first).isEqualTo(pending.value)
        // Rule: PM-SEC-010 — the notice records let through the sealing alone: the digest the plaintext's, nothing else changed
        val posted = all.single { it.table == "assembly.notice_posting" }
        val released = all.first { it.table == "assembly.notice_release" }
        val digest = "stated_agenda_hash = decode(repeat('11', 32), 'hex')"
        val sealPosted = "UPDATE assembly.notice_posting SET stated_agenda = NULL, stated_agenda_sealed = $shaped"
        val sealReleased = "UPDATE assembly.notice_release SET content = NULL, content_sealed = $shaped, stated_agenda = NULL, stated_agenda_sealed = $shaped"
        // no index, or another column changed: not the sealing
        listOf(sealPosted, "$sealPosted, $digest, stated_place = 'друг'").forEach { statement ->
            assertThat(asScope("SYSTEM", null, "$statement WHERE id = '${posted.id}'")).describedAs(statement).isZero()
        }
        assertThat(update("$sealPosted, $digest WHERE id = '${posted.id}'")).isZero()   // outside the SYSTEM scope
        assertThat(asScope("SYSTEM", null, "DELETE FROM assembly.notice_posting WHERE id = '${posted.id}'")).isZero()
        assertThatThrownBy { asScope("SYSTEM", null, "TRUNCATE assembly.notice_posting CASCADE") }.isInstanceOf(SQLException::class.java).hasMessageContaining("is not emptied")
        listOf(sealReleased, "$sealReleased, $digest, stated_place = 'друг'").forEach { statement ->
            assertThatThrownBy { asScope("SYSTEM", null, "$statement WHERE id = '${released.id}'") }.describedAs(statement).isInstanceOf(SQLException::class.java).hasMessageContaining("append-only")
        }
        assertThatThrownBy { update("$sealReleased, $digest WHERE id = '${released.id}'") }.isInstanceOf(SQLException::class.java).hasMessageContaining("append-only")
        listOf("DELETE FROM assembly.notice_release WHERE id = '${released.id}'", "TRUNCATE assembly.notice_release CASCADE").forEach { statement ->
            assertThatThrownBy { asScope("SYSTEM", null, statement) }.describedAs(statement).isInstanceOf(SQLException::class.java).hasMessageContaining("append-only")
            assertThatThrownBy { asScope(entrance.toString(), "domuvai_scoped", statement) }.describedAs(statement).isInstanceOf(SQLException::class.java)
        }
        assertThat(raw(posted).first).isEqualTo(posted.value)
        assertThat(raw(released).first).isEqualTo(released.value)
        // on a plaintext row: another value, or the sealing shape with another column changed, is not let through
        guarded.forEach {
            refused(it, "${it.column} = 'друг'")
            refused(it, "${it.column} = NULL, ${it.column}_sealed = $shaped, entrance_id = '${UUID.randomUUID()}'")
            assertThat(raw(it).first).isEqualTo(it.value)
        }
        val system = EntranceScope.System("AssemblySealingIT: the one-off sealing")
        val paper = all.first()
        // the sealing shape is let through in the SYSTEM scope alone, and never with another column changed
        val seal = "UPDATE assembly.paper_decision SET custodian = NULL, custodian_sealed = $shaped"
        refused(paper, "custodian = NULL, custodian_sealed = $shaped")
        assertThatThrownBy { asScope("SYSTEM", null, "$seal, protocol_ref = 'друг' WHERE id = '${paper.id}'") }.isInstanceOf(SQLException::class.java).hasMessageContaining("added once")
        // and a protocol archive's too: the same shape outside the SYSTEM scope is not let through
        refused(all.single { it.table == "assembly.protocol_archive" }, "custodian = NULL, custodian_sealed = $shaped")
        listOf("DELETE FROM assembly.paper_decision WHERE id = '${paper.id}'", "TRUNCATE assembly.paper_decision CASCADE").forEach { statement ->
            assertThatThrownBy { asScope("SYSTEM", null, statement) }.describedAs(statement).isInstanceOf(SQLException::class.java).hasMessageContaining("added once")
            assertThatThrownBy { asScope(entrance.toString(), "domuvai_scoped", statement) }.describedAs(statement).isInstanceOf(SQLException::class.java)
        }

        assertThat(EntranceScope.within(system) { sealing.sealExisting() }).isEqualTo(all.size - 1)   // a release's two values go in one update
        val once = all.map { row ->
            val (plain, sealed) = raw(row)
            assertThat(plain).describedAs(row.table).isNull()
            if (row.value.length > 2) assertThat(String(sealed!!, Charsets.UTF_8)).doesNotContain(row.value.substringBefore(' '))
            assertThat(EntranceScope.within(EntranceScope.of(entrance)) { rows.open(entrance, row.field, sealed!!, null) }).isEqualTo(row.value)
            sealed!!.toList()
        }
        assertThat(EntranceScope.within(system) { sealing.sealExisting() }).isZero()
        // Rule: PM-SEC-004 — the basis stays as hashed; the row is named once, and the log is insert-only
        val log = "FROM assembly.plaintext_kept_log WHERE entrance_id = '$entrance'"
        // the release sealed here keeps its unkeyed hashes, and is named with them
        assertThat(connected { c -> c.createStatement().use { s -> s.executeQuery("SELECT string_agg(what || ' ' || row_id, ',' ORDER BY what) $log").use { it.next(); it.getString(1) } } })
            .isEqualTo("assembly.notice_release.content_hash ${released.id},assembly.paper_decision.basis ${paper.id}")
        listOf("DELETE $log", "UPDATE assembly.plaintext_kept_log SET run_at = now()", "TRUNCATE assembly.plaintext_kept_log").forEach { statement ->
            assertThatThrownBy { asScope("SYSTEM", null, statement) }.describedAs(statement).isInstanceOf(SQLException::class.java)
            assertThatThrownBy { asScope(entrance.toString(), "domuvai_scoped", statement) }.describedAs(statement).isInstanceOf(SQLException::class.java)
        }
        assertThat(all.map { raw(it).second!!.toList() }).isEqualTo(once)
        // a sealed pending item takes no further change, in the SYSTEM scope neither
        listOf("text_sealed = $shaped", "text = 'друг', text_sealed = NULL").forEach { set ->
            assertThatThrownBy { asScope("SYSTEM", null, "UPDATE assembly.pending_agenda_item SET $set WHERE id = '${pending.id}'") }
                .describedAs(set).isInstanceOf(SQLException::class.java).hasMessageContaining("append-only")
        }
        // the index alone, in the SYSTEM scope: a sealed row takes no further change
        val reindex = "stated_agenda_hash = decode(repeat('22', 32), 'hex')"
        assertThat(asScope("SYSTEM", null, "UPDATE assembly.notice_posting SET $reindex WHERE id = '${posted.id}'")).isZero()
        assertThatThrownBy { asScope("SYSTEM", null, "UPDATE assembly.notice_release SET $reindex WHERE id = '${released.id}'") }
            .isInstanceOf(SQLException::class.java).hasMessageContaining("append-only")
        // a sealed row without its index is refused as it is written
        listOf("assembly.notice_posting" to posted.id, "assembly.notice_release" to released.id).forEach { (table, id) ->
            assertThatThrownBy {
                connected { c ->
                    c.createStatement().use { s ->
                        s.execute("SET session_replication_role = replica")
                        s.executeUpdate("UPDATE $table SET stated_agenda_hash = NULL WHERE id = '$id'")
                    }
                }
            }.describedAs(table).isInstanceOf(SQLException::class.java).hasMessageContaining("agenda_indexed")
        }
        // on a sealed row: neither another sealed value nor the plaintext back
        guarded.forEach {
            refused(it, "${it.column}_sealed = $shaped")
            refused(it, "${it.column} = 'друг', ${it.column}_sealed = NULL")
        }
        assertThat(all.map { raw(it).second!!.toList() }).isEqualTo(once)
    }
}
