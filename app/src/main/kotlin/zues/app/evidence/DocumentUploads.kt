package zues.app.evidence

import org.springframework.beans.factory.annotation.Value
import org.springframework.http.ContentDisposition
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.app.policy.WhoIsAsking
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** A file as uploaded, with what its kind wants: where its paper is (PM-DOC-007), when it was captured (PM-DOC-009). */
class Upload(
    val kind: String?, val entityRef: String?, val mediaType: String, val content: ByteArray,
    val capturedAt: Instant? = null, val paperLocation: String? = null, val paperCustodian: String? = null, val supersedes: UUID? = null,
    val breach: BreachUpload? = null, val signature: SignatureUpload? = null,
)

/** The signature validation report sent with a signed document (PM-DOC-008): the file and its three facts, all or none. */
class SignatureUpload(val validator: String?, val validatedAt: Instant?, val result: String?, val mediaType: String, val content: ByteArray?)

/** The breach of a constative protocol as sent: a JSON part of the body, so who and what never stand in a URL. */
data class BreachUpload(val partyId: UUID? = null, val description: String? = null, val occurredAt: Instant? = null, val location: String? = null)

/** The policy refused → 403 naming the rule. */
class DocumentRefused(val ruleId: String) : RuntimeException("refused by $ruleId")

/** Larger than the deployment's upload limit → 413. */
class DocumentTooLarge(maxBytes: Long) : RuntimeException("a document is uploaded in at most $maxBytes bytes")

/**
 * Documents over HTTP (EVD-01): uploaded, listed and read back as stored. Who may is the matrix's, through lines it
 * already has (none of evidence's own): the manager and the board store any kind — as they record work orders — and
 * read every document of the entrance, as do those who read its work orders (the controller too); an owner or user
 * stores only a photograph of a defect — as they report one — and reads only what they uploaded themselves, as they
 * read only their own reports (Rule: PM-MNT-014). A signatory of a constative protocol also reads that protocol's
 * text, and no other document (Rule: PM-DOC-003). The size and the media types accepted are the deployment's product
 * settings, not law. Serves BOTH modes.
 */
@Service
class DocumentUploads internal constructor(
    private val documents: Documents,
    private val store: DocumentStore,
    private val policy: Policy,
    private val protocols: ConstativeProtocols,
    private val clock: Clock,
    @Value("\${domuvai.evidence.upload.max-bytes}") private val maxBytes: Long,
    @Value("\${domuvai.evidence.upload.media-types}") private val mediaTypes: Set<String>,
) {

    // Rule: PM-DOC-001
    // Rule: PM-DOC-002
    // Rule: PM-DOC-004
    // Rule: PM-DOC-007
    // Rule: PM-DOC-008
    // Rule: PM-DOC-009
    // Rule: PM-MNT-011
    // Rule: PM-MNT-014
    fun upload(who: Asking, entranceId: UUID, u: Upload): StoredDocument {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        val entrance = "entrance:$entranceId"
        if (!allowed(who, Action.RECORD_WORK_ORDER, entranceId, today)) {
            if (u.kind != DocumentKind.DEFECT_PHOTO.name) throw DocumentRefused(Action.RECORD_WORK_ORDER.governedBy)
            if (!allowed(who, Action.REPORT_DEFECT, entranceId, today)) throw DocumentRefused(Action.REPORT_DEFECT.governedBy)
            require(u.entityRef == null || u.entityRef == entrance) { "a resident's defect photo belongs to the entrance, $entrance, until a report cites it (PM-MNT-014)" }
            require(u.supersedes == null) { "a resident's photo is not replaced: another photo is a document of its own (PM-DOC-001)" }
            require(u.signature == null) { "a resident's defect photo carries no signature validation report (PM-DOC-008)" }
        }
        val author = who.party ?: throw DocumentRefused(Action.RECORD_WORK_ORDER.governedBy)
        if (u.content.size > maxBytes || (u.signature?.content?.size ?: 0) > maxBytes) throw DocumentTooLarge(maxBytes)
        require(u.mediaType in mediaTypes) { "a document is uploaded as one of ${mediaTypes.joinToString()} — not ${u.mediaType}" }
        val paper = if (u.paperLocation != null || u.paperCustodian != null) PaperOriginal(u.paperLocation.orEmpty(), u.paperCustodian.orEmpty()) else null
        // Rule: PM-DOC-004 — the person, the breach, the time and date, the place: all of them or nothing is stored
        val breach = u.breach?.let { b ->
            require(u.kind == DocumentKind.CONSTATIVE_PROTOCOL.name) { "a breach is recorded on a constative protocol (PM-DOC-004)" }
            val complete = "a constative protocol records the person, the breach, its time and date, and the place (PM-DOC-004)"
            BreachRecord(
                requireNotNull(b.partyId) { complete }, b.description.orEmpty(), requireNotNull(b.occurredAt) { complete }, b.location.orEmpty(),
            )
        }
        // Rule: PM-DOC-008 — the report file, the validator, the time and the result: all of them or nothing is stored
        val report = u.signature?.let { s ->
            val complete = "a signature validation report is sent as its file with the validator, the time of validation and the result (PM-DOC-008)"
            SignatureReport(
                requireNotNull(s.validator) { complete }, requireNotNull(s.validatedAt) { complete }, requireNotNull(s.result) { complete },
                s.mediaType, requireNotNull(s.content) { complete },
            )
        }
        return documents.store(
            StoreDocument(
                entranceId, u.entityRef ?: entrance, u.kind, u.mediaType, u.content, author, paper, u.supersedes,
                photoMetadata = u.capturedAt?.let { PhotoMetadata(it, null) },
                breach = breach,
                signatureReport = report,
            ),
        )
    }

    /** The entrance's documents the caller may read, every version, oldest first — metadata, never bytes. */
    // Rule: PM-DOC-001
    // Rule: PM-MNT-014
    @Transactional(readOnly = true)
    fun list(who: Asking, entranceId: UUID, entityRef: String?, kind: String?): List<StoredDocument> {
        val kindOf = kind?.let { k -> DocumentKind.entries.firstOrNull { it.name == k } ?: throw IllegalArgumentException("no document kind \"$k\" (PM-DOC-002)") }
        val mine = readsOnlyOwn(who, entranceId)
        return store.allOf(entranceId).filter {
            (entityRef == null || it.entityRef == entityRef) && (kindOf == null || it.kind == kindOf) && (!mine || it.authorPartyId == who.party)
        }
    }

    /** A document's bytes exactly as stored — the original a court sees, never a re-encoded copy (Rule: PM-DOC-009). */
    // Rule: PM-DOC-009
    // Rule: PM-MNT-014
    // Rule: PM-DOC-003
    @Transactional(readOnly = true)
    fun content(who: Asking, entranceId: UUID, documentId: UUID): Pair<StoredDocument, ByteArray> {
        val mine = readsOnlyOwn(who, entranceId)
        val document = store.find(entranceId, documentId)
            ?.takeIf { !mine || it.authorPartyId == who.party || protocols.asSignatory(who, entranceId, documentId) != null }
            ?: throw NoSuchElementException("no document $documentId in entrance $entranceId")
        return document to checkNotNull(store.bytes(entranceId, document.contentHash)) { "the bytes of document $documentId are missing" }
    }

    /** The validation report as stored at upload, to whoever reads the document itself. */
    // Rule: PM-DOC-008
    @Transactional(readOnly = true)
    fun signatureReport(who: Asking, entranceId: UUID, documentId: UUID): Pair<SignatureEvidence, ByteArray> {
        val mine = readsOnlyOwn(who, entranceId)
        val report = store.find(entranceId, documentId)?.takeIf { !mine || it.authorPartyId == who.party }?.signatureReport
            ?: throw NoSuchElementException("no signature validation report of document $documentId in entrance $entranceId")
        return report to checkNotNull(store.reportBytes(entranceId, documentId)) { "the report of document $documentId is missing" }
    }

    /** False for whoever reads every document of the entrance, true for one who reads only their own; refused otherwise. */
    private fun readsOnlyOwn(who: Asking, entranceId: UUID): Boolean {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        return when {
            allowed(who, Action.READ_WORK_ORDERS, entranceId, today) -> false
            allowed(who, Action.READ_OWN_DEFECTS, entranceId, today) && who.party != null -> true
            else -> throw DocumentRefused(Action.READ_WORK_ORDERS.governedBy)
        }
    }

    private fun allowed(who: Asking, action: Action, entranceId: UUID, today: LocalDate) =
        policy.decide(who, action, Resource.OfEntrance(entranceId), today).allowed
}

/** Who is asking is the request's token, never a parameter. */
@RestController
@RequestMapping("/api/evidence/entrances/{entranceId}/documents")
class DocumentController(private val uploads: DocumentUploads, private val who: WhoIsAsking) {

    // Rule: PM-DOC-001
    // Rule: PM-DOC-002
    // Rule: PM-DOC-004
    // Rule: PM-DOC-007
    // Rule: PM-DOC-008
    // Rule: PM-DOC-009
    // Rule: PM-MNT-011
    // Rule: PM-MNT-014
    @PostMapping(consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    @ResponseStatus(HttpStatus.CREATED)
    fun upload(
        @PathVariable entranceId: UUID,
        @RequestPart("file") file: MultipartFile,
        @RequestParam(required = false) kind: String?,
        @RequestParam(required = false) entityRef: String?,
        @RequestParam(required = false) capturedAt: Instant?,
        @RequestParam(required = false) paperLocation: String?,
        @RequestParam(required = false) paperCustodian: String?,
        @RequestParam(required = false) supersedes: UUID?,
        @RequestPart("breach", required = false) breach: BreachUpload?,
        @RequestPart("signatureReport", required = false) signatureReport: MultipartFile?,
        @RequestParam(required = false) signatureValidator: String?,
        @RequestParam(required = false) signatureValidatedAt: Instant?,
        @RequestParam(required = false) signatureResult: String?,
        signedIn: JwtAuthenticationToken?,
    ): StoredDocument {
        val signature = if (listOf(signatureReport, signatureValidator, signatureValidatedAt, signatureResult).all { it == null }) null else {
            SignatureUpload(signatureValidator, signatureValidatedAt, signatureResult, mediaTypeOf(signatureReport), signatureReport?.bytes)
        }
        return uploads.upload(
            who.of(signedIn), entranceId,
            Upload(kind, entityRef, mediaTypeOf(file), file.bytes, capturedAt, paperLocation, paperCustodian, supersedes, breach, signature),
        )
    }

    // Rule: PM-DOC-001
    // Rule: PM-MNT-014
    @GetMapping
    fun list(
        @PathVariable entranceId: UUID,
        @RequestParam(required = false) entityRef: String?,
        @RequestParam(required = false) kind: String?,
        signedIn: JwtAuthenticationToken?,
    ): List<StoredDocument> = uploads.list(who.of(signedIn), entranceId, entityRef, kind)

    // Rule: PM-DOC-009
    // Rule: PM-MNT-014
    @GetMapping("/{documentId}/content", produces = [MediaType.ALL_VALUE])
    fun content(@PathVariable entranceId: UUID, @PathVariable documentId: UUID, signedIn: JwtAuthenticationToken?): ResponseEntity<ByteArray> {
        val (document, bytes) = uploads.content(who.of(signedIn), entranceId, documentId)
        return attachment(document.mediaType, "${document.id}", document.contentHash, bytes)
    }

    // Rule: PM-DOC-008
    @GetMapping("/{documentId}/signature-report", produces = [MediaType.ALL_VALUE])
    fun signatureReport(@PathVariable entranceId: UUID, @PathVariable documentId: UUID, signedIn: JwtAuthenticationToken?): ResponseEntity<ByteArray> {
        val (report, bytes) = uploads.signatureReport(who.of(signedIn), entranceId, documentId)
        return attachment(report.mediaType, "$documentId-signature-report", report.contentHash, bytes)
    }

    private fun mediaTypeOf(file: MultipartFile?) = file?.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()

    private fun attachment(mediaType: String, filename: String, hash: String, bytes: ByteArray): ResponseEntity<ByteArray> =
        ResponseEntity.ok()
            .contentType(MediaType.parseMediaType(mediaType))
            .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(filename).build().toString())
            .header("X-Content-Type-Options", "nosniff")
            .eTag("\"$hash\"")
            .body(bytes)

    @ExceptionHandler(DocumentRefused::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onRefused(e: DocumentRefused): Map<String, String> = mapOf(
        "error" to "stored and read by the entrance's manager and board (read by its controller too); an owner or user stores a defect photo and reads their own",
        "rule" to e.ruleId,
    )

    @ExceptionHandler(DocumentTooLarge::class)
    @ResponseStatus(HttpStatus.PAYLOAD_TOO_LARGE)
    fun onTooLarge(e: DocumentTooLarge): Map<String, String> = mapOf("error" to e.message.orEmpty())

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    @ExceptionHandler(IllegalStateException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: IllegalStateException): Map<String, String> = mapOf("error" to (e.message ?: "conflict"))

    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}
