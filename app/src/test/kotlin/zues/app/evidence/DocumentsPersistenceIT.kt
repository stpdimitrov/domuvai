package zues.app.evidence

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataAccessException
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import java.util.UUID
import zues.app.EntranceScope
import zues.app.FieldCipher
import zues.app.SharedPostgres

/**
 * Documents against real PostgreSQL: what is stored reads back byte for byte, a re-upload is a version beside the
 * old one, and the tables themselves refuse to change, remove or mistype what they hold. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class DocumentsPersistenceIT {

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

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var json: ObjectMapper
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var documents: Documents
    @Autowired lateinit var cipher: FieldCipher
    @Autowired internal lateinit var store: DocumentStore
    @Autowired lateinit var legacy: LegacyFilesToSeal
    @Autowired lateinit var transactions: org.springframework.transaction.support.TransactionTemplate

    private fun created(path: String, body: String, field: String) = UUID.fromString(
        json.readTree(
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated).andReturn().response.contentAsString,
        ).get(field).asText(),
    )

    private fun entrance() = created("/api/registry/entrances", """{"address":"ул. Раковски 1","label":"А","managementForm":"GA"}""", "entranceId")
    private fun party(entranceId: UUID) = created("/api/registry/parties", """{"entranceId":"$entranceId","fullName":"Мария Иванова"}""", "partyId")

    private val paper = PaperOriginal("архивът в стаята на УС", "председателят на УС")

    private fun protocol(entranceId: UUID, author: UUID, entity: String, bytes: ByteArray, supersedes: UUID? = null) =
        documents.store(StoreDocument(entranceId, entity, "PROTOCOL", "application/pdf", bytes, author, paper, supersedes))

    @Test
    fun `PM-DOC-001 a document is stored with its content hash, author, time and entity, and reads back byte for byte`() {
        val entranceId = entrance()
        val author = party(entranceId)
        val entity = "assembly:${UUID.randomUUID()}"
        val bytes = "протокол от общото събрание".toByteArray()

        val stored = protocol(entranceId, author, entity, bytes)

        val read = documents.find(entranceId, stored.id)!!
        assertThat(read).isEqualTo(stored)
        assertThat(read.entityRef).isEqualTo(entity)
        assertThat(read.authorPartyId).isEqualTo(author)
        assertThat(read.contentHash).isEqualTo(jdbc.queryForObject("SELECT encode(sha256(?), 'hex')", String::class.java, bytes))
        assertThat(read.paperOriginal).isEqualTo(paper)
        assertThat(documents.content(entranceId, stored.id)).isEqualTo(bytes)
        // another entrance does not have it
        assertThat(documents.find(entrance(), stored.id)).isNull()
        assertThat(documents.content(entrance(), stored.id)).isNull()
    }

    @Test
    fun `PM-DOC-001 re-upload creates a new version - nothing is overwritten`() {
        val entranceId = entrance()
        val author = party(entranceId)
        val entity = "assembly:${UUID.randomUUID()}"
        val first = protocol(entranceId, author, entity, "първи".toByteArray())

        val second = protocol(entranceId, author, entity, "втори".toByteArray(), supersedes = first.id)

        assertThat(second.id).isNotEqualTo(first.id)
        assertThat(second.versionNo).isEqualTo(2)
        assertThat(second.documentKey).isEqualTo(first.id)
        assertThat(documents.find(entranceId, first.id)).isEqualTo(first)
        assertThat(documents.content(entranceId, first.id)).isEqualTo("първи".toByteArray())
        assertThat(documents.content(entranceId, second.id)).isEqualTo("втори".toByteArray())
        assertThat(documents.versions(entranceId, first.id).map { it.id }).containsExactly(first.id, second.id)
        assertThat(documents.versions(entranceId, second.id).map { it.id }).containsExactly(first.id, second.id)

        // the same bytes again: a version of their own, the bytes kept once
        val third = protocol(entranceId, author, entity, "първи".toByteArray(), supersedes = second.id)
        assertThat(third.contentHash).isEqualTo(first.contentHash)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM evidence.sealed_blob WHERE entrance_id = ? AND content_hash = ?", Int::class.java, entranceId, first.contentHash)).isEqualTo(1)

        // versions form a line: a version already replaced is not replaced again, nor by another document's
        assertThatThrownBy { protocol(entranceId, author, entity, "четвърти".toByteArray(), supersedes = first.id) }
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("PM-DOC-001")
        assertThatThrownBy { protocol(entranceId, author, "assembly:${UUID.randomUUID()}", "друг".toByteArray(), supersedes = third.id) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-DOC-001")
        assertThatThrownBy {
            documents.store(StoreDocument(entranceId, entity, "NOTICE", "application/pdf", "покана".toByteArray(), author, supersedes = third.id))
        }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-DOC-001")
        assertThatThrownBy { protocol(entrance(), author, entity, "чужд".toByteArray(), supersedes = third.id) }
            .isInstanceOf(NoSuchElementException::class.java)
        assertThat(documents.versions(entranceId, first.id).map { it.versionNo }).containsExactly(1, 2, 3)
    }

    @Test
    fun `PM-DOC-001 the tables refuse to change, remove or empty a document, or to keep bytes under a hash not theirs`() {
        val entranceId = entrance()
        val stored = protocol(entranceId, party(entranceId), "assembly:${UUID.randomUUID()}", "оригинал".toByteArray())

        // a document row: an update does nothing; a delete with no deletion logged is refused (PM-DOC-005)
        jdbc.update("UPDATE evidence.document SET entity_ref = 'assembly:00000000-0000-0000-0000-000000000000' WHERE id = ?", stored.id)
        assertThatThrownBy { jdbc.update("DELETE FROM evidence.document WHERE id = ?", stored.id) }
            .isInstanceOf(DataAccessException::class.java).hasMessageContaining("until its deletion is logged")
        assertThat(documents.find(entranceId, stored.id)).isEqualTo(stored)
        // the bytes: refused outright
        assertThatThrownBy { jdbc.update("UPDATE evidence.sealed_blob SET bytes_sealed = ? WHERE content_hash = ?", "подмяна".toByteArray(), stored.contentHash) }
            .isInstanceOf(DataAccessException::class.java).hasMessageContaining("neither changed nor removed")
        assertThatThrownBy { jdbc.update("DELETE FROM evidence.sealed_blob WHERE content_hash = ?", stored.contentHash) }.isInstanceOf(DataAccessException::class.java).hasMessageContaining("neither changed nor removed")
        assertThatThrownBy { jdbc.execute("TRUNCATE evidence.sealed_blob CASCADE") }.isInstanceOf(DataAccessException::class.java).hasMessageContaining("neither changed nor removed")
        assertThatThrownBy { jdbc.execute("TRUNCATE evidence.blob CASCADE") }.isInstanceOf(DataAccessException::class.java).hasMessageContaining("neither changed nor removed")
        assertThatThrownBy { jdbc.execute("TRUNCATE evidence.document") }.isInstanceOf(DataAccessException::class.java).hasMessageContaining("neither changed nor removed")
        assertThat(documents.content(entranceId, stored.id)).isEqualTo("оригинал".toByteArray())
        // sealed bytes under a stored hash that is not theirs
        assertThatThrownBy {
            jdbc.update("INSERT INTO evidence.sealed_blob (entrance_id, content_hash, bytes_sealed, stored_hash) VALUES (?, ?, ?, ?)", entranceId, "0".repeat(64), "нещо".toByteArray(), "0".repeat(64))
        }.isInstanceOf(DataAccessException::class.java).hasMessageContaining("sealed_blob_stored_is_its_hash")
    }

    /** A row written past the service, so the table's own constraints are what is tested. Returns its id. */
    private fun insert(
        entranceId: UUID, author: UUID?, kind: String, location: String?, custodian: String?,
        entity: String = "assembly:${UUID.randomUUID()}", mediaType: String = "application/pdf",
        id: UUID = UUID.randomUUID(), key: UUID = id, versionNo: Int = 1, supersedes: UUID? = null,
    ): UUID {
        val bytes = UUID.randomUUID().toString().toByteArray()
        val hash = jdbc.queryForObject("SELECT encode(sha256(?), 'hex')", String::class.java, bytes)
        sealedRow(entranceId, hash, bytes)
        jdbc.update(
            "INSERT INTO evidence.document (id, entrance_id, entity_ref, kind, content_hash, media_type, author_party_id, document_key, version_no, supersedes, paper_location, paper_custodian_sealed) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            id, entranceId, entity, kind, hash, mediaType, author, key, versionNo, supersedes, location, custodian?.toByteArray(),
        )
        return id
    }

    /** A sealed row for [hash] in [entranceId], written raw: the table checks only that its stored hash is of the bytes it holds. */
    private fun sealedRow(entranceId: UUID, hash: String, sealed: ByteArray) = jdbc.update(
        "INSERT INTO evidence.sealed_blob (entrance_id, content_hash, bytes_sealed, stored_hash) VALUES (?, ?, ?, encode(sha256(?), 'hex')) ON CONFLICT DO NOTHING",
        entranceId, hash, sealed, sealed,
    )

    private fun refused(constraint: String, write: () -> Unit) {
        assertThatThrownBy { write() }.isInstanceOf(DataAccessException::class.java).hasMessageContaining(constraint)
    }

    @Test
    fun `PM-DOC-001 the table keeps versions in a line of one document - written past the service, it still refuses a fork, a stray or a nameless row`() {
        val entranceId = entrance()
        val author = party(entranceId)
        val entity = "assembly:${UUID.randomUUID()}"
        val first = insert(entranceId, author, "NOTICE", null, null, entity)
        val second = insert(entranceId, author, "NOTICE", null, null, entity, key = first, versionNo = 2, supersedes = first)
        refused("document_one_successor") { insert(entranceId, author, "NOTICE", null, null, entity, key = first, versionNo = 3, supersedes = first) }
        refused("document_one_version_no") { insert(entranceId, author, "NOTICE", null, null, entity, key = first, versionNo = 2, supersedes = second) }
        refused("document_supersedes_its_own") { insert(entranceId, author, "NOTICE", null, null, "assembly:${UUID.randomUUID()}", key = first, versionNo = 3, supersedes = second) }
        refused("document_supersedes_its_own") { insert(entranceId, author, "FILING", null, null, entity, key = first, versionNo = 3, supersedes = second) }
        refused("document_first_version") { insert(entranceId, author, "NOTICE", null, null, entity, key = UUID.randomUUID()) }
        refused("document_first_version") { insert(entranceId, author, "NOTICE", null, null, entity, versionNo = 2) }
        refused("document_names_its_entity") { insert(entranceId, author, "NOTICE", null, null, entity = "събрание") }
        refused("media_type") { insert(entranceId, author, "NOTICE", null, null, mediaType = "PDF") }
        refused("author_party_id") { insert(entranceId, null, "NOTICE", null, null) }
    }

    @Test
    fun `PM-DOC-002 the table refuses a document of no statutory kind`() {
        val entranceId = entrance()
        val author = party(entranceId)
        insert(entranceId, author, "NOTICE", null, null)
        for (kind in listOf("OTHER", "", "notice")) {
            refused("document_kind_is_statutory") { insert(entranceId, author, kind, null, null) }
        }
    }

    @Test
    fun `PM-DOC-007 the table refuses a protocol with no archive location or custodian`() {
        val entranceId = entrance()
        val author = party(entranceId)
        insert(entranceId, author, "PROTOCOL", "архивът", "председателят на УС")
        refused("document_protocol_paper") { insert(entranceId, author, "PROTOCOL", null, null) }
        refused("document_paper_whole") { insert(entranceId, author, "PROTOCOL", "архивът", null) }
        refused("document_paper_said") { insert(entranceId, author, "PROTOCOL", " ", "председателят на УС") }
    }

    @Test
    fun `PM-DOC-003 PM-DOC-004 the table refuses a constative protocol without breach details - who, what, when, where`() {
        val entranceId = entrance()
        val author = party(entranceId)
        val breacher = party(entranceId)
        val occurred = java.sql.Timestamp.from(java.time.Instant.now())
        // a complete constative protocol is stored
        val id = UUID.randomUUID()
        val bytes = "констативен протокол".toByteArray()
        val hash = jdbc.queryForObject("SELECT encode(sha256(?), 'hex')", String::class.java, bytes)!!
        sealedRow(entranceId, hash, bytes)
        jdbc.update(
            "INSERT INTO evidence.document (id, entrance_id, entity_ref, kind, content_hash, media_type, author_party_id, " +
                "document_key, version_no, breach_party_id, breach_description_sealed, breach_occurred_at, breach_location) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            id, entranceId, "party:$breacher", "CONSTATIVE_PROTOCOL", hash, "application/pdf", author,
            id, 1, breacher, "използване на общи части за лични нужди".toByteArray(), occurred, "вход 1, етаж 3",
        )
        // missing any required field is refused
        refused("document_constative_complete") {
            jdbc.update(
                "INSERT INTO evidence.document (id, entrance_id, entity_ref, kind, content_hash, media_type, author_party_id, " +
                    "document_key, version_no, breach_description_sealed, breach_occurred_at, breach_location) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), entranceId, "party:$breacher", "CONSTATIVE_PROTOCOL", hash, "application/pdf", author,
                UUID.randomUUID(), 1, "нарушение".toByteArray(), occurred, "място",
            )
        }
        refused("document_constative_complete") {
            jdbc.update(
                "INSERT INTO evidence.document (id, entrance_id, entity_ref, kind, content_hash, media_type, author_party_id, " +
                    "document_key, version_no, breach_party_id, breach_description_sealed, breach_occurred_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), entranceId, "party:$breacher", "CONSTATIVE_PROTOCOL", hash, "application/pdf", author,
                UUID.randomUUID(), 1, breacher, "нарушение".toByteArray(), occurred,
            )
        }
    }

    @Test
    fun `PM-DOC-005 retention policy - a document is marked for deletion, the deletion is logged`() {
        val entranceId = entrance()
        val author = party(entranceId)
        val entity = "assembly:${UUID.randomUUID()}"
        val stored = protocol(entranceId, author, entity, "протокол".toByteArray())

        // initially no retention date
        assertThat(stored.retentionUntil).isNull()
        // mark for deletion at a future date
        val retentionDate = java.time.LocalDate.now().plusYears(5)
        documents.markForDeletion(entranceId, stored.id, retentionDate)
        assertThat(documents.find(entranceId, stored.id)!!.retentionUntil).isEqualTo(retentionDate)
        // clear the mark
        documents.markForDeletion(entranceId, stored.id, null)
        assertThat(documents.find(entranceId, stored.id)!!.retentionUntil).isNull()
        // the deletion log table exists and is immutable
        val logId = UUID.randomUUID()
        jdbc.update(
            "INSERT INTO evidence.deletion_log (id, document_id, entrance_id, entity_ref, kind, content_hash, deleted_by, reason, " +
                "basis, basis_hash, law_version, engine_version) VALUES (?, ?, ?, ?, ?, ?, ?, ?, '{}', repeat('0', 64), '1.3', '0')",
            logId, stored.id, entranceId, entity, "PROTOCOL", stored.contentHash, author, "statutory retention period elapsed",
        )
        assertThatThrownBy { jdbc.update("UPDATE evidence.deletion_log SET reason = 'changed' WHERE id = ?", logId) }
            .isInstanceOf(DataAccessException::class.java).hasMessageContaining("neither changed nor removed")
        assertThatThrownBy { jdbc.update("DELETE FROM evidence.deletion_log WHERE id = ?", logId) }
            .isInstanceOf(DataAccessException::class.java).hasMessageContaining("neither changed nor removed")
    }

    @Test
    fun `PM-DOC-006 case file export - documents for a matter are returned chronologically`() {
        val entranceId = entrance()
        val author = party(entranceId)
        val matter = "arrear:${UUID.randomUUID()}"
        // store three documents for the matter, out of order
        Thread.sleep(10)  // ensure different stored_at
        val second = documents.store(StoreDocument(entranceId, matter, "NOTICE", "application/pdf", "покана".toByteArray(), author))
        Thread.sleep(10)
        val first = documents.store(StoreDocument(entranceId, matter, "FILING", "application/pdf", "заявление".toByteArray(), author))
        Thread.sleep(10)
        val third = documents.store(StoreDocument(entranceId, matter, "CERTIFICATE", "application/pdf", "сертификат".toByteArray(), author))
        // export returns them chronologically
        val exported = documents.exportCaseFile(entranceId, matter)
        assertThat(exported.map { it.id }).containsExactly(second.id, first.id, third.id)
        assertThat(exported.map { it.kind }).containsExactly(DocumentKind.NOTICE, DocumentKind.FILING, DocumentKind.CERTIFICATE)
        // another matter has no documents
        assertThat(documents.exportCaseFile(entranceId, "unit:${UUID.randomUUID()}")).isEmpty()
    }

    @Test
    fun `PM-DOC-008 signature validation report is stored at signing time`() {
        val entranceId = entrance()
        val author = party(entranceId)
        val output = "<report>  TOTAL-PASSED </report>".toByteArray()
        val validatedAt = java.time.Instant.parse("2026-10-22T14:00:00Z")
        val stored = documents.store(
            StoreDocument(
                entranceId, "assembly:${UUID.randomUUID()}", "PROTOCOL", "application/pdf", "протокол с КЕП".toByteArray(), author, paper,
                signatureReport = SignatureReport("Валидатор ООД", validatedAt, "TOTAL-PASSED", "application/xml", output),
            ),
        )
        assertThat(stored.signatureReport!!.contentHash).isEqualTo(jdbc.queryForObject("SELECT encode(sha256(?), 'hex')", String::class.java, output))
        assertThat(documents.find(entranceId, stored.id)).isEqualTo(stored)
        assertThat(documents.signatureReport(entranceId, stored.id)).isEqualTo(output)
        // kept as stored: a change is nothing, and half a report is refused by the database
        jdbc.update("UPDATE evidence.document SET signature_result = 'TOTAL-FAILED' WHERE id = ?", stored.id)
        assertThat(documents.find(entranceId, stored.id)!!.signatureReport!!.result).isEqualTo("TOTAL-PASSED")
        val half = UUID.randomUUID()
        assertThatThrownBy {
            jdbc.update(
                "INSERT INTO evidence.document (id, entrance_id, entity_ref, kind, content_hash, media_type, author_party_id, stored_at, document_key, version_no, signature_result) " +
                    "SELECT ?, entrance_id, entity_ref, 'NOTICE', content_hash, media_type, author_party_id, stored_at, ?, 1, 'x' FROM evidence.document WHERE id = ?",
                half, half, stored.id,
            )
        }.isInstanceOf(DataAccessException::class.java).hasMessageContaining("document_signature_report_whole")
    }

    /** A certificate with a signature report, and a copy of its row holding [value] in [column], written raw. */
    private fun reportRow(report: ByteArray, column: String, value: (UUID) -> ByteArray): Pair<UUID, UUID> {
        val entranceId = entrance()
        val stored = documents.store(
            StoreDocument(
                entranceId, "entrance:$entranceId", "CERTIFICATE", "application/pdf", "удостоверение".toByteArray(), party(entranceId),
                signatureReport = SignatureReport("Валидатор ООД", java.time.Instant.parse("2026-10-22T14:00:00Z"), "TOTAL-PASSED", "application/xml", report),
            ),
        )
        val copy = UUID.randomUUID()
        jdbc.update(
            "INSERT INTO evidence.document (id, entrance_id, entity_ref, kind, content_hash, media_type, author_party_id, stored_at, document_key, version_no, " +
                "signature_report_media_type, signature_report_hash, signature_validator, signature_validated_at, signature_result, $column) " +
                "SELECT ?, entrance_id, entity_ref, kind, content_hash, media_type, author_party_id, stored_at, ?, 1, " +
                "signature_report_media_type, signature_report_hash, signature_validator, signature_validated_at, signature_result, ? " +
                "FROM evidence.document WHERE id = ?",
            copy, copy, value(entranceId), stored.id,
        )
        return entranceId to copy
    }

    @Test
    fun `PM-SEC-010 a report stored in plaintext before sealing is still read, keeps its retention mark, and no new one is taken`() {
        val report = "<signer>стар</signer>".toByteArray()
        assertThatThrownBy { reportRow(report, "signature_report") { report } }.hasStackTraceContaining("stored only sealed")
        jdbc.execute("ALTER TABLE evidence.document DISABLE TRIGGER document_report_is_sealed")
        val (entranceId, legacy) = try { reportRow(report, "signature_report") { report } }
        finally { jdbc.execute("ALTER TABLE evidence.document ENABLE TRIGGER document_report_is_sealed") }
        assertThat(documents.signatureReport(entranceId, legacy)).isEqualTo(report)
        documents.markForDeletion(entranceId, legacy, java.time.LocalDate.parse("2036-01-01"))
        assertThat(documents.find(entranceId, legacy)!!.retentionUntil).isEqualTo(java.time.LocalDate.parse("2036-01-01"))
    }

    @Test
    fun `PM-DOC-008 a sealed report that is not the one its hash names is refused`() {
        val (entranceId, forged) = reportRow("<report>а</report>".toByteArray(), "signature_report_sealed") { entranceId ->
            EntranceScope.within(EntranceScope.of(entranceId)) { cipher.sealBytes(entranceId, SIGNATURE_REPORT, "<report>б</report>".toByteArray()) }
        }
        assertThatThrownBy { documents.signatureReport(entranceId, forged) }.hasMessageContaining("is not the report stored")
    }

    @Test
    fun `PM-DOC-009 photographic evidence retains capture timestamp and display copy - original bytes unmodified`() {
        val entranceId = entrance()
        val author = party(entranceId)
        val captured = java.time.Instant.parse("2026-10-22T14:30:00Z")
        val originalBytes = "original photo bytes".toByteArray()
        val displayBytes = "resized photo".toByteArray()
        val displayHash = jdbc.queryForObject("SELECT encode(sha256(?), 'hex')", String::class.java, displayBytes)!!
        // the display copy is stored first, sealed in the entrance as every file
        EntranceScope.within(EntranceScope.of(entranceId)) { store.keepBytes(entranceId, displayHash, displayBytes) }
        // store the photo with metadata
        val stored = documents.store(
            StoreDocument(
                entranceId, "posting_act:${UUID.randomUUID()}", "POSTING_ACT", "image/jpeg",
                originalBytes, author, photoMetadata = PhotoMetadata(captured, displayHash),
            ),
        )
        assertThat(stored.photoMetadata).isNotNull
        assertThat(stored.photoMetadata!!.capturedAt).isEqualTo(captured)
        assertThat(stored.photoMetadata!!.displayCopyHash).isEqualTo(displayHash)
        // original bytes are unmodified
        assertThat(documents.content(entranceId, stored.id)).isEqualTo(originalBytes)
        // read back from database
        val read = documents.find(entranceId, stored.id)!!
        assertThat(read.photoMetadata!!.capturedAt).isEqualTo(captured)
        assertThat(read.photoMetadata!!.displayCopyHash).isEqualTo(displayHash)
    }

    private fun sha256(bytes: ByteArray) = jdbc.queryForObject("SELECT encode(sha256(?), 'hex')", String::class.java, bytes)!!

    private fun contains(haystack: ByteArray, needle: ByteArray) = (0..haystack.size - needle.size).any { i -> needle.indices.all { haystack[i + it] == needle[it] } }

    @Test
    fun `PM-SEC-010 an uploaded document is stored sealed, never in plaintext`() {
        val entranceId = entrance()
        val author = party(entranceId)
        val file = "протокол, подписан от Мария Иванова ${UUID.randomUUID()}".toByteArray()
        val stored = protocol(entranceId, author, "assembly:${UUID.randomUUID()}", file)
        val breacher = party(entranceId)
        val breach = documents.store(
            StoreDocument(
                entranceId, "party:$breacher", "CONSTATIVE_PROTOCOL", "application/pdf", "констативен ${UUID.randomUUID()}".toByteArray(), author,
                breach = BreachRecord(breacher, "Петър Петров заключи мазето", java.time.Instant.parse("2026-12-01T10:00:00Z"), "вход 1, мазе"),
            ),
        )

        // the raw rows: no plaintext file, the sealed bytes do not hold it, and each hash is of what it names
        assertThat(jdbc.queryForObject("SELECT count(*) FROM evidence.blob WHERE content_hash = ?", Int::class.java, stored.contentHash)).isZero()
        val row = jdbc.queryForMap("SELECT content_hash, bytes_sealed, stored_hash FROM evidence.sealed_blob WHERE entrance_id = ? AND content_hash = ?", entranceId, stored.contentHash)
        val sealed = row["bytes_sealed"] as ByteArray
        assertThat(contains(sealed, file)).isFalse()
        assertThat(contains(sealed, "Мария".toByteArray())).isFalse()
        assertThat(row["stored_hash"]).isEqualTo(sha256(sealed))
        assertThat(row["content_hash"]).isEqualTo(sha256(file))
        // the custodian and the breach: only sealed
        val doc = jdbc.queryForMap("SELECT paper_custodian, paper_custodian_sealed FROM evidence.document WHERE id = ?", stored.id)
        assertThat(doc["paper_custodian"]).isNull()
        assertThat(contains(doc["paper_custodian_sealed"] as ByteArray, paper.custodian.toByteArray())).isFalse()
        val b = jdbc.queryForMap("SELECT breach_description, breach_description_sealed FROM evidence.document WHERE id = ?", breach.id)
        assertThat(b["breach_description"]).isNull()
        assertThat(contains(b["breach_description_sealed"] as ByteArray, "Петров".toByteArray())).isFalse()
        // and read back as written
        assertThat(documents.find(entranceId, stored.id)!!.paperOriginal).isEqualTo(paper)
        assertThat(documents.find(entranceId, breach.id)!!.breach!!.description).isEqualTo("Петър Петров заключи мазето")
        // a plaintext custodian or breach written past the service is refused
        refused("stored only sealed") {
            jdbc.update(
                "INSERT INTO evidence.document (id, entrance_id, entity_ref, kind, content_hash, media_type, author_party_id, document_key, version_no, paper_location, paper_custodian) " +
                    "SELECT ?, entrance_id, entity_ref, 'NOTICE', content_hash, media_type, author_party_id, ?, 1, 'архив', 'Мария' FROM evidence.document WHERE id = ?",
                UUID.randomUUID(), UUID.randomUUID(), stored.id,
            )
        }
    }

    @Test
    fun `PM-DOC-001 a downloaded document's sha256 equals its content hash`() {
        val entranceId = entrance()
        val file = "файл ${UUID.randomUUID()}".toByteArray()
        val stored = protocol(entranceId, party(entranceId), "assembly:${UUID.randomUUID()}", file)
        val downloaded = documents.content(entranceId, stored.id)!!
        assertThat(sha256(downloaded)).isEqualTo(stored.contentHash)
        assertThat(downloaded).isEqualTo(file)
        // sealed bytes that are another file's, under a correct stored hash: the read refuses them
        val other = EntranceScope.within(EntranceScope.of(entranceId)) { cipher.sealBytes(entranceId, UPLOADED_FILE, "подменен".toByteArray()) }
        jdbc.execute("ALTER TABLE evidence.sealed_blob DISABLE TRIGGER sealed_blob_no_change")
        try {
            jdbc.update("UPDATE evidence.sealed_blob SET bytes_sealed = ?, stored_hash = encode(sha256(?), 'hex') WHERE entrance_id = ? AND content_hash = ?", other, other, entranceId, stored.contentHash)
        } finally { jdbc.execute("ALTER TABLE evidence.sealed_blob ENABLE TRIGGER sealed_blob_no_change") }
        assertThatThrownBy { documents.content(entranceId, stored.id) }.hasMessageContaining("is not the file")
    }

    /** A protocol whose file was kept in plaintext before sealing, written past the trigger that now refuses it. */
    private fun legacyProtocol(entranceId: UUID, author: UUID, file: ByteArray, display: ByteArray? = null): UUID {
        val id = UUID.randomUUID()
        jdbc.execute("ALTER TABLE evidence.blob DISABLE TRIGGER blob_is_sealed")
        jdbc.execute("ALTER TABLE evidence.document DISABLE TRIGGER document_is_not_legacy")
        try {
            listOfNotNull(file, display).forEach { jdbc.update("INSERT INTO evidence.blob (content_hash, bytes) VALUES (encode(sha256(?), 'hex'), ?) ON CONFLICT DO NOTHING", it, it) }
            jdbc.update(
                "INSERT INTO evidence.document (id, entrance_id, entity_ref, kind, content_hash, display_copy_hash, media_type, author_party_id, document_key, version_no, legacy_plaintext) " +
                    "VALUES (?, ?, ?, 'NOTICE', encode(sha256(?), 'hex'), encode(sha256(?), 'hex'), 'application/pdf', ?, ?, 1, true)",
                id, entranceId, "assembly:${UUID.randomUUID()}", file, display, author, id,
            )
        } finally {
            jdbc.execute("ALTER TABLE evidence.blob ENABLE TRIGGER blob_is_sealed")
            jdbc.execute("ALTER TABLE evidence.document ENABLE TRIGGER document_is_not_legacy")
        }
        return id
    }

    @Test
    fun `PM-SEC-010 a new insert into evidence blob is refused`() {
        val bytes = "в открит вид ${UUID.randomUUID()}".toByteArray()
        refused("stored only sealed") { jdbc.update("INSERT INTO evidence.blob (content_hash, bytes) VALUES (encode(sha256(?), 'hex'), ?)", bytes, bytes) }
    }

    @Test
    fun `PM-SEC-010 a legacy blob still downloads`() {
        val entranceId = entrance()
        val file = "стар файл ${UUID.randomUUID()}".toByteArray()
        val id = legacyProtocol(entranceId, party(entranceId), file)
        assertThat(documents.content(entranceId, id)).isEqualTo(file)
        assertThat(sha256(documents.content(entranceId, id)!!)).isEqualTo(documents.find(entranceId, id)!!.contentHash)
    }

    @Test
    fun `PM-SEC-010 sealing existing blobs twice changes nothing`() {
        val a = entrance()
        val b = entrance()
        val file = "стар общ файл ${UUID.randomUUID()}".toByteArray()
        val display = "стар умален файл ${UUID.randomUUID()}".toByteArray()
        val inA = legacyProtocol(a, party(a), file, display)
        val inB = legacyProtocol(b, party(b), file)
        val hash = sha256(file)
        val sealedRows = "SELECT entrance_id, bytes_sealed FROM evidence.sealed_blob WHERE content_hash = ? ORDER BY entrance_id"

        assertThat(legacy.sealExisting()).isGreaterThanOrEqualTo(2)
        val first = jdbc.queryForList(sealedRows, hash)
        assertThat(first.map { it["entrance_id"] }).containsExactlyInAnyOrder(a, b)       // one copy for each entrance that names it
        // the legacy display copy is sealed too, in the entrance whose document names it
        assertThat(jdbc.queryForList("SELECT entrance_id FROM evidence.sealed_blob WHERE content_hash = ?", UUID::class.java, sha256(display))).containsExactly(a)
        assertThat(legacy.sealExisting()).isZero()
        val second = jdbc.queryForList(sealedRows, hash)
        assertThat(second.map { it["entrance_id"] }).isEqualTo(first.map { it["entrance_id"] })
        assertThat(second.map { (it["bytes_sealed"] as ByteArray).toList() }).isEqualTo(first.map { (it["bytes_sealed"] as ByteArray).toList() })
        // each entrance reads its own sealed copy; the plaintext row, its copies verified, is gone (ADR-017 §2.5)
        assertThat(EntranceScope.within(EntranceScope.of(a)) { documents.content(a, inA) }).isEqualTo(file)
        assertThat(EntranceScope.within(EntranceScope.of(b)) { documents.content(b, inB) }).isEqualTo(file)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM evidence.blob WHERE content_hash = ?", Int::class.java, hash)).isZero()
    }

    @Test
    fun `PM-PMC-007 a document naming another entrance's plaintext file reaches none of it`() {
        val a = entrance()
        val b = entrance()
        val file = "стар файл на А ${UUID.randomUUID()}".toByteArray()
        legacyProtocol(a, party(a), file)
        val hash = sha256(file)
        val authorB = party(b)
        fun named(sealedCopy: Boolean) = EntranceScope.within(EntranceScope.of(b)) {
            transactions.execute {
                if (sealedCopy) sealedRow(b, hash, cipher.sealBytes(b, UPLOADED_FILE, file))
                val id = UUID.randomUUID()
                jdbc.update(
                    "INSERT INTO evidence.document (id, entrance_id, entity_ref, kind, content_hash, media_type, author_party_id, document_key, version_no) " +
                        "VALUES (?, ?, ?, 'NOTICE', ?, 'application/pdf', ?, ?, 1)",
                    id, b, "assembly:${UUID.randomUUID()}", hash, authorB, id,
                )
                jdbc.queryForList("SELECT content_hash FROM evidence.blob WHERE content_hash = ?", String::class.java, hash)
            }
        }
        // with no bytes of its own, B's document is refused at commit: A's plaintext row is not B's to name
        assertThatThrownBy { named(sealedCopy = false) }.hasStackTraceContaining("document_names_its_bytes")
        // with a sealed row of its own under A's hash, B's document stands, and still sees no plaintext row
        assertThat(named(sealedCopy = true)).isEmpty()
        // nor can a row written now claim to be one of before
        refused("never a plaintext file of before") {
            jdbc.update(
                "INSERT INTO evidence.document (id, entrance_id, entity_ref, kind, content_hash, media_type, author_party_id, document_key, version_no, legacy_plaintext) " +
                    "SELECT gen_random_uuid(), ?, ?, 'NOTICE', ?, 'application/pdf', ?, gen_random_uuid(), 1, true",
                b, "assembly:${UUID.randomUUID()}", hash, authorB,
            )
        }
    }
}
