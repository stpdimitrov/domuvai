package zues.app.evidence

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SealedValueRefused
import zues.app.SharedPostgres
import zues.app.registry.OwnershipService
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegisterParty
import zues.app.registry.RegistryService
import java.util.UUID

/**
 * Row-level security on the evidence schema (RLS-07; ADR-002 §2, ADR-003 point 4), against real PostgreSQL: an
 * entrance's documents, their bytes and its deletion log are invisible to another entrance's scope and to no scope at
 * all, and a row naming another entrance is refused. The documents are stored through [Documents] in the entrance's own
 * scope, as a request does. The login is the container's superuser. Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
class EvidenceIsolationIT {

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

    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var ownership: OwnershipService
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var documents: Documents
    @Autowired lateinit var cipher: zues.app.FieldCipher

    private class Entrance(val id: UUID, val author: UUID, val document: StoredDocument)

    private val paper = PaperOriginal("архивът в стаята на УС", "председателят на УС")

    /** An entrance with a row in every evidence table: a document stored in its own scope, a deletion logged, a pack exported, a case file exported, a protocol drawn and signed. */
    private fun entranceWithEvidence(bytes: ByteArray = "протокол ${UUID.randomUUID()}".toByteArray()): Entrance {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Раковски 1", "А", "GA")).entranceId
        val author = ownership.registerParty(RegisterParty(entrance, "Мария Иванова"))
        val document = EntranceScope.within(EntranceScope.of(entrance)) {
            documents.store(
                StoreDocument(
                    entrance, "assembly:${UUID.randomUUID()}", "PROTOCOL", "application/pdf", bytes, author, paper,
                    signatureReport = SignatureReport("Валидатор ООД", java.time.Instant.parse("2026-10-22T14:00:00Z"), "TOTAL-PASSED", "application/xml", bytes),
                ),
            )
        }
        jdbc.update(
            "INSERT INTO evidence.deletion_log (document_id, entrance_id, entity_ref, kind, content_hash, deleted_by, reason, basis, basis_hash, law_version, engine_version) " +
                "VALUES (?, ?, ?, 'PROTOCOL', ?, ?, 'изтекъл срок', '{}', repeat('0', 64), '1.3', '0')",
            UUID.randomUUID(), entrance, document.entityRef, document.contentHash, author,
        )
        // a handover pack exported (PM-PMC-010): the stored bytes' hash is checked by the table, so it is theirs
        jdbc.update(
            "INSERT INTO evidence.handover_pack (id, entrance_id, on_date, exported_by, manifest, basis, basis_hash, law_version, engine_version, content_hash, stored_hash, archive_sealed) " +
                "VALUES (?, ?, current_date, ?, '[]', '{}', repeat('0', 64), '1.3', '0', encode(sha256(?), 'hex'), encode(sha256(?), 'hex'), ?)",
            UUID.randomUUID(), entrance, author, bytes, bytes, bytes,
        )
        // a case file exported (PM-DOC-006): its entry in the access log (PM-SEC-004)
        jdbc.update(
            "INSERT INTO evidence.case_file_export (id, entrance_id, matter, entity_ref, exported_by, rule_id, document_ids, index_hash, content_hash) " +
                "VALUES (?, ?, 'ARREARS', ?, ?, 'PM-MNT-001', ARRAY[?]::uuid[], repeat('0', 64), repeat('0', 64))",
            UUID.randomUUID(), entrance, document.entityRef, author, document.id,
        )
        // a constative protocol drawn and signed (PM-DOC-003)
        jdbc.update(
            "INSERT INTO evidence.constative_protocol (document_id, content_hash, entrance_id, violation_id, executive, board_members, manager_party, owners_or_users, drawn_on, drawn_by, recorded_at) " +
                "VALUES (?, ?, ?, ?, 'MANAGER', '{}', ?, 2, current_date, ?, now())",
            document.id, document.contentHash, entrance, UUID.randomUUID(), author, author,
        )
        jdbc.update(
            "INSERT INTO evidence.constative_protocol_signature (document_id, entrance_id, party_id, capacity, signed_hash, signed_at) VALUES (?, ?, ?, 'MANAGER', ?, now())",
            document.id, entrance, author, document.contentHash,
        )
        // what the one-off sealing command emptied (PM-SEC-004): ids and hashes only
        jdbc.update(
            "INSERT INTO evidence.plaintext_purge_log (id, run_id, run_at, entrance_id, what, row_id, content_hash, columns) " +
                "VALUES (?, ?, now(), ?, 'evidence.document', ?, ?, ARRAY['paper_custodian'])",
            UUID.randomUUID(), UUID.randomUUID(), entrance, document.id, document.contentHash,
        )
        return Entrance(entrance, author, document)
    }

    /** Every evidence table that carries entrance_id — read from the catalogue, so a table added later is in. */
    private fun scopedTables(): List<String> = jdbc.queryForList(
        """SELECT format('%I.%I', c.table_schema, c.table_name) FROM information_schema.columns c
             JOIN information_schema.tables t ON t.table_schema = c.table_schema AND t.table_name = c.table_name
            WHERE c.table_schema = 'evidence' AND c.column_name = 'entrance_id' AND t.table_type = 'BASE TABLE'""",
        String::class.java,
    )

    private fun blobs(): List<String> = jdbc.queryForList("SELECT content_hash FROM evidence.sealed_blob", String::class.java)

    @Test
    fun `PM-PMC-007 every evidence table is under a forced policy, and A's scope reads none of B's rows - zero, not filtered in code`() {
        val a = entranceWithEvidence()
        val b = entranceWithEvidence()
        val tables = scopedTables()
        val bare = jdbc.queryForList(
            """SELECT c.relname::text FROM pg_class c WHERE c.relnamespace = 'evidence'::regnamespace AND c.relkind = 'r'
                 AND NOT (c.relrowsecurity AND c.relforcerowsecurity AND EXISTS (SELECT 1 FROM pg_policy p WHERE p.polrelid = c.oid))""",
            String::class.java,
        )
        assertThat(tables).containsExactlyInAnyOrder("evidence.document", "evidence.deletion_log", "evidence.handover_pack", "evidence.case_file_export", "evidence.sealed_blob",
            "evidence.constative_protocol", "evidence.constative_protocol_signature", "evidence.plaintext_purge_log",
        )
        assertThat(bare).describedAs("every evidence table is under a policy: blob through its documents").isEmpty()

        EntranceScope.within(EntranceScope.of(a.id)) {
            tables.forEach { table ->
                val seen = jdbc.queryForList("SELECT DISTINCT entrance_id FROM $table", UUID::class.java)   // no WHERE: the database chooses
                assertThat(seen).describedAs(table).containsExactly(a.id)
            }
            assertThat(blobs()).contains(a.document.contentHash).doesNotContain(b.document.contentHash)
            // The same through evidence's own reads: asked for B's document under A's scope, the database hands over none
            assertThat(documents.find(b.id, b.document.id)).isNull()
            assertThat(documents.content(b.id, b.document.id)).isNull()
            assertThat(documents.exportCaseFile(b.id, b.document.entityRef)).isEmpty()
            assertThat(documents.signatureReport(b.id, b.document.id)).isNull()
            assertThat(documents.find(a.id, a.document.id)).isEqualTo(a.document)
        }
    }

    @Test
    fun `PM-SEC-010 the same file in two entrances is sealed twice, each under its own key`() {
        val same = "един и същ файл ${UUID.randomUUID()}".toByteArray()
        val a = entranceWithEvidence(same)
        val b = entranceWithEvidence(same)
        assertThat(b.document.contentHash).isEqualTo(a.document.contentHash)
        val rows = jdbc.queryForList("SELECT entrance_id, bytes_sealed FROM evidence.sealed_blob WHERE content_hash = ?", a.document.contentHash)
        assertThat(rows.map { it["entrance_id"] }).containsExactlyInAnyOrder(a.id, b.id)
        val (inA, inB) = listOf(a.id, b.id).map { id -> rows.single { it["entrance_id"] == id }["bytes_sealed"] as ByteArray }
        assertThat(inA).isNotEqualTo(inB)
        // each opens under its own entrance's key only: A's copy, read as B's, is refused
        assertThatThrownBy { EntranceScope.within(EntranceScope.of(b.id)) { cipher.openBytes(b.id, UPLOADED_FILE, inA) } }.isInstanceOf(SealedValueRefused::class.java)
        EntranceScope.within(EntranceScope.of(b.id)) {
            assertThat(documents.content(b.id, b.document.id)).isEqualTo(same)
            assertThat(documents.find(a.id, a.document.id)).isNull()
            assertThat(blobs()).containsOnlyOnce(a.document.contentHash)        // B's scope sees B's copy, not A's
        }
    }

    @Test
    fun `PM-PMC-008 an evidence row naming entrance B, written under A's scope, is refused by the database`() {
        val a = entranceWithEvidence()
        val b = entranceWithEvidence()
        EntranceScope.within(EntranceScope.of(a.id)) {
            assertThatThrownBy {
                documents.store(StoreDocument(b.id, "assembly:${UUID.randomUUID()}", "NOTICE", "application/pdf", "чужд".toByteArray(), b.author))
            }.hasStackTraceContaining("violates row-level security policy")
            assertThatThrownBy {
                jdbc.update(
                    "INSERT INTO evidence.deletion_log (document_id, entrance_id, entity_ref, kind, content_hash, deleted_by, reason, basis, basis_hash, law_version, engine_version) " +
                        "VALUES (?, ?, ?, 'PROTOCOL', ?, ?, 'x', '{}', repeat('0', 64), '1.3', '0')",
                    UUID.randomUUID(), b.id, b.document.entityRef, b.document.contentHash, b.author,
                )
            }.hasStackTraceContaining("violates row-level security policy")
            // B's retention mark is out of A's reach: the update meets no row
            documents.markForDeletion(b.id, b.document.id, java.time.LocalDate.of(2040, 1, 1))
        }
        assertThat(documents.find(b.id, b.document.id)!!.retentionUntil).isNull()
    }

    @Test
    fun `PM-SEC-001 a connection that names no entrance sees no evidence row at all, and keeps no bytes`() {
        val held = entranceWithEvidence()
        val tables = scopedTables()
        EntranceScope.within(EntranceScope.None) {
            tables.forEach { table ->
                assertThat(jdbc.queryForObject("SELECT count(*) FROM $table", Long::class.java)).describedAs(table).isZero()
            }
            val bytes = "без обхват".toByteArray()
            assertThatThrownBy {
                jdbc.update(
                    "INSERT INTO evidence.sealed_blob (entrance_id, content_hash, bytes_sealed, stored_hash) VALUES (?, encode(sha256(?), 'hex'), ?, encode(sha256(?), 'hex'))",
                    held.id, bytes, bytes, bytes,
                )
            }.hasStackTraceContaining("violates row-level security policy")
        }
        EntranceScope.within(EntranceScope.System("test: the rows are there")) {
            tables.forEach { table ->
                assertThat(jdbc.queryForObject("SELECT count(*) FROM $table", Long::class.java)).describedAs(table).isPositive()
            }
        }
    }
}
