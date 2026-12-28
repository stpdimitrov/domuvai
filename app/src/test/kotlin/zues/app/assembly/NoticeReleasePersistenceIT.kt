package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.ConnectionCallback
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.Keyring
import zues.app.KeyringRow
import zues.app.Kms
import zues.app.SharedPostgres
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegistryService
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** The release of an agent-drafted notice on a real Postgres: kept as entered, and a notice of agent origin needs it. Docker-gated. */
@Testcontainers(disabledWithoutDocker = true)
// no DEK kept in memory past a millisecond, so a rotated key is in force at once
@SpringBootTest(properties = ["domuvai.auth.mode=off", "domuvai.keyring.dek-cache=1ms"])
class NoticeReleasePersistenceIT {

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

    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var aggregates: JdbcAggregateTemplate
    @Autowired lateinit var releases: NoticeReleaseRepository
    @Autowired lateinit var rows: AssemblyRows
    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var kms: Kms

    /** A second key version for [entrance], wrapped under its own KEK: what a rotation leaves. */
    private fun rotate(entrance: UUID) {
        val keyId = jdbc.queryForObject("SELECT kms_key_id FROM app.entrance_key WHERE entrance_id = ? AND key_version = 1", String::class.java, entrance)!!
        jdbc.update(
            "INSERT INTO app.entrance_key (entrance_id, key_version, kms_key_id, wrapped_dek, algorithm, created_at, software_version) VALUES (?, 2, ?, ?, 'AES-256-GCM', now(), 'e')",
            entrance, keyId, kms.wrap(keyId, ByteArray(Keyring.DEK_BYTES) { 7 }, KeyringRow.context(entrance, 2)),
        )
        Thread.sleep(5)
    }

    private val now = Instant.now().truncatedTo(ChronoUnit.MICROS)
    private val text = "ПОКАНА: управителят свиква общо събрание на 15.01.2027 от 18:30 ч."

    private fun seeded(): Triple<UUID, UUID, UUID> {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка ${UUID.randomUUID()}", "А", "GA")).entranceId   // with its key
        val parties = List(2) { UUID.randomUUID().also { p -> jdbc.update("INSERT INTO registry.party (id, full_name, entrance_id) VALUES (?, ?, ?)", p, "Лице $it", entrance) } }
        val assembly = aggregates.insert(Assembly(
            UUID.randomUUID(), entrance, parties[0], "BM", now.plus(20, ChronoUnit.DAYS), "фоайето", "IN_PERSON", "DRAFT", false, null,
            convenedLoginIssuer = "https://id.example.test", convenedLoginSubject = "login-manager",
        ))
        return Triple(entrance, assembly.id, parties[0]).also { coSignatory = parties[1] }
    }
    private var coSignatory: UUID = UUID(0, 0)

    private fun release(entrance: UUID, assembly: UUID, by: UUID, content: String = text) = NoticeRelease(
        UUID.randomUUID(), entrance, assembly, UUID.randomUUID(), sha256Of(text), content, sha256Of(content), by, "https://id.example.test", "login-manager",
        "BM", now, now.plus(20, ChronoUnit.DAYS), "фоайето", "1. Отчет", """{"rules":["PM-GA-004"],"sources":[]}""", "ab".repeat(32), "1.9", "engine-test",
    )

    private fun posting(entrance: UUID, assembly: UUID, by: UUID, proposalId: UUID?, releaseId: UUID?, agenda: String = "1. Отчет") = NoticePosting(
        UUID.randomUUID(), entrance, assembly, now, by, coSignatory, "3f".repeat(32), now.plus(20, ChronoUnit.DAYS), "фоайето", agenda, now,
        loginIssuer = "https://id.example.test", loginSubject = "login-manager", proposalId = proposalId, noticeReleaseId = releaseId,
    )

    @Test
    fun `PM-AI-002 an agent-originated notice without its release row is refused by the database`() {
        val (entrance, assembly, manager) = seeded()
        val kept = aggregates.insert(release(entrance, assembly, manager))
        assertThatThrownBy { aggregates.insert(posting(entrance, assembly, manager, kept.proposalId, null, agenda = "1. Друго")) }
            .hasStackTraceContaining("notice_posting_agent_origin_released")
        assertThatThrownBy { aggregates.insert(posting(entrance, assembly, manager, UUID.randomUUID(), kept.id)) }   // another proposal's release
            .hasStackTraceContaining("notice_posting_release_of_its_proposal")
        val (_, other, _) = seeded()
        assertThatThrownBy { aggregates.insert(posting(entrance, other, manager, kept.proposalId, kept.id)) }   // another assembly's release
            .hasStackTraceContaining("notice_posting_release_of_its_proposal")
        // origin is not the caller's to declare: the notice the release states, posted naming no release
        assertThatThrownBy { aggregates.insert(posting(entrance, assembly, manager, null, null)) }.hasStackTraceContaining("notice_posting_names_its_release")
        // the release names an agenda the posting does not state (an item taken off since)
        assertThatThrownBy { aggregates.insert(posting(entrance, assembly, manager, kept.proposalId, kept.id, agenda = "1. Друго")) }
            .hasStackTraceContaining("notice_posting_states_its_release")
        val posted = aggregates.insert(posting(entrance, assembly, manager, kept.proposalId, kept.id))
        assertThat(jdbc.queryForObject("SELECT notice_release_id FROM assembly.notice_posting WHERE id = ?", UUID::class.java, posted.id)).isEqualTo(kept.id)
        aggregates.insert(posting(entrance, assembly, manager, null, null, agenda = "1. Друго"))   // a person's notice of another agenda names neither
    }

    private fun <T> scoped(entrance: UUID, work: () -> T): T = EntranceScope.within(EntranceScope.of(entrance), work)

    /** The raw row's plaintext column and sealed one, as stored. */
    private fun raw(table: String, column: String, id: UUID): Pair<Any?, ByteArray?> =
        jdbc.queryForMap("SELECT $column AS plain, ${column}_sealed AS sealed FROM $table WHERE id = ?", id).let { it["plain"] to it["sealed"] as ByteArray? }

    private fun storedSealed(table: String, column: String, id: UUID) {
        val (plain, sealed) = raw(table, column, id)
        assertThat(plain).isNull()
        assertThat(String(sealed!!, Charsets.UTF_8)).doesNotContain("Петър")
    }

    private val named = "1. Ремонт над ап. на Петър"

    private fun sealedRelease(entrance: UUID, assembly: UUID, by: UUID): NoticeRelease =
        scoped(entrance) { rows.insert(release(entrance, assembly, by, "$text\n$named").copy(statedAgenda = named)) }

    @Test
    fun `PM-SEC-010 a new notice_release content is stored sealed, never in plaintext`() {
        val (entrance, assembly, manager) = seeded()
        val kept = sealedRelease(entrance, assembly, manager)
        assertThat(kept.content).isEqualTo("$text\n$named")
        storedSealed("assembly.notice_release", "content", kept.id)
    }

    @Test
    fun `PM-SEC-010 a new notice_release stated_agenda is stored sealed, never in plaintext`() {
        val (entrance, assembly, manager) = seeded()
        val kept = sealedRelease(entrance, assembly, manager)
        assertThat(kept.statedAgenda).isEqualTo(named)
        storedSealed("assembly.notice_release", "stated_agenda", kept.id)
    }

    @Test
    fun `PM-SEC-010 a new notice_release content_hash is stored keyed, never the unkeyed hash of the text`() {
        val (entrance, assembly, manager) = seeded()
        fun released(content: String) = scoped(entrance) { rows.insert(release(entrance, assembly, manager, content).copy(statedAgenda = named)) }
        fun hashes(id: UUID) = jdbc.queryForMap("SELECT proposed_hash, content_hash, hash_keyed FROM assembly.notice_release WHERE id = ?", id)
        val unedited = released(text)
        val row = hashes(unedited.id)
        assertThat(row["hash_keyed"]).isEqualTo(true)
        assertThat(row["content_hash"]).isEqualTo(unedited.contentHash).isNotEqualTo(sha256Of(text)).isEqualTo(row["proposed_hash"])
        // Rule: PM-AI-002 — the exact content: an edit of white space alone is another one
        val edited = hashes(released("$text ").id)
        assertThat(edited["content_hash"]).isNotEqualTo(edited["proposed_hash"])
        rotate(entrance)
        val stored = aggregates.findById(unedited.id, NoticeRelease::class.java)!!
        assertThat(scoped(entrance) { rows.holdsItsContent(stored) }).isTrue()   // checked under the version that sealed it
        assertThat(scoped(entrance) { rows.holdsItsContent(stored.copy(contentHash = sha256Of(text))) }).isFalse()
        assertThat(scoped(entrance) { rows.holdsItsContent(stored.copy(contentHash = edited["content_hash"] as String)) }).isFalse()
    }

    @Test
    fun `PM-AI-002 a tampered release no longer holds its content, sealed or plaintext`() {
        val (entrance, assembly, manager) = seeded()
        val sealed = sealedRelease(entrance, assembly, manager)
        val other = scoped(entrance) { rows.insert(release(entrance, assembly, manager, "$text\n2. Друго").copy(statedAgenda = named)) }
        val plain = aggregates.insert(release(entrance, assembly, manager))
        fun tamper(set: String, id: UUID) = jdbc.execute(ConnectionCallback { c ->
            c.createStatement().use { s ->
                s.execute("SET session_replication_role = replica")
                // the connection goes back to the pool: triggers on again, whether or not the update was refused
                try { s.executeUpdate("UPDATE assembly.notice_release SET $set WHERE id = '$id'") } finally { s.execute("SET session_replication_role = origin") }
            }
        })
        fun holds(id: UUID) = scoped(entrance) { rows.holdsItsContent(aggregates.findById(id, NoticeRelease::class.java)!!) }
        tamper("content_sealed = (SELECT content_sealed FROM assembly.notice_release WHERE id = '${other.id}')", sealed.id)   // another release's words
        assertThat(holds(sealed.id)).isFalse()
        tamper("content_hash = '${"00".repeat(32)}'", other.id)
        assertThat(holds(other.id)).isFalse()
        // a plaintext row is the database's to check, even with its triggers off; it is never marked keyed
        assertThatThrownBy { tamper("content = 'друг'", plain.id) }.hasStackTraceContaining("notice_release_hash_is_the_content")
        assertThatThrownBy { tamper("hash_keyed = true", plain.id) }.hasStackTraceContaining("notice_release_keyed_is_sealed")
        assertThat(holds(plain.id)).isTrue()
    }

    @Test
    fun `PM-SEC-010 a new notice_posting stated_agenda is stored sealed, never in plaintext`() {
        val (entrance, assembly, manager) = seeded()
        val kept = sealedRelease(entrance, assembly, manager)
        fun post(release: NoticeRelease?, agenda: String) =
            scoped(entrance) { rows.insert(posting(entrance, assembly, manager, release?.proposalId, release?.id, agenda), kept.statedAgendaSealed) }
        // Rule: PM-AI-002 — the digests of two sealed rows still tell one agenda from another
        assertThatThrownBy { post(kept, "1. Друго") }.hasStackTraceContaining("notice_posting_states_its_release")
        assertThatThrownBy { post(null, named) }.hasStackTraceContaining("notice_posting_names_its_release")
        val posted = post(kept, named)
        assertThat(posted.statedAgenda).isEqualTo(named)
        storedSealed("assembly.notice_posting", "stated_agenda", posted.id)
        val read = scoped(entrance) { rows.opened(aggregates.findById(posted.id, NoticePosting::class.java)!!) }
        assertThat(read.statedAgenda).isEqualTo(named)
    }

    @Test
    fun `PM-AI-002 a posting after a key rotation still states its release`() {
        val (entrance, assembly, manager) = seeded()
        val kept = sealedRelease(entrance, assembly, manager)
        rotate(entrance)
        val stored = aggregates.findById(kept.id, NoticeRelease::class.java)!!
        fun post(release: NoticeRelease?, agenda: String) =
            scoped(entrance) { rows.insert(posting(entrance, assembly, manager, release?.proposalId, release?.id, agenda), stored.statedAgendaSealed) }
        assertThatThrownBy { post(null, named) }.hasStackTraceContaining("notice_posting_names_its_release")
        val posted = post(stored, named)
        val (_, sealed) = raw("assembly.notice_posting", "stated_agenda", posted.id)
        assertThat(sealed!![4].toInt()).isEqualTo(2)   // sealed under the new version, indexed under the release's
        assertThat(jdbc.queryForObject("SELECT p.stated_agenda_hash = r.stated_agenda_hash FROM assembly.notice_posting p JOIN assembly.notice_release r ON r.id = p.notice_release_id WHERE p.id = ?",
            Boolean::class.java, posted.id)).isTrue()
    }

    @Test
    fun `PM-AI-002 a release keeps the exact content approved - its hash is the content's, and it is never changed`() {
        val (entrance, assembly, manager) = seeded()
        val edited = aggregates.insert(release(entrance, assembly, manager, "$text\n2. Разни"))
        assertThat(jdbc.queryForObject("SELECT proposed_hash <> content_hash FROM assembly.notice_release WHERE id = ?", Boolean::class.java, edited.id)).isTrue()
        assertThatThrownBy { aggregates.insert(release(entrance, assembly, manager).copy(contentHash = "00".repeat(32))) }
            .hasStackTraceContaining("notice_release_hash_is_the_content")
        assertThat(releases.findByAssemblyId(assembly).map { it.id }).containsExactly(edited.id)
        for (change in listOf("UPDATE assembly.notice_release SET content = 'x' WHERE id = '${edited.id}'",
            "DELETE FROM assembly.notice_release WHERE id = '${edited.id}'", "TRUNCATE assembly.notice_release CASCADE")) {
            assertThatThrownBy { jdbc.execute(change) }.isInstanceOf(DataAccessException::class.java)
        }
    }
}
