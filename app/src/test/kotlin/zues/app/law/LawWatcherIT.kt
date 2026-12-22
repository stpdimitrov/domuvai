package zues.app.law

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** The law watcher against a real Postgres, its network a fake: what it archives, what it raises, what it may write. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
class LawWatcherIT {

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
    @Autowired lateinit var transactions: PlatformTransactionManager

    private var now = Instant.parse("2027-01-04T05:00:00Z")
    private val watcher by lazy { LawWatcher(jdbc, transactions, object : Clock() {
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId?) = this
        override fun instant(): Instant = now.also { now = now.plusSeconds(86_400) }   // one poll a day
    }) }

    /** Reads as the deployment: a request's role has no grant on the law schema. */
    private fun <T> sys(work: () -> T): T = EntranceScope.within(EntranceScope.System("test: the watch tables as stored"), work)

    private fun source() = WatchedSource("src-${UUID.randomUUID()}", "test source", "https://example.invalid/zues", "0 0 7 * * *")
    private fun answer(text: String) = SourceFetcher { Fetched.Content(text.toByteArray(), "text/html") }
    private val dead = SourceFetcher { Fetched.Unreachable("connect timed out") }

    @Test
    fun `PM-LAW-004 every poll is archived with its URL and time, so what the law said on a day can be shown later`() { sys {
        val s = source()
        val first = watcher.poll(s, answer("чл. 51 — 1 евро"), 3)
        val same = watcher.poll(s, answer("чл. 51 — 1 евро"), 3)
        val amended = watcher.poll(s, answer("чл. 51 — 2 евро"), 3)

        assertThat(first.changed).isEqualTo(false)            // the baseline
        assertThat(same.changed).isEqualTo(false)
        assertThat(amended.changed).isEqualTo(true)
        assertThat(listOf(first, same).map { it.reviewTaskId }).containsOnlyNulls()
        val task = jdbc.queryForMap("SELECT previous_sha256, content_sha256, retrieval_id FROM law.review_task WHERE id = ?", amended.reviewTaskId)
        assertThat(task["previous_sha256"]).isEqualTo(first.contentSha256)
        assertThat(task["content_sha256"]).isEqualTo(amended.contentSha256)

        // Years later: the bytes in force on the day of the second poll, with where and when they were read.
        val onTheDay = jdbc.queryForMap(
            """SELECT r.url, r.retrieved_at, d.content FROM law.source_retrieval r JOIN law.source_document d USING (content_sha256)
                WHERE r.source_id = ? AND r.retrieved_at <= '2027-01-05T12:00:00Z' ORDER BY r.retrieved_at DESC LIMIT 1""", s.id,
        )
        assertThat(String(onTheDay["content"] as ByteArray)).isEqualTo("чл. 51 — 1 евро")
        assertThat(onTheDay["url"]).isEqualTo(s.url)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM law.source_retrieval WHERE source_id = ?", Int::class.java, s.id)).isEqualTo(3)
        assertThat(LawWatcher.sha256("чл. 51 — 1 евро".toByteArray())).isEqualTo(first.contentSha256)
    } }

    @Test
    fun `PM-LAW-008 a source dead for the configured runs is one incident, and its silence is stored, never read as no change`() { sys {
        val s = source()
        watcher.poll(s, answer("текст"), 3)
        val runs = (1..4).map { watcher.poll(s, dead, 3) }

        assertThat(runs.map { it.changed }).containsOnlyNulls()   // unknown, not "no change"
        assertThat(runs.take(2).map { it.incidentId }).containsOnlyNulls()
        assertThat(runs[2].incidentId).isNotNull()
        assertThat(runs[3].incidentId).isNull()        // raised once per outage
        val incident = jdbc.queryForMap("SELECT failed_runs, last_failure, closed_at FROM law.source_incident WHERE id = ?", runs[2].incidentId)
        assertThat(incident["failed_runs"]).isEqualTo(3)
        assertThat(incident["last_failure"]).isEqualTo("connect timed out")
        assertThat(jdbc.queryForObject("SELECT count(*) FROM law.source_retrieval WHERE source_id = ? AND failure IS NOT NULL AND changed IS NULL", Int::class.java, s.id)).isEqualTo(4)

        watcher.poll(s, answer("текст"), 3)            // it answers again: the incident closes, the next outage counts afresh
        assertThat(jdbc.queryForObject("SELECT closed_at IS NOT NULL FROM law.source_incident WHERE id = ?", Boolean::class.java, runs[2].incidentId)).isTrue()
        assertThat(watcher.poll(s, dead, 3).incidentId).isNull()

        val thrown = watcher.poll(source(), { error("DNS failure") }, 1)   // a fetcher that throws is a failed run too
        assertThat(thrown.incidentId).isNotNull()
    } }

    @Test
    fun `PM-LAW-001 the watcher's database role writes its watch tables and nothing else, no rule, constant or majority`() { sys {
        val writable = jdbc.queryForList(
            """SELECT format('%I.%I', n.nspname, c.relname) FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE c.relkind IN ('r', 'p', 'v') AND n.nspname NOT IN ('pg_catalog', 'information_schema')
                  AND (has_table_privilege(?, c.oid, 'INSERT') OR has_table_privilege(?, c.oid, 'UPDATE')
                    OR has_table_privilege(?, c.oid, 'DELETE') OR has_table_privilege(?, c.oid, 'TRUNCATE'))""",
            String::class.java, *Array(4) { LawWatcher.WATCHER_ROLE },
        )
        assertThat(writable).containsExactlyInAnyOrder("law.source_document", "law.source_retrieval", "law.review_task", "law.source_incident")
        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_auth_members m JOIN pg_roles r ON r.oid = m.member WHERE r.rolname = ?", Int::class.java, LawWatcher.WATCHER_ROLE))
            .isZero()                                  // it inherits no other role's grants

        val asWatcher = TransactionTemplate(transactions)
        fun attempt(sql: String) = asWatcher.execute { jdbc.execute("SET LOCAL ROLE ${LawWatcher.WATCHER_ROLE}"); jdbc.execute(sql) }
        assertThatThrownBy { attempt("CREATE TABLE law.legal_constant (id int)") }.rootCause().hasMessageContaining("permission denied")
        assertThatThrownBy { attempt("DELETE FROM money.posting") }.rootCause().hasMessageContaining("permission denied")
        assertThatThrownBy { attempt("DELETE FROM law.review_task") }.rootCause().hasMessageContaining("permission denied")   // append-only
        assertThatThrownBy { attempt("UPDATE law.source_document SET media_type = 'x'") }.rootCause().hasMessageContaining("permission denied")
    } }
}
