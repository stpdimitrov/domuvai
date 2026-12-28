package zues.app.evidence

import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Component
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.PlaintextToSeal
import zues.app.identity_org.WhoAsks
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.HexFormat
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * What the handover pack holds (Rule: PM-PMC-010): the six the rule names are [required] — a pack missing one is not
 * produced. [DOCUMENTS] is every other stored statutory document, handed over beside them.
 */
enum class HandoverPart(val required: Boolean = true) { BOOK, PROTOCOLS, LEDGERS, FUND_BALANCE, CONTRACTS, COMPLIANCE_HISTORY, DOCUMENTS(false) }

/** One file of the pack, as a module hands it over: raw bytes as they are, anything else written as JSON. */
class PackFile(val part: HandoverPart, val name: String, val content: Any?)

/**
 * The port each module hands its part of the pack through (Rule: PM-PMC-010) — the module reads its own records through
 * its own reads; evidence reads no other module's table, and imports none of the modules that depend on it (ADR-003).
 */
fun interface HandoverSource {
    fun files(entranceId: UUID, on: LocalDate, who: Asking): List<PackFile>
}

/** One part's file in the manifest: where it is in the archive and the SHA-256 of its bytes. */
data class ManifestEntry(val part: HandoverPart, val path: String, val sha256: String, val size: Int)

/** A pack as exported — the audit trail's entry: who exported which entrance's pack, of which day, when, and its hashes. */
data class HandoverPackView(
    val id: UUID, val entranceId: UUID, val onDate: LocalDate, val exportedBy: UUID?, val exportedAt: Instant,
    val manifest: List<ManifestEntry>, val contentHash: String, val basisHash: String, val lawVersion: String, val engineVersion: String,
)

/** The archive and what pins it: the manifest is the basis; its hash and the archive's are stored. */
class AssembledPack(val archive: ByteArray, val manifest: List<ManifestEntry>, val basis: String, val basisHash: String, val contentHash: String)

/** The policy refused the exporter → 403 naming the rule. */
class HandoverRefused(val ruleId: String) : RuntimeException("the handover pack is exported by those who read every part of it")

/**
 * Put the parts into one archive (Rule: PM-PMC-010), with `manifest.json` listing each file's hash. Pure: the same
 * files give the same bytes. It takes nothing but the entrance's own records — no invoice, no dispute, no standing of
 * the firm — so nothing commercial can stop it; a required part with no file stops it, as an incomplete pack.
 */
// Rule: PM-PMC-010
fun assemble(entranceId: UUID, on: LocalDate, files: List<PackFile>, json: ObjectMapper): AssembledPack {
    val missing = HandoverPart.entries.filter { it.required && files.none { f -> f.part == it } }
    check(missing.isEmpty()) { "the handover pack is incomplete: no ${missing.joinToString()} (PM-PMC-010)" }
    val entries = files.map { f ->
        val bytes = f.content as? ByteArray ?: json.writeValueAsBytes(f.content)
        "${f.part.name.lowercase()}/${f.name}" to bytes
    }.sortedBy { it.first }
    require(entries.map { it.first }.toSet().size == entries.size) { "two files of the pack share a path" }
    val manifest = entries.map { (path, bytes) -> ManifestEntry(HandoverPart.valueOf(path.substringBefore('/').uppercase()), path, sha256(bytes), bytes.size) }
    val basis = json.writeValueAsString(sortedMapOf("entranceId" to entranceId.toString(), "onDate" to on.toString(), "rule" to "PM-PMC-010", "files" to manifest))
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
        (entries + ("manifest.json" to basis.toByteArray())).forEach { (path, bytes) ->
            zip.putNextEntry(ZipEntry(path).apply { time = FIXED_TIME })
            zip.write(bytes)
            zip.closeEntry()
        }
    }
    val archive = out.toByteArray()
    return AssembledPack(archive, manifest, basis, sha256(basis.toByteArray()), sha256(archive))
}

/** Entries carry one fixed time, so the archive's bytes are those of its files alone. */
private const val FIXED_TIME = 315532800000L   // 1980-01-01, the earliest a zip entry keeps

/**
 * The handover pack of an entrance (Rule: PM-PMC-010): every module's part, read as of today in Sofia, in one archive,
 * stored with its manifest and hashes, and who exported it when — the audit trail of what was handed over. The archive
 * carries names, so it is stored only sealed under the entrance's key (PM-SEC-010); what is downloaded is unsealed. Exported by
 * whoever the policy lets read every part: the book, the entrance's arrears and the fund's parties, its deviations and
 * its mandates — existing lines of the matrix, all of them, never one of evidence's own.
 */
@Service
class HandoverPacks internal constructor(
    private val sources: List<HandoverSource>,
    private val store: HandoverPackStore,
    private val policy: Policy,
    private val json: ObjectMapper,
    private val clock: Clock,
) {
    // Rule: PM-PMC-010
    // Rule: PM-SEC-001
    /** Each module reads its part in its own transaction — a part's own refusal or absence rolls back none of the others — and the pack is one insert. */
    fun export(entranceId: UUID, who: Asking): Pair<HandoverPackView, ByteArray> {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        allowed(entranceId, who, today)
        val pack = assemble(entranceId, today, sources.flatMap { it.files(entranceId, today, who) }, json)
        val id = UUID.randomUUID()
        store.add(id, entranceId, today, who, pack)
        return store.find(entranceId, id)!! to pack.archive
    }

    /** Every pack exported for the entrance, oldest first — the audit trail of what was handed over and when. */
    // Rule: PM-PMC-010
    @Transactional(readOnly = true)
    fun exported(entranceId: UUID, who: Asking): List<HandoverPackView> {
        allowed(entranceId, who, LocalDate.parse(toSofiaDate(clock.instant())))
        return store.of(entranceId)
    }

    private fun allowed(entranceId: UUID, who: Asking, today: LocalDate) {
        PACK_READS.map { policy.decide(who, it, Resource.OfEntrance(entranceId), today) }.firstOrNull { !it.allowed }?.let { throw HandoverRefused(it.ruleId) }
    }

    private companion object {
        val PACK_READS = listOf(Action.READ_BOOK, Action.READ_ENTRANCE_ARREARS, Action.READ_FUND_PARTIES, Action.READ_DEVIATIONS, Action.READ_MANDATES)
    }
}

/** Evidence's own part: its stored documents, every version, as their bytes — the protocols among the protocols. */
@Service
internal class StoredDocumentsHandover(private val store: DocumentStore) : HandoverSource {
    // Rule: PM-PMC-010
    override fun files(entranceId: UUID, on: LocalDate, who: Asking): List<PackFile> = store.allOf(entranceId).flatMap { d ->
        val part = if (d.kind == DocumentKind.PROTOCOL) HandoverPart.PROTOCOLS else HandoverPart.DOCUMENTS
        listOfNotNull(
            store.bytes(d.entranceId, d.contentHash)?.let { PackFile(part, "documents/${d.id}.${d.kind.name.lowercase()}", it) }, PackFile(part, "documents/${d.id}.json", d),
            // Rule: PM-DOC-008 — a signed document goes with the validation report stored with it
            store.reportBytes(entranceId, d.id)?.let { PackFile(part, "documents/${d.id}.signature-report", it) },
        )
    }
}

/** The archive as stored: a ZIP that carries the names its parts carry (PM-SEC-005), sealed whole. */
internal val HANDOVER_ARCHIVE = PersonalField("evidence.handover_pack.archive")

/** Insert-only: a pack is written once (a trigger refuses a change) and read. */
@Repository
internal class HandoverPackStore(private val jdbc: JdbcClient, private val json: ObjectMapper, private val cipher: FieldCipher) {
    // Rule: PM-SEC-010 — the archive is stored sealed, with the hash of the sealed bytes beside it; content_hash stays
    // that of the ZIP downloaded (PM-PMC-010). The manifest and the basis hold paths and hashes, no personal data
    fun add(id: UUID, entranceId: UUID, on: LocalDate, who: Asking, pack: AssembledPack) {
        val sealed = cipher.sealBytes(entranceId, HANDOVER_ARCHIVE, pack.archive)
        jdbc.sql(
            "INSERT INTO evidence.handover_pack (id, entrance_id, on_date, exported_by, login_issuer, login_subject, manifest, basis, basis_hash, " +
                "law_version, engine_version, content_hash, stored_hash, archive_sealed) VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?::json, ?, ?, ?, ?, ?, ?)",
        ).params(
            id, entranceId, java.sql.Date.valueOf(on), who.party, who.login?.issuer, who.login?.subject, json.writeValueAsString(pack.manifest),
            pack.basis, pack.basisHash, CATALOGUE_VERSION, ENGINE_VERSION, pack.contentHash, sha256(sealed), sealed,
        ).update()
    }

    fun find(entranceId: UUID, id: UUID): HandoverPackView? = query("AND id = ?", entranceId, id).firstOrNull()

    fun of(entranceId: UUID): List<HandoverPackView> = query("", entranceId)

    private fun query(and: String, vararg params: Any): List<HandoverPackView> = jdbc.sql(
        "SELECT id, entrance_id, on_date, exported_by, exported_at, manifest::text, content_hash, basis_hash, law_version, engine_version " +
            "FROM evidence.handover_pack WHERE entrance_id = ? $and ORDER BY exported_at, id",
    ).params(*params).query { rs, _ ->
        HandoverPackView(
            rs.getObject("id", UUID::class.java), rs.getObject("entrance_id", UUID::class.java), rs.getDate("on_date").toLocalDate(),
            rs.getObject("exported_by", UUID::class.java), rs.getTimestamp("exported_at").toInstant(),
            json.readValue(rs.getString("manifest"), json.typeFactory.constructCollectionType(List::class.java, ManifestEntry::class.java)),
            rs.getString("content_hash"), rs.getString("basis_hash"), rs.getString("law_version"), rs.getString("engine_version"),
        )
    }.list()
}

@RestController
@RequestMapping("/api/evidence/entrances/{entranceId}/handover-packs")
class HandoverPackController(private val packs: HandoverPacks, private val who: WhoAsks) {
    /** Export the entrance's handover pack in one call: the archive itself, its record named by the X-Handover-Pack-Id header (PM-PMC-010). */
    // Rule: PM-PMC-010
    @PostMapping(produces = ["application/zip"])
    @ResponseStatus(HttpStatus.CREATED)
    fun export(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): ResponseEntity<ByteArray> {
        val (view, archive) = packs.export(entranceId, who.of(signedIn))
        return ResponseEntity.status(HttpStatus.CREATED)
            .header("X-Handover-Pack-Id", view.id.toString())
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"handover-${view.onDate}-${view.id}.zip\"")
            .contentType(MediaType.parseMediaType("application/zip")).body(archive)
    }

    /** Every pack exported for the entrance — who, when, of which day, its manifest and hashes (PM-PMC-010). */
    // Rule: PM-PMC-010
    @GetMapping
    fun exported(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<HandoverPackView> = packs.exported(entranceId, who.of(signedIn))

    @ExceptionHandler(HandoverRefused::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onRefused(e: HandoverRefused): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId)
}

/**
 * The handover packs archived in plaintext before archives were sealed (PM-SEC-010, PM-PMC-010), sealed in place by the
 * same command: under the pack's entrance key, opened again and checked against the hash of the ZIP handed over, and the
 * plaintext emptied in the one update the table's trigger lets through. Recorded by pack id (PM-SEC-004). A second run
 * finds no row.
 */
@Component
class LegacyPacksToSeal internal constructor(private val jdbc: JdbcClient, private val cipher: FieldCipher, private val audit: PlaintextPurgeLog) : PlaintextToSeal {
    override val what = "evidence.handover_pack (archive)"

    // Rule: PM-SEC-010
    // Rule: PM-SEC-004
    @Transactional
    override fun sealExisting(): Int {
        val plain = jdbc.sql("SELECT id, entrance_id, archive, content_hash FROM evidence.handover_pack WHERE archive IS NOT NULL ORDER BY id FOR UPDATE")
            .query { rs, _ -> Triple(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getBytes(3) to rs.getString(4)) }.list()
        val run = audit.run()
        plain.forEach { (id, entranceId, archived) ->
            val (archive, hash) = archived
            check(sha256(archive) == hash) { "the archive of pack $id is not the one its hash names; nothing is sealed" }
            val sealed = cipher.sealBytes(entranceId, HANDOVER_ARCHIVE, archive)
            check(cipher.openBytes(entranceId, HANDOVER_ARCHIVE, sealed).contentEquals(archive)) { "the archive of pack $id does not open to what was sealed; nothing is emptied" }
            val updated = jdbc.sql("UPDATE evidence.handover_pack SET archive = NULL, archive_sealed = ?, stored_hash = ? WHERE id = ? AND entrance_id = ?")
                .params(sealed, sha256(sealed), id, entranceId).update()
            check(updated == 1) { "pack $id was not sealed: the table let no change through; nothing is sealed" }
            audit.record(run, entranceId, "evidence.handover_pack", id, hash, listOf("archive"))
        }
        if (plain.isNotEmpty()) log.warn("evidence: {} handover pack(s) sealed in place, plaintext emptied (PM-SEC-010, PM-SEC-004): {}", plain.size, plain.map { it.first })
        return plain.size
    }

    private companion object {
        val log = org.slf4j.LoggerFactory.getLogger(LegacyPacksToSeal::class.java)
    }
}

private fun sha256(bytes: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
