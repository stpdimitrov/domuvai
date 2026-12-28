package zues.app.evidence

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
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
import zues.app.EntranceScope
import zues.app.FieldCipher
import zues.app.SharedPostgres
import zues.kernel.toSofiaDate
import zues.law.Constant
import zues.law.documentRetentionCode
import java.time.LocalDate
import java.security.MessageDigest
import java.util.HexFormat
import java.util.UUID

/**
 * The plaintext written before sealing is taken away once its sealed copy is verified (PM-SEC-010, ADR-017 §2.5): the
 * files of evidence.blob, a document's custodian, breach and report, a pack's archive. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class LegacyPlaintextPurgeIT {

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
    @Autowired lateinit var files: LegacyFilesToSeal
    @Autowired lateinit var fields: LegacyFieldsToSeal
    @Autowired lateinit var packs: LegacyPacksToSeal
    @Autowired internal lateinit var store: DocumentStore
    @Autowired lateinit var retention: RetentionPass
    @Autowired lateinit var transactions: org.springframework.transaction.support.TransactionTemplate

    private fun created(path: String, body: String, field: String) = UUID.fromString(
        json.readTree(
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated).andReturn().response.contentAsString,
        ).get(field).asText(),
    )

    private fun entrance() = created("/api/registry/entrances", """{"address":"ул. Раковски 1","label":"А","managementForm":"GA"}""", "entranceId")
    private fun party(entranceId: UUID) = created("/api/registry/parties", """{"entranceId":"$entranceId","fullName":"Мария Иванова"}""", "partyId")

    private fun sha256(bytes: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun <T> system(work: () -> T): T = EntranceScope.within(EntranceScope.System("the one-off sealing, in a test"), work)

    /** The command as DOMUVAI_SEAL_EXISTING=1 runs it: files, then the documents' values, then the packs. */
    private fun sealAll() = system { files.sealExisting() + fields.sealExisting() + packs.sealExisting() }

    private fun <T> pastTriggers(table: String, vararg triggers: String, work: () -> T): T {
        triggers.forEach { jdbc.execute("ALTER TABLE $table DISABLE TRIGGER $it") }
        try { return work() } finally { triggers.forEach { jdbc.execute("ALTER TABLE $table ENABLE TRIGGER $it") } }
    }

    private class Legacy(val entranceId: UUID, val id: UUID, val file: ByteArray)

    /** A constative protocol written before sealing: its file, custodian, breach and report all in plaintext. */
    private fun legacyProtocol(entranceId: UUID = entrance(), file: ByteArray = "стар протокол ${UUID.randomUUID()}".toByteArray(), display: ByteArray? = null): Legacy {
        val author = party(entranceId)
        val id = UUID.randomUUID()
        val report = "<signer>Иван Петров</signer>".toByteArray()
        pastTriggers("evidence.blob", "blob_is_sealed") {
            pastTriggers("evidence.document", "document_is_not_legacy", "document_names_are_sealed", "document_report_is_sealed", "document_validation_report_is_sealed", "document_signed_by_is_sealed") {
                listOfNotNull(file, display).forEach { jdbc.update("INSERT INTO evidence.blob (content_hash, bytes) VALUES (encode(sha256(?), 'hex'), ?) ON CONFLICT DO NOTHING", it, it) }
                jdbc.update(
                    "INSERT INTO evidence.document (id, entrance_id, entity_ref, kind, content_hash, display_copy_hash, media_type, author_party_id, document_key, version_no, legacy_plaintext, " +
                        "paper_location, paper_custodian, breach_party_id, breach_description, breach_occurred_at, breach_location, " +
                        "signature_report, signature_report_media_type, signature_report_hash, signature_validator, signature_validated_at, signature_result, signature_validation_report, signed_by) " +
                        "VALUES (?, ?, ?, 'CONSTATIVE_PROTOCOL', encode(sha256(?), 'hex'), encode(sha256(?), 'hex'), 'application/pdf', ?, ?, 1, true, " +
                        "'архив', 'Мария Иванова', ?, 'паркира в общия двор', now(), 'двора', ?, 'application/xml', encode(sha256(?), 'hex'), 'Валидатор', now(), 'TOTAL-PASSED', '{\"signer\": \"Иван Петров\"}', '[\"Георги Димов\"]')",
                    id, entranceId, "party:$author", file, display, author, id, author, report, report,
                )
            }
        }
        return Legacy(entranceId, id, file)
    }

    private fun blobs(file: ByteArray) = jdbc.queryForObject("SELECT count(*) FROM evidence.blob WHERE content_hash = ?", Int::class.java, sha256(file))

    @Test
    fun `PM-SEC-010 a legacy blob is removed only after every sealed copy verifies`() {
        val file = "общ стар файл ${UUID.randomUUID()}".toByteArray()
        val a = legacyProtocol(file = file)
        val b = legacyProtocol(file = file)
        // with no sealed copy in an entrance that names it, the table itself keeps the plaintext row
        assertThatThrownBy { jdbc.update("DELETE FROM evidence.blob WHERE content_hash = ?", sha256(file)) }
            .isInstanceOf(DataAccessException::class.java).hasMessageContaining("neither changed nor removed")
        sealAll()
        assertThat(blobs(file)).isZero()
        listOf(a, b).forEach { legacy ->
            val opened = system { cipher.openBytes(legacy.entranceId, UPLOADED_FILE, jdbc.queryForObject(
                "SELECT bytes_sealed FROM evidence.sealed_blob WHERE entrance_id = ? AND content_hash = ?", ByteArray::class.java, legacy.entranceId, sha256(file))!!) }
            assertThat(opened).isEqualTo(file)
        }
    }

    @Test
    fun `PM-SEC-010 a mismatched sealed copy keeps the legacy blob`() {
        val legacy = legacyProtocol()
        val hash = sha256(legacy.file)
        val wrong = system { cipher.sealBytes(legacy.entranceId, UPLOADED_FILE, "подменен".toByteArray()) }
        jdbc.update("INSERT INTO evidence.sealed_blob (entrance_id, content_hash, bytes_sealed, stored_hash) VALUES (?, ?, ?, encode(sha256(?), 'hex'))", legacy.entranceId, hash, wrong, wrong)
        try {
            assertThatThrownBy { system { files.sealExisting() } }.hasMessageContaining("is missing or is not the file")
            assertThat(blobs(legacy.file)).isEqualTo(1)
        } finally {
            // the bad copy goes, so the next run seals this file as it is
            pastTriggers("evidence.sealed_blob", "sealed_blob_deleted_only_when_unnamed_and_logged") {
                jdbc.update("DELETE FROM evidence.sealed_blob WHERE entrance_id = ? AND content_hash = ?", legacy.entranceId, hash)
            }
        }
    }

    @Test
    fun `PM-SEC-010 legacy custodian and breach plaintext are cleared after sealing`() {
        val legacy = legacyProtocol()
        sealAll()
        val row = jdbc.queryForMap(
            "SELECT paper_custodian, paper_custodian_sealed, breach_description, breach_description_sealed, signature_report, signature_report_sealed FROM evidence.document WHERE id = ?",
            legacy.id,
        )
        assertThat(listOf(row["paper_custodian"], row["breach_description"], row["signature_report"])).containsOnlyNulls()
        val read = system { documents.find(legacy.entranceId, legacy.id)!! }
        assertThat(read.paperOriginal!!.custodian).isEqualTo("Мария Иванова")
        assertThat(read.breach!!.description).isEqualTo("паркира в общия двор")
        assertThat(system { documents.signatureReport(legacy.entranceId, legacy.id) }).isEqualTo("<signer>Иван Петров</signer>".toByteArray())
        // the older json report too, sealed as written
        val older = jdbc.queryForMap("SELECT signature_validation_report::text AS plain, signature_validation_report_sealed AS sealed FROM evidence.document WHERE id = ?", legacy.id)
        assertThat(older["plain"]).isNull()
        assertThat(system { cipher.open(legacy.entranceId, VALIDATION_REPORT, older["sealed"] as ByteArray) }).isEqualTo("""{"signer": "Иван Петров"}""")
        // a plaintext one is refused from now on
        assertThatThrownBy {
            jdbc.update("UPDATE evidence.document SET signature_validation_report = '{}' WHERE id = ?", legacy.id).also { check(it == 0) }
            jdbc.update(
                "INSERT INTO evidence.document (id, entrance_id, entity_ref, kind, content_hash, media_type, author_party_id, document_key, version_no, signature_validation_report) " +
                    "SELECT gen_random_uuid(), entrance_id, entity_ref, 'NOTICE', content_hash, media_type, author_party_id, gen_random_uuid(), 1, '{}' FROM evidence.document WHERE id = ?",
                legacy.id,
            )
        }.isInstanceOf(DataAccessException::class.java).hasMessageContaining("stored only sealed")
    }

    private fun signedBy(id: UUID) =
        jdbc.queryForMap("SELECT signed_by::text AS plain, signed_by_sealed AS sealed FROM evidence.document WHERE id = ?", id)

    @Test
    fun `PM-SEC-010 a new signed_by is stored sealed, never in plaintext`() {
        val legacy = legacyProtocol()
        // no path of the application writes it: a document stored now holds neither form, and a plaintext one is refused
        val entranceId = entrance()
        val author = party(entranceId)
        val stored = EntranceScope.within(EntranceScope.of(entranceId)) {
            documents.store(StoreDocument(entranceId, "party:$author", "NOTICE", "text/plain", "покана ${UUID.randomUUID()}".toByteArray(), author))
        }
        assertThat(signedBy(stored.id).values).containsOnlyNulls()
        assertThatThrownBy {
            jdbc.update(
                "INSERT INTO evidence.document (id, entrance_id, entity_ref, kind, content_hash, media_type, author_party_id, document_key, version_no, signed_by) " +
                    "SELECT gen_random_uuid(), entrance_id, entity_ref, 'NOTICE', content_hash, media_type, author_party_id, gen_random_uuid(), 1, '[\"Георги Димов\"]' FROM evidence.document WHERE id = ?",
                stored.id,
            )
        }.isInstanceOf(DataAccessException::class.java).hasMessageContaining("stored only sealed")
        // a row of before keeps its names against any change but the sealing
        jdbc.update("UPDATE evidence.document SET signed_by = '[\"друг\"]' WHERE id = ?", legacy.id)
        jdbc.update("UPDATE evidence.document SET signed_by = NULL WHERE id = ?", legacy.id)
        assertThat(signedBy(legacy.id)["plain"]).isEqualTo("""["Георги Димов"]""")
        sealAll()
        val row = signedBy(legacy.id)
        assertThat(row["plain"]).isNull()
        assertThat(system { cipher.open(legacy.entranceId, SIGNED_BY, row["sealed"] as ByteArray) }).isEqualTo("""["Георги Димов"]""")
        // and the sealed one is neither replaced nor emptied
        jdbc.update("UPDATE evidence.document SET signed_by_sealed = ? WHERE id = ?", byteArrayOf(1), legacy.id)
        jdbc.update("UPDATE evidence.document SET signed_by_sealed = NULL WHERE id = ?", legacy.id)
        assertThat(signedBy(legacy.id)["sealed"] as ByteArray).isEqualTo(row["sealed"] as ByteArray)
    }

    @Test
    fun `PM-SEC-010 a blob named only as a display copy is sealed and removed`() {
        val display = "умален стар файл ${UUID.randomUUID()}".toByteArray()
        val legacy = legacyProtocol(display = display)
        sealAll()
        assertThat(blobs(display)).isZero()
        assertThat(EntranceScope.within(EntranceScope.of(legacy.entranceId)) { store.bytes(legacy.entranceId, sha256(display)) }).isEqualTo(display)
    }

    @Test
    fun `PM-DOC-001 an entrance's own scope cannot remove a plaintext file another entrance still reads`() {
        val file = "общ файл ${UUID.randomUUID()}".toByteArray()
        val a = legacyProtocol(file = file)
        legacyProtocol(file = file)                      // B names it too, and holds no sealed copy
        EntranceScope.within(EntranceScope.of(a.entranceId)) { store.keepBytes(a.entranceId, sha256(file), file) }
        assertThatThrownBy {
            EntranceScope.within(EntranceScope.of(a.entranceId)) {
                transactions.execute { jdbc.update("DELETE FROM evidence.blob WHERE content_hash = ?", sha256(file)) }
            }
        }.isInstanceOf(DataAccessException::class.java).hasMessageContaining("neither changed nor removed")
        assertThat(blobs(file)).isEqualTo(1)
    }

    @Test
    fun `PM-SEC-010 the copy of an entrance whose document is not of before is opened too`() {
        val a = legacyProtocol()
        val hash = sha256(a.file)
        val b = entrance()
        val author = party(b)
        val wrong = system { cipher.sealBytes(b, UPLOADED_FILE, "подменен".toByteArray()) }
        EntranceScope.within(EntranceScope.of(b)) {
            transactions.execute {
                jdbc.update("INSERT INTO evidence.sealed_blob (entrance_id, content_hash, bytes_sealed, stored_hash) VALUES (?, ?, ?, encode(sha256(?), 'hex'))", b, hash, wrong, wrong)
                val id = UUID.randomUUID()
                jdbc.update(
                    "INSERT INTO evidence.document (id, entrance_id, entity_ref, kind, content_hash, media_type, author_party_id, document_key, version_no) " +
                        "VALUES (?, ?, ?, 'NOTICE', ?, 'application/pdf', ?, ?, 1)",
                    id, b, "assembly:${UUID.randomUUID()}", hash, author, id,
                )
            }
        }
        try {
            assertThatThrownBy { system { files.sealExisting() } }.hasMessageContaining("the sealed copy of entrance $b")
            assertThat(blobs(a.file)).isEqualTo(1)
        } finally {
            // B's copy made the file it names, so later runs go on
            val right = system { cipher.sealBytes(b, UPLOADED_FILE, a.file) }
            pastTriggers("evidence.sealed_blob", "sealed_blob_no_change") {
                jdbc.update("UPDATE evidence.sealed_blob SET bytes_sealed = ?, stored_hash = encode(sha256(?), 'hex') WHERE entrance_id = ? AND content_hash = ?", right, right, b, hash)
            }
        }
    }

    @Test
    fun `PM-SEC-010 a mismatch on a later file rolls back the removal of an earlier one`() {
        // two files, the good one first in the command's order (by hash)
        val (good, bad) = generateSequence { "файл ${UUID.randomUUID()}".toByteArray() to "файл ${UUID.randomUUID()}".toByteArray() }
            .first { (g, b) -> sha256(g) < sha256(b) }
        legacyProtocol(file = good)
        val wrongly = legacyProtocol(file = bad)
        val wrong = system { cipher.sealBytes(wrongly.entranceId, UPLOADED_FILE, "подменен".toByteArray()) }
        jdbc.update("INSERT INTO evidence.sealed_blob (entrance_id, content_hash, bytes_sealed, stored_hash) VALUES (?, ?, ?, encode(sha256(?), 'hex'))", wrongly.entranceId, sha256(bad), wrong, wrong)
        try {
            assertThatThrownBy { system { files.sealExisting() } }.hasMessageContaining("is missing or is not the file")
            assertThat(blobs(good)).isEqualTo(1)
            assertThat(jdbc.queryForObject("SELECT count(*) FROM evidence.sealed_blob WHERE content_hash = ?", Int::class.java, sha256(good))).isZero()
            assertThat(jdbc.queryForObject("SELECT count(*) FROM evidence.plaintext_purge_log WHERE content_hash = ?", Int::class.java, sha256(good))).isZero()
        } finally {
            pastTriggers("evidence.sealed_blob", "sealed_blob_deleted_only_when_unnamed_and_logged") {
                jdbc.update("DELETE FROM evidence.sealed_blob WHERE entrance_id = ? AND content_hash = ?", wrongly.entranceId, sha256(bad))
            }
        }
    }

    @Test
    fun `PM-DOC-008 a report that is not the one its hash names keeps its plaintext`() {
        val legacy = legacyProtocol()
        val constraint = "document_signature_report_whole"
        val definition = jdbc.queryForObject("SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = ?", String::class.java, constraint)!!
        fun setHash(sql: String) = pastTriggers("evidence.document", "document_changes_only_its_retention") {
            jdbc.update("UPDATE evidence.document SET signature_report_hash = $sql WHERE id = ?", legacy.id)
        }
        jdbc.execute("ALTER TABLE evidence.document DROP CONSTRAINT $constraint")
        try {
            setHash("repeat('0', 64)")
            assertThatThrownBy { system { fields.sealExisting() } }.hasMessageContaining("is not the one its hash names")
            assertThat(jdbc.queryForObject("SELECT signature_report FROM evidence.document WHERE id = ?", ByteArray::class.java, legacy.id))
                .isEqualTo("<signer>Иван Петров</signer>".toByteArray())
        } finally {
            setHash("encode(sha256(signature_report), 'hex')")
            jdbc.execute("ALTER TABLE evidence.document ADD CONSTRAINT $constraint $definition")
        }
    }

    @Test
    fun `PM-SEC-010 a legacy handover pack archive is sealed and still the ZIP its hash names`() {
        val entranceId = entrance()
        val archive = "PK стар архив ${UUID.randomUUID()}".toByteArray()
        val id = UUID.randomUUID()
        jdbc.execute("ALTER TABLE evidence.handover_pack DROP CONSTRAINT handover_pack_no_new_plaintext")
        try {
            jdbc.update(
                "INSERT INTO evidence.handover_pack (id, entrance_id, on_date, manifest, basis, basis_hash, law_version, engine_version, content_hash, archive) " +
                    "VALUES (?, ?, current_date, '[]', '[]', encode(sha256('[]'), 'hex'), 'v', 'e', encode(sha256(?), 'hex'), ?)",
                id, entranceId, archive, archive,
            )
        } finally { jdbc.execute("ALTER TABLE evidence.handover_pack ADD CONSTRAINT handover_pack_no_new_plaintext CHECK (archive IS NULL) NOT VALID") }
        sealAll()
        val row = jdbc.queryForMap("SELECT archive, archive_sealed, content_hash FROM evidence.handover_pack WHERE id = ?", id)
        assertThat(row["archive"]).isNull()
        assertThat(system { cipher.openBytes(entranceId, HANDOVER_ARCHIVE, row["archive_sealed"] as ByteArray) }).isEqualTo(archive)
        assertThat(row["content_hash"]).isEqualTo(sha256(archive))
    }

    @Test
    fun `PM-SEC-004 the purge records what it removed, without content`() {
        val legacy = legacyProtocol()
        val log = ListAppender<ILoggingEvent>().also { it.start() }
        val loggers = listOf(LegacyFilesToSeal::class.java, LegacyFieldsToSeal::class.java).map { LoggerFactory.getLogger(it) as Logger }
        loggers.forEach { it.addAppender(log) }
        try { sealAll() } finally { loggers.forEach { it.detachAppender(log) } }
        val lines = log.list.map { it.formattedMessage }
        assertThat(lines).anyMatch { it.contains("plaintext file(s) removed") && it.contains(sha256(legacy.file)) && it.contains(legacy.entranceId.toString()) }
        assertThat(lines).anyMatch { it.contains("sealed in place") && it.contains(legacy.id.toString()) }
        assertThat(lines.joinToString()).doesNotContain(String(legacy.file), "Мария Иванова", "паркира", "Иван Петров", "Георги Димов")
        // the durable record, written with the change: the file by its hash in its entrance, the document by its id
        val rows = jdbc.queryForList(
            "SELECT what, row_id, content_hash, array_to_string(columns, ',') AS columns FROM evidence.plaintext_purge_log WHERE entrance_id = ? ORDER BY what", legacy.entranceId,
        )
        assertThat(rows.map { listOf(it["what"], it["row_id"], it["content_hash"], it["columns"]) }).containsExactly(
            listOf("evidence.blob", null, sha256(legacy.file), "bytes"),
            listOf("evidence.document", legacy.id, sha256(legacy.file), "paper_custodian,breach_description,signature_report,signature_validation_report,signed_by"),
        )
        // and it is kept as written
        listOf("UPDATE evidence.plaintext_purge_log SET columns = ARRAY['x'] WHERE entrance_id = ?", "DELETE FROM evidence.plaintext_purge_log WHERE entrance_id = ?").forEach { sql ->
            assertThatThrownBy { jdbc.update(sql, legacy.entranceId) }.describedAs(sql).isInstanceOf(DataAccessException::class.java).hasMessageContaining("neither changed nor removed")
        }
    }

    @Test
    fun `PM-SEC-010 sealing existing rows twice changes nothing`() {
        val legacy = legacyProtocol()
        system { fields.sealExisting() }
        val first = signedBy(legacy.id)["sealed"] as ByteArray
        assertThat(system { fields.sealExisting() }).isZero()
        assertThat(signedBy(legacy.id)["sealed"] as ByteArray).isEqualTo(first)
    }

    @Test
    fun `PM-SEC-010 purging twice changes nothing`() {
        val legacy = legacyProtocol()
        assertThat(sealAll()).isGreaterThanOrEqualTo(3)          // the file sealed and removed, the document sealed
        val before = jdbc.queryForMap("SELECT paper_custodian_sealed, breach_description_sealed, signature_report_sealed, signed_by_sealed FROM evidence.document WHERE id = ?", legacy.id)
        assertThat(sealAll()).isZero()
        val after = jdbc.queryForMap("SELECT paper_custodian_sealed, breach_description_sealed, signature_report_sealed, signed_by_sealed FROM evidence.document WHERE id = ?", legacy.id)
        assertThat(after.mapValues { (it.value as ByteArray).toList() }).isEqualTo(before.mapValues { (it.value as ByteArray).toList() })
        assertThat(blobs(legacy.file)).isZero()
    }

    @Test
    fun `PM-DOC-001 every document still downloads with its hash`() {
        val legacy = legacyProtocol()
        val stored = EntranceScope.within(EntranceScope.of(legacy.entranceId)) {
            documents.store(StoreDocument(legacy.entranceId, "assembly:${UUID.randomUUID()}", "PROTOCOL", "application/pdf", "нов ${UUID.randomUUID()}".toByteArray(),
                party(legacy.entranceId), PaperOriginal("архив", "Мария")))
        }
        sealAll()
        listOf(legacy.id, stored.id).forEach { id ->
            val bytes = EntranceScope.within(EntranceScope.of(legacy.entranceId)) { documents.content(legacy.entranceId, id)!! }
            assertThat(sha256(bytes)).isEqualTo(jdbc.queryForObject("SELECT content_hash FROM evidence.document WHERE id = ?", String::class.java, id))
        }
        assertThat(EntranceScope.within(EntranceScope.of(legacy.entranceId)) { documents.content(legacy.entranceId, legacy.id) }).isEqualTo(legacy.file)
    }

    @Test
    fun `PM-SEC-004 the triggers refuse any other update of a document or a pack`() {
        // the one change let through carries nothing else with it: the hash and the kind stay as stored
        val other = legacyProtocol()
        val hash = sha256(other.file)
        assertThat(jdbc.update(
            "UPDATE evidence.document SET paper_custodian = NULL, paper_custodian_sealed = '\\x01'::bytea, content_hash = repeat('0', 64), kind = 'NOTICE' WHERE id = ?", other.id,
        )).isEqualTo(1)
        assertThat(jdbc.queryForMap("SELECT content_hash, kind, paper_custodian FROM evidence.document WHERE id = ?", other.id))
            .containsEntry("content_hash", hash).containsEntry("kind", "CONSTATIVE_PROTOCOL").containsEntry("paper_custodian", null)
        val legacy = legacyProtocol()
        sealAll()
        // a document: the sealed values, the hash and the kind stay as they are; a plaintext value cannot come back
        val before = jdbc.queryForMap("SELECT content_hash, kind, paper_custodian_sealed FROM evidence.document WHERE id = ?", legacy.id)
        val changed = jdbc.update(
            "UPDATE evidence.document SET content_hash = repeat('0', 64), kind = 'NOTICE', paper_custodian = 'друг', paper_custodian_sealed = NULL, " +
                "breach_description_sealed = '\\x00'::bytea WHERE id = ?", legacy.id,
        )
        assertThat(changed).isZero()
        val after = jdbc.queryForMap("SELECT content_hash, kind, paper_custodian_sealed FROM evidence.document WHERE id = ?", legacy.id)
        assertThat(after["content_hash"]).isEqualTo(before["content_hash"])
        assertThat(after["kind"]).isEqualTo(before["kind"])
        assertThat((after["paper_custodian_sealed"] as ByteArray).toList()).isEqualTo((before["paper_custodian_sealed"] as ByteArray).toList())
        // a pack: any update but the one sealing of a plaintext archive is refused, and none is removed
        val entranceId = legacy.entranceId
        val id = UUID.randomUUID()
        val archive = "PK нов".toByteArray()
        val sealed = system { cipher.sealBytes(entranceId, HANDOVER_ARCHIVE, archive) }
        jdbc.update(
            "INSERT INTO evidence.handover_pack (id, entrance_id, on_date, manifest, basis, basis_hash, law_version, engine_version, content_hash, archive_sealed, stored_hash) " +
                "VALUES (?, ?, current_date, '[]', '[]', encode(sha256('[]'), 'hex'), 'v', 'e', encode(sha256(?), 'hex'), ?, encode(sha256(?), 'hex'))",
            id, entranceId, archive, sealed, sealed,
        )
        listOf(
            "UPDATE evidence.handover_pack SET law_version = 'x' WHERE id = ?",
            "UPDATE evidence.handover_pack SET archive_sealed = '\\x01'::bytea, stored_hash = encode(sha256('\\x01'::bytea), 'hex') WHERE id = ?",
            "DELETE FROM evidence.handover_pack WHERE id = ?",
        ).forEach { sql ->
            assertThatThrownBy { jdbc.update(sql, id) }.describedAs(sql).isInstanceOf(DataAccessException::class.java).hasMessageContaining("neither changed nor removed")
        }
    }

    /** Constative protocols are kept 12 months in these tests' law. */
    private val periods = RetentionPeriods { kind, _ ->
        if (kind != DocumentKind.CONSTATIVE_PROTOCOL) null
        else Constant(documentRetentionCode(kind.name), "12", "2009-01-01", "a test's source", false, rule = "PM-DOC-005")
    }

    private fun lastDay(legacy: Legacy) = LocalDate.parse(toSofiaDate(system { documents.find(legacy.entranceId, legacy.id)!!.storedAt })).plusMonths(12)

    /** The retention pass for [legacy]'s entrance on the day its period ends, in [scope]. */
    private fun retain(legacy: Legacy, scope: EntranceScope): Pair<Int, Int> {
        val day = lastDay(legacy)
        return EntranceScope.within(scope) { transactions.execute { retention.pass(legacy.entranceId, day, periods) }!! }
    }

    @Test
    fun `PM-DOC-001 retention under one entrance's scope keeps a legacy file another entrance still names`() {
        val file = "стар общ файл ${UUID.randomUUID()}".toByteArray()
        val a = legacyProtocol(file = file)
        val b = legacyProtocol(file = file)
        assertThat(retain(a, EntranceScope.of(a.entranceId)).second).isEqualTo(1)
        assertThat(blobs(file)).isEqualTo(1)
        assertThat(system { documents.content(b.entranceId, b.id) }).isEqualTo(file)

        // one statement that takes A's document and the file together: the row is still visible to A, B's document is not
        val c = legacyProtocol(file = file)
        jdbc.update(
            "INSERT INTO evidence.deletion_log (document_id, entrance_id, entity_ref, kind, content_hash, reason, retention_until, period, basis, basis_hash, law_version, engine_version) " +
                "VALUES (?, ?, 'x', 'CONSTATIVE_PROTOCOL', ?, 'x', current_date, 'x', 'x', repeat('0', 64), '1.3', '0')",
            c.id, c.entranceId, sha256(file),
        )
        assertThatThrownBy {
            EntranceScope.within(EntranceScope.of(c.entranceId)) {
                jdbc.update(
                    "WITH gone AS (DELETE FROM evidence.document WHERE id = ? RETURNING content_hash) " +
                        "DELETE FROM evidence.blob b USING gone WHERE b.content_hash = gone.content_hash",
                    c.id,
                )
            }
        }.isInstanceOf(DataAccessException::class.java).hasMessageContaining("neither changed nor removed")
        assertThat(blobs(file)).isEqualTo(1)
    }

    @Test
    fun `PM-DOC-001 retention still removes a legacy file no document names any more`() {
        val legacy = legacyProtocol()
        assertThat(retain(legacy, EntranceScope.System("the night's retention pass, in a test")).second).isEqualTo(1)
        assertThat(blobs(legacy.file)).isZero()
    }
}
