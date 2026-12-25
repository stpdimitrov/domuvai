package zues.app.evidence

import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.WhoAsks
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.time.Clock
import java.time.LocalDate
import java.util.HexFormat
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The matters a case file is exported for (Rule: PM-DOC-006): an arrears claim, or an expulsion case. */
enum class CaseMatter { ARREARS, EXPULSION }

/** One line of the bundle's index: its place in the order, the day stored (Sofia), the kind, a title, the file and its SHA-256. */
data class CaseFileEntry(val no: Int, val date: String, val kind: String, val title: String, val documentId: UUID, val path: String, val sha256: String)

/** The bundle as exported: the archive, its index, and the hashes the export log keeps. */
class CaseFileBundle(val archive: ByteArray, val index: List<CaseFileEntry>, val indexHash: String, val contentHash: String)

/** A document of the matter as it goes into the bundle: the document and its bytes, the signature report where it has one. */
class CaseFileDocument(val document: StoredDocument, val content: ByteArray, val signatureReport: ByteArray? = null)

/** The policy refused the exporter → 403 naming the rule. */
class CaseFileRefused(val ruleId: String) : RuntimeException("a case file is exported by those who read every document and the arrears of the entrance")

/**
 * Compose the case file of one matter (Rule: PM-DOC-006): every document in chronological order — the moment stored,
 * then the id — each as its bytes unchanged under a numbered name, its signature validation report beside it (PM-DOC-008),
 * and `000-index.csv` listing number, date, kind, title, file and hash. Pure: the same documents give the same bytes.
 */
// Rule: PM-DOC-006
fun composeCaseFile(matter: CaseMatter, entityRef: String, documents: List<CaseFileDocument>): CaseFileBundle {
    require(entityRef.matches(ENTITY_REF)) { "the matter is named by its entity, <type>:<uuid>" }
    if (documents.isEmpty()) throw NoSuchElementException("no document of $entityRef in the entrance: nothing to bundle (PM-DOC-006)")
    val ordered = documents.sortedWith(compareBy({ it.document.storedAt }, { it.document.id }))
    val files = mutableListOf<Pair<String, ByteArray>>()
    val index = ordered.mapIndexed { i, f ->
        val d = f.document
        val date = toSofiaDate(d.storedAt)
        val stem = "%03d-%s-%s-v%d".format(i + 1, date, d.kind.name.lowercase(), d.versionNo)
        val path = "$stem.${extension(d.mediaType)}"
        files += path to f.content
        f.signatureReport?.let { files += "$stem-signature-report.${extension(d.signatureReport?.mediaType)}" to it }
        CaseFileEntry(i + 1, date, d.kind.name, "${d.kind.name} v${d.versionNo}", d.id, path, sha256(f.content))
    }
    val csv = buildString {
        append("no,date,kind,title,document_id,file,sha256\n")
        index.forEach { append("${it.no},${it.date},${it.kind},${it.title},${it.documentId},${it.path},${it.sha256}\n") }
        append("# matter ${matter.name} of $entityRef, ${index.size} documents, oldest first\n")
    }.toByteArray()
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
        (listOf(INDEX to csv) + files).forEach { (path, bytes) ->
            zip.putNextEntry(ZipEntry(path).apply { time = FIXED_TIME })
            zip.write(bytes)
            zip.closeEntry()
        }
    }
    val archive = out.toByteArray()
    return CaseFileBundle(archive, index, sha256(csv), sha256(archive))
}

private const val INDEX = "000-index.csv"
private const val FIXED_TIME = 315532800000L   // 1980-01-01: the archive's bytes are its files' alone

private fun extension(mediaType: String?) = when (mediaType) {
    "application/pdf" -> "pdf"; "image/jpeg" -> "jpg"; "image/png" -> "png"; "application/xml", "text/xml" -> "xml"
    "text/plain" -> "txt"; "application/json" -> "json"; else -> "bin"
}

/**
 * The case file of a matter (Rule: PM-DOC-006), exported by whoever reads every document of the entrance and its
 * arrears — the manager, the board, the controller: existing lines of the matrix, never one of evidence's own. Each
 * export is entered in the insert-only log of personal-data access (PM-SEC-004): who, which matter, when, its hashes.
 */
@Service
class CaseFiles internal constructor(
    private val documents: Documents,
    private val log: CaseFileLog,
    private val policy: Policy,
    private val clock: Clock,
) {
    // Rule: PM-DOC-006
    // Rule: PM-SEC-004
    @Transactional
    fun export(entranceId: UUID, matter: CaseMatter, entityRef: String, who: Asking): CaseFileBundle {
        require(entityRef.matches(ENTITY_REF)) { "the matter is named by its entity, <type>:<uuid>" }
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        val decisions = CASE_READS.map { policy.decide(who, it, Resource.OfEntrance(entranceId), today) }
        decisions.firstOrNull { !it.allowed }?.let { throw CaseFileRefused(it.ruleId) }
        val bundle = composeCaseFile(matter, entityRef, documents.exportCaseFile(entranceId, entityRef).map { d ->
            CaseFileDocument(d, checkNotNull(documents.content(entranceId, d.id)) { "the bytes of document ${d.id} are missing" }, documents.signatureReport(entranceId, d.id))
        })
        log.add(entranceId, matter, entityRef, who, decisions.first().ruleId, bundle)
        return bundle
    }

    private companion object {
        val CASE_READS = listOf(Action.READ_WORK_ORDERS, Action.READ_ENTRANCE_ARREARS)
    }
}

/** Insert-only: an export is entered once (a trigger refuses a change) and never removed (PM-SEC-004). */
@Repository
internal class CaseFileLog(private val jdbc: JdbcClient) {
    fun add(entranceId: UUID, matter: CaseMatter, entityRef: String, who: Asking, ruleId: String, bundle: CaseFileBundle) {
        jdbc.sql(
            "INSERT INTO evidence.case_file_export (id, entrance_id, matter, entity_ref, exported_by, login_issuer, login_subject, rule_id, " +
                "document_ids, index_hash, content_hash) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ).params(
            UUID.randomUUID(), entranceId, matter.name, entityRef, who.party, who.login?.issuer, who.login?.subject, ruleId,
            bundle.index.map { it.documentId }.toTypedArray(), bundle.indexHash, bundle.contentHash,
        ).update()
    }
}

@RestController
@RequestMapping("/api/evidence/entrances/{entranceId}/case-files")
class CaseFileController(private val cases: CaseFiles, private val who: WhoAsks) {
    /** Export the case file of one matter: a zip of its documents, oldest first, with an index; the export is logged (PM-DOC-006, PM-SEC-004). */
    // Rule: PM-DOC-006
    @PostMapping(produces = ["application/zip"])
    fun export(
        @PathVariable entranceId: UUID, @RequestParam matter: CaseMatter, @RequestParam entityRef: String, signedIn: JwtAuthenticationToken?,
    ): ResponseEntity<ByteArray> {
        val bundle = cases.export(entranceId, matter, entityRef, who.of(signedIn))
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"case-file-${matter.name.lowercase()}-${entityRef.substringAfter(':')}.zip\"")
            .header("X-Content-SHA256", bundle.contentHash)
            .contentType(MediaType.parseMediaType("application/zip")).body(bundle.archive)
    }

    @ExceptionHandler(CaseFileRefused::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onRefused(e: CaseFileRefused): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId)

    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onEmpty(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "nothing to bundle"))
}

private fun sha256(bytes: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
