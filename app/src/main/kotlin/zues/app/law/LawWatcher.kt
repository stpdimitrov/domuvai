package zues.app.law

import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * One statute source the watcher polls — configuration (`domuvai.law-watch.sources`), never a site named in code.
 * [law] is the abbreviation the catalogue cites the source's statute by (`source` in docs/rules.json), so a change to it
 * reports the rules that cite that law (PM-LAW-005); the platform's statute unless the deployment says otherwise.
 * A [SourceKind.BILLS] source is a list of bills in progress (PM-LAW-010): [keywords] pick the ones that touch the statute.
 */
data class WatchedSource(
    val id: String, val name: String, val url: String, val schedule: String, val law: String = "ЗУЕС",
    val kind: SourceKind = SourceKind.STATUTE, val keywords: List<String> = emptyList(),
) {
    init {
        require(id.isNotBlank() && url.isNotBlank() && schedule.isNotBlank() && law.isNotBlank()) { "a watched source names its id, url, schedule and law" }
        require(kind != SourceKind.BILLS || (keywords.isNotEmpty() && keywords.none { it.isBlank() })) { "a bills source names the keywords that pick its bills" }
    }
}

/** What a source publishes: the law itself, whose changes are reviewed, or bills that are not law yet. */
enum class SourceKind { STATUTE, BILLS }

/** What a poll got back: the document's bytes, or why there were none. */
sealed interface Fetched {
    class Content(val bytes: ByteArray, val mediaType: String?) : Fetched {
        init { require(bytes.isNotEmpty()) { "an empty answer is a failure, not a document" } }
    }
    data class Unreachable(val reason: String) : Fetched
}

/** The port the watcher reads the world through; the worker's is [HttpSourceFetcher], a test's is a fake. */
fun interface SourceFetcher {
    fun fetch(source: WatchedSource): Fetched
}

/** One poll, as stored: the retrieval, and what it opened, if anything. `changed` is null when nothing was read. */
data class Poll(
    val retrievalId: UUID, val contentSha256: String?, val changed: Boolean?, val reviewTaskId: UUID?, val incidentId: UUID?,
    val watchItemIds: List<UUID> = emptyList(),
)

/**
 * The law watcher (ADR-003: the worker runs it). It detects and archives; it applies nothing. Every write here is made
 * as `domuvai_law_watcher`, a database role with INSERT on the `law` schema's watch tables and no other write anywhere
 * (migration V202612220307) — so whatever this code becomes, it cannot write a rule, a constant or a majority.
 */
@Service
class LawWatcher(private val jdbc: JdbcTemplate, transactions: PlatformTransactionManager, private val clock: Clock) {
    private val tx = TransactionTemplate(transactions)
    private val log = LoggerFactory.getLogger(LawWatcher::class.java)

    // Rule: PM-LAW-004, PM-LAW-008, PM-LAW-010
    fun poll(source: WatchedSource, fetcher: SourceFetcher, deadAfter: Int): Poll {
        require(deadAfter > 0) { "a source is dead after at least one failed run" }
        val fetched = runCatching { fetcher.fetch(source) }.getOrElse { Fetched.Unreachable(it.toString()) }   // the network is outside the transaction
        val at = clock.instant()
        return tx.execute {
            jdbc.execute("SET LOCAL ROLE $WATCHER_ROLE")   // Rule: PM-LAW-001 — the grant, not this code, bounds what is written
            when (fetched) {
                is Fetched.Content -> archive(source, fetched, at)
                is Fetched.Unreachable -> failed(source, fetched.reason, at, deadAfter)
            }
        }!!
    }

    // Rule: PM-LAW-004 — hashed, archived with its URL and retrieval time; a new hash opens a review (PM-LAW-001: applied manually)
    private fun archive(source: WatchedSource, content: Fetched.Content, at: Instant): Poll {
        val sha = sha256(content.bytes)
        val previous = jdbc.queryForList(
            """SELECT content_sha256 FROM law.source_retrieval WHERE source_id = ? AND content_sha256 IS NOT NULL
               ORDER BY retrieved_at DESC LIMIT 1""", String::class.java, source.id,
        ).firstOrNull()
        val changed = changed(previous, sha)
        jdbc.update(
            "INSERT INTO law.source_document (content_sha256, content, media_type) VALUES (?, ?, ?) ON CONFLICT DO NOTHING",
            sha, content.bytes, content.mediaType,
        )
        val retrieval = UUID.randomUUID()
        jdbc.update(
            "INSERT INTO law.source_retrieval (id, source_id, url, retrieved_at, content_sha256, changed) VALUES (?, ?, ?, ?, ?, ?)",
            retrieval, source.id, source.url, java.sql.Timestamp.from(at), sha, changed,
        )
        // Rule: PM-LAW-010 — a bills list is not the statute: it opens watch items, never a review of a change in force
        val items = if (source.kind == SourceKind.BILLS) watchBills(source, content, retrieval, at) else emptyList()
        val task = if (changed && source.kind == SourceKind.STATUTE) UUID.randomUUID().also {
            val impact = impact(source, previous!!, content.bytes)
            jdbc.update(
                """INSERT INTO law.review_task (id, source_id, retrieval_id, previous_sha256, content_sha256, opened_at, impact)
                   VALUES (?, ?, ?, ?, ?, ?, ?::jsonb)""",
                it, source.id, retrieval, previous, sha, java.sql.Timestamp.from(at), JSON.writeValueAsString(impact),
            )
            log.warn("law watch: {} ({}) changed — review task {} opened; articles {}, {} rules affected",
                source.id, source.url, it, impact.articles ?: "unknown", impact.rules.size)
        } else null
        jdbc.update("UPDATE law.source_incident SET closed_at = ? WHERE source_id = ? AND closed_at IS NULL", java.sql.Timestamp.from(at), source.id)
        return Poll(retrieval, sha, changed, task, null, items)
    }

    // Rule: PM-LAW-010 — one low-priority item per matching bill, on first sight (the first read included), never again
    private fun watchBills(source: WatchedSource, content: Fetched.Content, retrieval: UUID, at: Instant): List<UUID> =
        Bills.matching(content.bytes, content.mediaType, source.keywords).mapNotNull { entry ->
            val id = UUID.randomUUID()
            val inserted = jdbc.update(
                """INSERT INTO law.watch_item (id, source_id, retrieval_id, opened_at, priority, entry, entry_sha256)
                   VALUES (?, ?, ?, ?, 'low', ?, ?) ON CONFLICT (source_id, entry_sha256) DO NOTHING""",
                id, source.id, retrieval, java.sql.Timestamp.from(at), entry, sha256(entry.lowercase().toByteArray()),
            )
            id.takeIf { inserted == 1 }?.also { log.info("law watch: {} ({}) lists a bill — low-priority watch item {}: {}", source.id, source.url, it, entry) }
        }

    // Rule: PM-LAW-005 — the review task carries what the change touches: article → rule IDs → files and tests
    private fun impact(source: WatchedSource, previousSha: String, current: ByteArray): ImpactReport {
        val previous = jdbc.queryForObject("SELECT content FROM law.source_document WHERE content_sha256 = ?", ByteArray::class.java, previousSha)!!
        return ImpactIndex.shipped.report(source.law, ImpactIndex.changedArticles(previous, current))
    }

    // Rule: PM-LAW-008 — a failure is a stored run, never a gap; the configured run count of them in a row is an incident
    private fun failed(source: WatchedSource, reason: String, at: Instant, deadAfter: Int): Poll {
        val retrieval = UUID.randomUUID()
        jdbc.update(
            "INSERT INTO law.source_retrieval (id, source_id, url, retrieved_at, failure) VALUES (?, ?, ?, ?, ?)",
            retrieval, source.id, source.url, java.sql.Timestamp.from(at), reason.ifBlank { "unreachable" },
        )
        val failedRuns = jdbc.queryForObject(
            """SELECT count(*) FROM law.source_retrieval r WHERE r.source_id = ? AND r.failure IS NOT NULL
                 AND r.retrieved_at > coalesce((SELECT max(retrieved_at) FROM law.source_retrieval
                                                 WHERE source_id = ? AND failure IS NULL), '-infinity')""",
            Int::class.java, source.id, source.id,
        )!!
        val open = jdbc.queryForObject("SELECT count(*) > 0 FROM law.source_incident WHERE source_id = ? AND closed_at IS NULL", Boolean::class.java, source.id)!!
        val incident = if (dead(failedRuns, deadAfter, open)) UUID.randomUUID().also {
            jdbc.update(
                "INSERT INTO law.source_incident (id, source_id, opened_at, failed_runs, last_failure) VALUES (?, ?, ?, ?, ?)",
                it, source.id, java.sql.Timestamp.from(at), failedRuns, reason.ifBlank { "unreachable" },
            )
            log.error("law watch: INCIDENT {} — {} ({}) unreachable for {} consecutive runs: {}", it, source.id, source.url, failedRuns, reason)
        } else null
        if (incident == null) log.warn("law watch: {} ({}) unreachable, run {} of {}: {}", source.id, source.url, failedRuns, deadAfter, reason)
        return Poll(retrieval, null, null, null, incident)
    }

    companion object {
        /** Made by the migration V202612220307__law_watcher; the login may become it, and it writes the watch tables only. */
        const val WATCHER_ROLE = "domuvai_law_watcher"

        private val JSON = com.fasterxml.jackson.module.kotlin.jacksonObjectMapper()

        /** The first read of a source is its baseline, not a change; after it, any other hash is one. */
        // Rule: PM-LAW-004
        fun changed(previous: String?, current: String): Boolean = previous != null && previous != current

        /** Dead once the run count in a row reaches the configured one — raised once per outage. */
        // Rule: PM-LAW-008
        fun dead(failedRuns: Int, deadAfter: Int, incidentOpen: Boolean): Boolean = failedRuns >= deadAfter && !incidentOpen

        fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
