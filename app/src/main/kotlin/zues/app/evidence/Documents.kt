package zues.app.evidence

import org.springframework.context.ApplicationEventPublisher
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.PlaintextToSeal
import org.springframework.transaction.annotation.Transactional
import java.security.MessageDigest
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Clock
import java.time.temporal.ChronoUnit
import java.util.HexFormat
import java.util.UUID

/**
 * The evidence module's published API: other modules store a statutory document here and read it back. Nothing is
 * ever changed: a re-upload is a new version beside the old one (Rule: PM-DOC-001). Who may store or read is the
 * policy's to say once documents are reached over HTTP; inside the application, the calling module has decided.
 */
@Service
class Documents internal constructor(
    private val store: DocumentStore,
    private val events: ApplicationEventPublisher,
    private val clock: Clock,
) {

    // Rule: PM-DOC-001
    // Rule: PM-DOC-002
    // Rule: PM-DOC-007
    // Rule: PM-DOC-008
    @Transactional
    fun store(request: StoreDocument): StoredDocument {
        val kind = admit(request)
        val id = UUID.randomUUID()
        val (key, versionNo) = request.supersedes?.let { previousId ->
            // the version replaced is locked, so two re-uploads of it are taken one after the other
            val previous = store.lock(request.entranceId, previousId)
                ?: throw NoSuchElementException("no document $previousId in entrance ${request.entranceId}")
            require(previous.entityRef == request.entityRef && previous.kind == kind) {
                "a new version is of the same document: ${previous.kind} of ${previous.entityRef} (PM-DOC-001)"
            }
            check(!store.isSuperseded(previousId)) { "document $previousId has a newer version already: a re-upload replaces the latest (PM-DOC-001)" }
            previous.documentKey to previous.versionNo + 1
        } ?: (id to 1)
        val hash = sha256(request.content)
        val document = StoredDocument(
            id, request.entranceId, request.entityRef, kind, hash, request.mediaType, request.authorPartyId, clock.instant().truncatedTo(ChronoUnit.MICROS),          // as the column keeps it
            key, versionNo, request.supersedes, request.paperOriginal,
            request.retentionUntil,
            request.signatureReport?.let { SignatureEvidence(it.validator, it.validatedAt.truncatedTo(ChronoUnit.MICROS), it.result, it.mediaType, sha256(it.content)) },
            request.photoMetadata, request.breach,
        )
        try {
            // Rule: PM-PMC-007 — the document first, then its bytes, sealed in the document's own entrance (PM-SEC-010);
            // that the document names bytes its entrance holds is checked at commit (document_names_its_bytes)
            store.add(document, request.signatureReport?.content)
            store.keepBytes(request.entranceId, hash, request.content)
            // Rule: PM-DOC-009 — for photos with a display copy, store that too (caller must have computed it)
            request.photoMetadata?.displayCopyHash?.let { displayHash ->
                // The display copy bytes must be provided separately; this slice stores the schema only
                // A later slice will add a displayCopyContent parameter when photo capture is implemented
            }
        } catch (e: DataIntegrityViolationException) {
            if (e.mostSpecificCause.message.orEmpty().contains("foreign key")) throw IllegalArgumentException("the entrance, the author or the person named is not registered", e)
            throw e
        }
        events.publishEvent(DocumentStored(document.entranceId, document.id, kind.name, hash, document.storedAt, document.retentionUntil))
        return document
    }

    @Transactional(readOnly = true)
    fun find(entranceId: UUID, documentId: UUID): StoredDocument? = store.find(entranceId, documentId)

    /** Every version of the document [documentId] is a version of, first to latest. Empty when the entrance has no such document. */
    @Transactional(readOnly = true)
    fun versions(entranceId: UUID, documentId: UUID): List<StoredDocument> =
        store.find(entranceId, documentId)?.let { store.versions(entranceId, it.documentKey) } ?: emptyList()

    /** The bytes as stored — never a re-encoded copy. Null when the entrance has no such document. */
    @Transactional(readOnly = true)
    fun content(entranceId: UUID, documentId: UUID): ByteArray? =
        store.find(entranceId, documentId)?.let { store.bytes(entranceId, it.contentHash) }

    /** The signature validation report as uploaded with the document — never a fresh validation. Null when it has none. */
    // Rule: PM-DOC-008
    @Transactional(readOnly = true)
    fun signatureReport(entranceId: UUID, documentId: UUID): ByteArray? = store.reportBytes(entranceId, documentId)

    // Rule: PM-DOC-005
    /**
     * Mark a document for deletion at [retentionUntil]: it is kept at least until then, whatever its kind's period. The
     * deletion is the [RetentionPass]'s, which marks a document when its period first applies, and which writes the
     * deletion log before it removes the row. Setting retention_until = null clears the mark.
     */
    @Transactional
    fun markForDeletion(entranceId: UUID, documentId: UUID, retentionUntil: java.time.LocalDate?) {
        store.setRetention(entranceId, documentId, retentionUntil)
    }

    // Rule: PM-DOC-006
    /** Every document of [matterEntityRef] in [entranceId], every version, oldest first — what [CaseFiles] bundles. */
    @Transactional(readOnly = true)
    fun exportCaseFile(entranceId: UUID, matterEntityRef: String): List<StoredDocument> =
        store.documentsForEntity(entranceId, matterEntityRef)
}

/** The signature validation report as uploaded (PM-DOC-008): an uploaded file that names a signer. */
internal val SIGNATURE_REPORT = PersonalField("evidence.document.signature_report")

/** An uploaded file (PM-DOC-001): it may carry anyone's personal data, so it is stored only sealed (ADR-017 §2.3). */
internal val UPLOADED_FILE = PersonalField("evidence.sealed_blob.bytes")

/** Who keeps a paper original (PM-DOC-007) — a person's name — and what a recorded breach was (PM-DOC-004). */
internal val PAPER_CUSTODIAN = PersonalField("evidence.document.paper_custodian")
internal val BREACH_DESCRIPTION = PersonalField("evidence.document.breach_description")

/** This module's own tables, written once and read. What a document must satisfy is [admit]'s and [Documents]'. */
@Repository
internal class DocumentStore(private val jdbc: JdbcClient, private val cipher: FieldCipher) {

    /**
     * The bytes, once per file per entrance, sealed under that entrance's key: a file its entrance stores twice is one
     * row; the same file in two entrances is two, so each entrance's key reaches only its own copy. Returns whether a
     * row was written.
     */
    // Rule: PM-SEC-010
    // Rule: PM-DOC-001
    fun keepBytes(entranceId: UUID, hash: String, bytes: ByteArray): Boolean {
        lockFile(entranceId, hash)
        if (sealedBytes(entranceId, hash) != null) return false
        val sealed = cipher.sealBytes(entranceId, UPLOADED_FILE, bytes)
        return jdbc.sql(
            "INSERT INTO evidence.sealed_blob (entrance_id, content_hash, bytes_sealed, stored_hash) VALUES (?, ?, ?, ?) " +
                "ON CONFLICT (entrance_id, content_hash) DO NOTHING",
        ).params(entranceId, hash, sealed, sha256(sealed)).update() == 1
    }

    /**
     * Writers of a file's rows take their turn, until their transaction ends (Rule: PM-DOC-001): an upload that finds the
     * entrance's copy and the retention delete of that copy, which would otherwise both commit and leave a document
     * with no bytes; the seal command too. [hash] alone for the plaintext row, which no one entrance holds. Always the
     * entrance's first, then the hash's.
     */
    fun lockFile(entranceId: UUID?, hash: String) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))").param("evidence.file:${entranceId ?: "*"}:$hash").query { _, _ -> 1 }.list()
    }

    private fun sealedBytes(entranceId: UUID, hash: String): ByteArray? =
        jdbc.sql("SELECT bytes_sealed, stored_hash FROM evidence.sealed_blob WHERE entrance_id = ? AND content_hash = ?").params(entranceId, hash)
            .query { rs, _ ->
                rs.getBytes("bytes_sealed").also { check(sha256(it) == rs.getString("stored_hash")) { "the sealed bytes of $hash are not the bytes stored" } }
            }.optional().orElse(null)

    /**
     * The file as uploaded: the entrance's sealed copy, opened and checked against the hash the document names
     * (PM-DOC-001); else the plaintext row written before files were sealed, which the database checks of its bytes.
     */
    // Rule: PM-SEC-010
    // Rule: PM-DOC-001
    fun bytes(entranceId: UUID, hash: String): ByteArray? =
        sealedBytes(entranceId, hash)?.let { sealed ->
            cipher.openBytes(entranceId, UPLOADED_FILE, sealed).also { check(sha256(it) == hash) { "the file opened is not the file $hash names" } }
        } ?: legacyBytes(hash)

    /** A plaintext file kept from before sealing (V202612272336), or null; seen only through a document that names it. */
    fun legacyBytes(hash: String): ByteArray? =
        jdbc.sql("SELECT bytes FROM evidence.blob WHERE content_hash = ?").param(hash).query { rs, _ -> rs.getBytes("bytes") }.optional().orElse(null)

    /** Every file a document of an entrance names that is kept only in plaintext, with no sealed copy in that entrance. */
    fun legacyToSeal(): List<Pair<UUID, String>> = jdbc.sql(
        "SELECT DISTINCT d.entrance_id, b.content_hash FROM evidence.document d " +
            "JOIN evidence.blob b ON (b.content_hash = d.content_hash OR b.content_hash = d.display_copy_hash) AND d.legacy_plaintext " +
            "WHERE NOT EXISTS (SELECT 1 FROM evidence.sealed_blob s WHERE s.entrance_id = d.entrance_id AND s.content_hash = b.content_hash) " +
            "ORDER BY 1, 2",
    ).query { rs, _ -> rs.getObject(1, UUID::class.java) to rs.getString(2) }.list()

    // Rule: PM-SEC-010 — the report names who signed, the custodian is a person, the breach is what a person did: each
    // stored only sealed, under the document's entrance
    fun add(d: StoredDocument, report: ByteArray?) {
        val sealed = report?.let { cipher.sealBytes(d.entranceId, SIGNATURE_REPORT, it) }
        val custodian = d.paperOriginal?.let { cipher.seal(d.entranceId, PAPER_CUSTODIAN, it.custodian) }
        val breach = d.breach?.let { cipher.seal(d.entranceId, BREACH_DESCRIPTION, it.description) }
        jdbc.sql(
            "INSERT INTO evidence.document (id, entrance_id, entity_ref, kind, content_hash, media_type, author_party_id, stored_at, " +
                "document_key, version_no, supersedes, paper_location, paper_custodian_sealed, retention_until, " +
                "captured_at, display_copy_hash, breach_party_id, breach_description_sealed, breach_occurred_at, breach_location, " +
                "signature_report_media_type, signature_report_sealed, signature_report_hash, signature_validator, signature_validated_at, signature_result) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ).params(
            d.id, d.entranceId, d.entityRef, d.kind.name, d.contentHash, d.mediaType, d.authorPartyId, Timestamp.from(d.storedAt),
            d.documentKey, d.versionNo, d.supersedes, d.paperOriginal?.location, custodian,
            d.retentionUntil?.let { java.sql.Date.valueOf(it) },
            d.photoMetadata?.capturedAt?.let { Timestamp.from(it) }, d.photoMetadata?.displayCopyHash,
            d.breach?.partyId, breach, d.breach?.occurredAt?.let { Timestamp.from(it) }, d.breach?.location,
            d.signatureReport?.mediaType, sealed, d.signatureReport?.contentHash, d.signatureReport?.validator,
            d.signatureReport?.validatedAt?.let { Timestamp.from(it) }, d.signatureReport?.result,
        ).update()
    }

    fun find(entranceId: UUID, id: UUID): StoredDocument? =
        jdbc.sql("SELECT $COLUMNS FROM evidence.document WHERE id = ? AND entrance_id = ?").params(id, entranceId).query { rs, _ -> row(rs) }.optional().orElse(null)

    fun lock(entranceId: UUID, id: UUID): StoredDocument? =
        jdbc.sql("SELECT $COLUMNS FROM evidence.document WHERE id = ? AND entrance_id = ? FOR UPDATE").params(id, entranceId).query { rs, _ -> row(rs) }.optional().orElse(null)

    fun isSuperseded(id: UUID): Boolean =
        jdbc.sql("SELECT count(*) FROM evidence.document WHERE supersedes = ?").param(id).query(Long::class.java).single() > 0

    fun versions(entranceId: UUID, documentKey: UUID): List<StoredDocument> =
        jdbc.sql("SELECT $COLUMNS FROM evidence.document WHERE document_key = ? AND entrance_id = ? ORDER BY version_no").params(documentKey, entranceId).query { rs, _ -> row(rs) }.list()

    /**
     * The report as issued: opened where sealed, and checked against its stored hash — the check the database made of
     * the plaintext column. A row written before reports were sealed is read as it is.
     */
    // Rule: PM-SEC-010
    // Rule: PM-DOC-008
    fun reportBytes(entranceId: UUID, id: UUID): ByteArray? =
        jdbc.sql(
            "SELECT signature_report, signature_report_sealed, signature_report_hash FROM evidence.document " +
                "WHERE id = ? AND entrance_id = ? AND signature_report_hash IS NOT NULL",
        ).params(id, entranceId).query { rs, _ ->
            rs.getBytes("signature_report") ?: cipher.openBytes(entranceId, SIGNATURE_REPORT, rs.getBytes("signature_report_sealed"))
                .also { check(sha256(it) == rs.getString("signature_report_hash")) { "the report of document $id is not the report stored" } }
        }.optional().orElse(null)

    fun setRetention(entranceId: UUID, id: UUID, retentionUntil: java.time.LocalDate?) {
        jdbc.sql("UPDATE evidence.document SET retention_until = ? WHERE id = ? AND entrance_id = ?")
            .params(retentionUntil?.let { java.sql.Date.valueOf(it) }, id, entranceId)
            .update()
    }

    fun documentsForEntity(entranceId: UUID, entityRef: String): List<StoredDocument> =
        jdbc.sql("SELECT $COLUMNS FROM evidence.document WHERE entrance_id = ? AND entity_ref = ? ORDER BY stored_at, id")
            .params(entranceId, entityRef)
            .query { rs, _ -> row(rs) }
            .list()

    /** Every document of the entrance, every version, oldest first — for the handover pack (PM-PMC-010). */
    fun allOf(entranceId: UUID): List<StoredDocument> =
        jdbc.sql("SELECT $COLUMNS FROM evidence.document WHERE entrance_id = ? ORDER BY stored_at, id").param(entranceId).query { rs, _ -> row(rs) }.list()

    private fun row(rs: ResultSet) = StoredDocument(
        rs.getObject("id", UUID::class.java), rs.getObject("entrance_id", UUID::class.java), rs.getString("entity_ref"),
        DocumentKind.valueOf(rs.getString("kind")), rs.getString("content_hash"), rs.getString("media_type"),
        rs.getObject("author_party_id", UUID::class.java), rs.getTimestamp("stored_at").toInstant(),
        rs.getObject("document_key", UUID::class.java), rs.getInt("version_no"), rs.getObject("supersedes", UUID::class.java),
        rs.getString("paper_location")?.let { PaperOriginal(it, opened(rs, "paper_custodian", PAPER_CUSTODIAN)) },
        rs.getDate("retention_until")?.toLocalDate(),
        rs.getString("signature_report_hash")?.let { hash ->
            SignatureEvidence(
                rs.getString("signature_validator"), rs.getTimestamp("signature_validated_at").toInstant(), rs.getString("signature_result"),
                rs.getString("signature_report_media_type"), hash,
            )
        },
        rs.getTimestamp("captured_at")?.toInstant()?.let { capturedAt ->
            PhotoMetadata(capturedAt, rs.getString("display_copy_hash"))
        },
        rs.getObject("breach_party_id", UUID::class.java)?.let { partyId ->
            BreachRecord(
                partyId,
                opened(rs, "breach_description", BREACH_DESCRIPTION),
                rs.getTimestamp("breach_occurred_at").toInstant(),
                rs.getString("breach_location"),
            )
        },
    )

    /** The value as written: opened where sealed; a row written before sealing is read as it is. */
    private fun opened(rs: ResultSet, column: String, field: PersonalField): String =
        rs.getString(column) ?: cipher.open(rs.getObject("entrance_id", UUID::class.java), field, rs.getBytes("${column}_sealed"))

    private companion object {
        const val COLUMNS = "id, entrance_id, entity_ref, kind, content_hash, media_type, author_party_id, stored_at, " +
            "document_key, version_no, supersedes, paper_location, paper_custodian, paper_custodian_sealed, retention_until, " +
            "captured_at, display_copy_hash, breach_party_id, breach_description, breach_description_sealed, breach_occurred_at, breach_location, " +
            "signature_report_media_type, signature_report_hash, signature_validator, signature_validated_at, signature_result"
    }
}

/**
 * The files kept in plaintext before uploads were sealed (PM-SEC-010, ADR-017 §2.3), copied sealed by the one-off
 * `DOMUVAI_SEAL_EXISTING=1` command: one copy for each entrance a document of which names the file, under that
 * entrance's key, opened again to prove it. A second run finds none to copy. A file an upload sealed meanwhile, or the
 * retention pass deleted meanwhile, is skipped and counted, not a failure of the run. The plaintext row stays: it is
 * evidence (PM-DOC-001), and the retention delete (PM-DOC-005) removes it once no document names it, as before.
 */
@Component
class LegacyFilesToSeal internal constructor(private val store: DocumentStore) : PlaintextToSeal {
    override val what = "evidence.blob (bytes), copied sealed into evidence.sealed_blob per entrance"

    // Rule: PM-SEC-010
    @Transactional
    override fun sealExisting(): Int {
        var skipped = 0
        val sealed = store.legacyToSeal().count { (entranceId, hash) ->
            store.lockFile(entranceId, hash)
            store.lockFile(null, hash)
            val bytes = store.legacyBytes(hash)
            // gone (its documents' retention ended) or sealed by an upload meanwhile: nothing left to do for it
            if (bytes == null || !store.keepBytes(entranceId, hash, bytes)) { skipped++; return@count false }
            check(store.bytes(entranceId, hash).contentEquals(bytes)) { "file $hash, sealed for entrance $entranceId, does not open to what was sealed; nothing is sealed" }
            true
        }
        if (skipped > 0) log.warn("cipher: {} file(s) already sealed or deleted meanwhile, skipped (PM-SEC-010)", skipped)
        return sealed
    }

    private companion object {
        val log = org.slf4j.LoggerFactory.getLogger(LegacyFilesToSeal::class.java)
    }
}

private fun sha256(bytes: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
