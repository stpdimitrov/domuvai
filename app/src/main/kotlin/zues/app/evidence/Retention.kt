package zues.app.evidence

import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import zues.app.EntranceScope
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.Constant
import zues.law.ENGINE_VERSION
import zues.law.documentRetentionOn
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.HexFormat
import java.util.UUID

/** The retention period a document of a kind has in force on a day — the law's (`documentRetentionOn`), or a test's. */
fun interface RetentionPeriods {
    fun of(kind: DocumentKind, on: LocalDate): Constant?
}

/**
 * The first day [document] may be deleted, or none: never while its kind has no retention period in force on [on]
 * (Rule: PM-DOC-005). The period runs from the Sofia day it was stored; a later day it was marked with
 * ([StoredDocument.retentionUntil] — a contractual period, or an earlier pass's reading of a longer period) holds it
 * longer, never shorter. Pure.
 */
// Rule: PM-DOC-005
fun deletableFrom(document: StoredDocument, period: Constant?): LocalDate? {
    val months = period?.value?.toBigDecimal()?.longValueExact() ?: return null
    val statutoryEnd = LocalDate.parse(toSofiaDate(document.storedAt)).plusMonths(months)
    return document.retentionUntil?.takeIf { it.isAfter(statutoryEnd) } ?: statutoryEnd
}

/** What one retention pass did on [on]: documents it marked with their day, and documents it deleted. */
data class RetentionRun(val on: LocalDate, val marked: Int, val deleted: Int, val failedEntrances: Int)

/**
 * The retention pass (Rule: PM-DOC-005): every entrance's documents, one entrance per transaction. A document of a kind
 * with a period in force and no day marked yet is marked with the day its period ends ([Documents.markForDeletion]), so
 * a later shortening of the period does not bring it forward. A document goes once every version of it is past its
 * day — the latest version first, so a version's line is never broken — each with its log row written before its row
 * and its bytes are removed; bytes another document still names are kept.
 */
@Service
class RetentionPass internal constructor(
    private val documents: Documents,
    private val store: DocumentStore,
    private val deletions: DeletionStore,
    private val transactions: TransactionTemplate,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // Rule: PM-DOC-005
    fun run(periods: RetentionPeriods = RetentionPeriods { kind, on -> documentRetentionOn(kind.name, on.toString()) }): RetentionRun {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))      // the Sofia day (PM-SYS-004)
        var marked = 0
        var deleted = 0
        var failed = 0
        deletions.entrancesWithDocuments().forEach { entranceId ->
            try {
                val (m, d) = transactions.execute { pass(entranceId, today, periods) }!!
                marked += m
                deleted += d
            } catch (e: RuntimeException) {
                failed++
                log.error("retention pass failed for entrance {} on {}", entranceId, today, e)
            }
        }
        return RetentionRun(today, marked, deleted, failed)
    }

    /** One entrance on [today]. Returns how many documents were marked and how many deleted. */
    // Rule: PM-DOC-005
    internal fun pass(entranceId: UUID, today: LocalDate, periods: RetentionPeriods): Pair<Int, Int> {
        val all = store.allOf(entranceId)
        val due = all.associate { d -> d.id to (periods.of(d.kind, today)?.let { p -> deletableFrom(d, p)?.let { it to p } }) }
        var marked = 0
        all.filter { it.retentionUntil == null }.forEach { d ->
            due[d.id]?.let { (day, _) -> documents.markForDeletion(entranceId, d.id, day); marked++ }
        }
        var deleted = 0
        all.groupBy { it.documentKey }.values
            .filter { line -> line.all { v -> due[v.id]?.let { (day, _) -> !today.isBefore(day) } == true } }
            .forEach { line ->
                line.sortedByDescending { it.versionNo }.forEach { v ->
                    val (day, period) = due.getValue(v.id)!!
                    deletions.delete(v, day, period, today, clock.instant())
                    deleted++
                }
            }
        return marked to deleted
    }
}

/** The deletion log and the deletes it lets through (V202612251753__document_retention_deletion). */
@Repository
internal class DeletionStore(private val jdbc: JdbcClient, private val files: DocumentStore) {

    fun entrancesWithDocuments(): List<UUID> =
        jdbc.sql("SELECT DISTINCT entrance_id FROM evidence.document ORDER BY entrance_id").query(UUID::class.java).list()

    /** The log row first — the database lets no document or bytes go without one — then the row, then bytes no document names. */
    // Rule: PM-DOC-005
    fun delete(d: StoredDocument, deletableFrom: LocalDate, period: Constant, on: LocalDate, at: Instant) {
        val periodText = "${period.code} ${period.value} in force from ${period.inForceFrom} (${period.source}; verified ${period.verified})"
        val reason = "retention period of ${d.kind} ended: $periodText"
        val basis = "PM-DOC-005: document ${d.id} (version ${d.versionNo} of ${d.documentKey}), ${d.kind} of ${d.entityRef}, stored ${d.storedAt}, " +
            "marked ${d.retentionUntil ?: "none"}; $periodText; deletable from $deletableFrom; deleted on $on"
        jdbc.sql(
            "INSERT INTO evidence.deletion_log (document_id, entrance_id, entity_ref, kind, content_hash, display_copy_hash, deleted_at, deleted_by, " +
                "reason, retention_until, period, basis, basis_hash, law_version, engine_version) VALUES (?, ?, ?, ?, ?, ?, ?, NULL, ?, ?, ?, ?, ?, ?, ?)",
        ).params(
            d.id, d.entranceId, d.entityRef, d.kind.name, d.contentHash, d.photoMetadata?.displayCopyHash, Timestamp.from(at),
            reason, java.sql.Date.valueOf(deletableFrom), periodText, basis, sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION,
        ).update()
        jdbc.sql("DELETE FROM evidence.document WHERE id = ? AND entrance_id = ?").params(d.id, d.entranceId).update()
        listOfNotNull(d.contentHash, d.photoMetadata?.displayCopyHash).distinct().forEach { hash ->
            // Rule: PM-DOC-001 — after any upload that holds the file, before the next one (DocumentStore.lockFile)
            files.lockFile(d.entranceId, hash)
            files.lockFile(null, hash)
            jdbc.sql(
                "DELETE FROM evidence.blob b WHERE b.content_hash = ? AND NOT EXISTS " +
                    "(SELECT 1 FROM evidence.document x WHERE x.content_hash = b.content_hash OR x.display_copy_hash = b.content_hash)",
            ).param(hash).update()
            // Rule: PM-SEC-010 — the entrance's sealed copy, once no document of the entrance names it
            jdbc.sql(
                "DELETE FROM evidence.sealed_blob s WHERE s.entrance_id = ? AND s.content_hash = ? AND NOT EXISTS " +
                    "(SELECT 1 FROM evidence.document x WHERE x.entrance_id = s.entrance_id AND (x.content_hash = s.content_hash OR x.display_copy_hash = s.content_hash))",
            ).params(d.entranceId, hash).update()
        }
    }

    private fun sha256(text: String): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray()))
}

/**
 * The worker's night (ADR-003): with `DOMUVAI_WORKER_SWEEP=on` the retention pass runs at 00:45 Sofia time, after the
 * compliance sweep, across every entrance's documents. The api leaves it off.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = ["domuvai.worker.sweep"], havingValue = "on")
class NightlyRetention(private val pass: RetentionPass) {
    // Rule: PM-DOC-005
    @Scheduled(cron = "0 45 0 * * *", zone = "Europe/Sofia")
    fun nightly() {
        EntranceScope.within(EntranceScope.System("nightly document retention pass")) { pass.run() }   // every entrance's documents (ADR-002 §2)
    }
}
