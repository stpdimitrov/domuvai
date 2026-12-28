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
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.kernel.toSofiaDate
import zues.law.Constant
import zues.law.ENGINE_VERSION
import zues.law.documentRetentionCode
import java.time.LocalDate
import java.util.UUID

/** The retention pass against the real schema: what it deletes, what it logs first, and what it keeps (PM-DOC-005). */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class DocumentRetentionIT {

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
    @Autowired lateinit var retention: RetentionPass
    @Autowired lateinit var transactions: TransactionTemplate

    private fun created(path: String, body: String, field: String) = UUID.fromString(
        json.readTree(
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated).andReturn().response.contentAsString,
        ).get(field).asText(),
    )

    private fun entrance() = created("/api/registry/entrances", """{"address":"ул. Раковски 1","label":"А","managementForm":"GA"}""", "entranceId")
    private fun party(entranceId: UUID) = created("/api/registry/parties", """{"entranceId":"$entranceId","fullName":"Мария Иванова"}""", "partyId")
    private val paper = PaperOriginal("архивът в стаята на УС", "председателят на УС")

    /** Protocols are kept 12 months in this test's law; every other kind has no period. */
    private val periods = RetentionPeriods { kind, _ ->
        if (kind == DocumentKind.PROTOCOL) Constant(documentRetentionCode("PROTOCOL"), "12", "2009-01-01", "a test's source", false, rule = "PM-DOC-005") else null
    }

    private fun pass(entranceId: UUID, on: LocalDate) = transactions.execute { retention.pass(entranceId, on, periods) }!!

    @Test
    fun `PM-DOC-005 a document past its kind's retention is deleted with a log row, a kind with none is kept`() {
        val entranceId = entrance()
        val author = party(entranceId)
        val entity = "assembly:${UUID.randomUUID()}"
        val shared = "споделен файл ${UUID.randomUUID()}".toByteArray()
        val first = documents.store(StoreDocument(entranceId, entity, "PROTOCOL", "application/pdf", "първи ${UUID.randomUUID()}".toByteArray(), author, paper))
        val second = documents.store(StoreDocument(entranceId, entity, "PROTOCOL", "application/pdf", shared, author, paper, supersedes = first.id))
        val held = documents.store(StoreDocument(entranceId, "assembly:${UUID.randomUUID()}", "PROTOCOL", "application/pdf", "задържан ${UUID.randomUUID()}".toByteArray(), author, paper))
        val notice = documents.store(StoreDocument(entranceId, "assembly:${UUID.randomUUID()}", "NOTICE", "application/pdf", shared, author))
        val storedOn = LocalDate.parse(toSofiaDate(first.storedAt))
        documents.markForDeletion(entranceId, held.id, storedOn.plusYears(5))   // a contractual period beyond the law's

        // before the period ends: each protocol is marked with its day, nothing goes
        assertThat(pass(entranceId, storedOn.plusMonths(12).minusDays(1))).isEqualTo(2 to 0)
        assertThat(documents.find(entranceId, first.id)!!.retentionUntil).isEqualTo(storedOn.plusMonths(12))
        assertThat(documents.find(entranceId, held.id)!!.retentionUntil).isEqualTo(storedOn.plusYears(5))   // its mark is kept
        assertThat(documents.find(entranceId, notice.id)!!.retentionUntil).isNull()                         // no period, no mark

        // on the day it ends: the whole line goes, latest version first; the held protocol and the notice stay
        assertThat(pass(entranceId, storedOn.plusMonths(12))).isEqualTo(0 to 2)
        assertThat(documents.find(entranceId, first.id)).isNull()
        assertThat(documents.find(entranceId, second.id)).isNull()
        assertThat(documents.find(entranceId, held.id)).isNotNull()
        assertThat(documents.content(entranceId, notice.id)).isEqualTo(shared)                               // bytes another document names are kept
        // the entrance's sealed copies: the file no document names is gone, the one the notice names is kept (PM-SEC-010)
        val sealed = "SELECT count(*) FROM evidence.sealed_blob WHERE entrance_id = ? AND content_hash = ?"
        assertThat(jdbc.queryForObject(sealed, Int::class.java, entranceId, first.contentHash)).isZero()
        assertThat(jdbc.queryForObject(sealed, Int::class.java, entranceId, notice.contentHash)).isEqualTo(1)

        val logged = jdbc.queryForList(
            "SELECT document_id, kind, content_hash, deleted_by, retention_until, period, basis, basis_hash, engine_version FROM evidence.deletion_log WHERE entrance_id = ? ORDER BY deleted_at, document_id",
            entranceId,
        )
        assertThat(logged.map { it["document_id"] }).containsExactlyInAnyOrder(first.id, second.id)
        logged.forEach { row ->
            assertThat(row["deleted_by"]).isNull()
            assertThat(row["kind"]).isEqualTo("PROTOCOL")
            assertThat((row["retention_until"] as java.sql.Date).toLocalDate()).isEqualTo(storedOn.plusMonths(12))
            assertThat(row["period"] as String).contains("DOCUMENT_RETENTION_PROTOCOL_MONTHS 12")
            assertThat(row["basis"] as String).contains("PM-DOC-005", row["document_id"].toString())
            assertThat(row["basis_hash"]).isEqualTo(jdbc.queryForObject("SELECT encode(sha256(convert_to(?, 'UTF8')), 'hex')", String::class.java, row["basis"]))
            assertThat(row["engine_version"]).isEqualTo(ENGINE_VERSION)
        }
    }

    @Test
    fun `PM-DOC-005 the database lets no document or its bytes go before a log row names it`() {
        val entranceId = entrance()
        val stored = documents.store(StoreDocument(entranceId, "assembly:${UUID.randomUUID()}", "PROTOCOL", "application/pdf", "без лог ${UUID.randomUUID()}".toByteArray(), party(entranceId), paper))
        assertThatThrownBy { jdbc.update("DELETE FROM evidence.document WHERE id = ?", stored.id) }
            .isInstanceOf(DataAccessException::class.java).hasMessageContaining("until its deletion is logged")
        assertThatThrownBy { jdbc.update("DELETE FROM evidence.sealed_blob WHERE content_hash = ?", stored.contentHash) }
            .isInstanceOf(DataAccessException::class.java).hasMessageContaining("while a document names it")
        // a row for the pass carries its basis: none is refused
        assertThatThrownBy {
            jdbc.update(
                "INSERT INTO evidence.deletion_log (document_id, entrance_id, entity_ref, kind, content_hash, reason, basis_hash, law_version, engine_version) " +
                    "VALUES (?, ?, ?, 'PROTOCOL', ?, 'x', repeat('0', 64), '1.3', '0')",
                stored.id, entranceId, stored.entityRef, stored.contentHash,
            )
        }.isInstanceOf(DataAccessException::class.java).hasMessageContaining("deletion_log_someone_or_its_basis")
        assertThat(documents.find(entranceId, stored.id)).isEqualTo(stored)
    }

    private fun sealedCopies(hash: String): List<UUID> =
        jdbc.queryForList("SELECT entrance_id FROM evidence.sealed_blob WHERE content_hash = ?", UUID::class.java, hash)

    @Test
    fun `PM-DOC-005 one entrance's retention removes its own sealed copy and keeps another entrance's copy of the same file`() {
        val a = entrance()
        val b = entrance()
        val file = "общ файл ${UUID.randomUUID()}".toByteArray()
        val inA = documents.store(StoreDocument(a, "assembly:${UUID.randomUUID()}", "PROTOCOL", "application/pdf", file, party(a), paper))
        val inB = documents.store(StoreDocument(b, "assembly:${UUID.randomUUID()}", "PROTOCOL", "application/pdf", file, party(b), paper))
        assertThat(sealedCopies(inA.contentHash)).containsExactlyInAnyOrder(a, b)

        val day = LocalDate.parse(toSofiaDate(inA.storedAt)).plusMonths(12)
        pass(a, day.minusDays(1))                                             // marks it
        assertThat(pass(a, day)).isEqualTo(0 to 1)
        assertThat(documents.find(a, inA.id)).isNull()
        assertThat(sealedCopies(inA.contentHash)).containsExactly(b)          // A's copy gone while B still holds the file
        assertThat(documents.content(b, inB.id)).isEqualTo(file)
    }

    @Test
    fun `PM-DOC-001 an upload that finds its entrance's copy and the retention delete of that copy take turns - the document keeps its bytes`() {
        val e = entrance()
        val author = party(e)
        val file = "в надпревара ${UUID.randomUUID()}".toByteArray()
        val old = documents.store(StoreDocument(e, "assembly:${UUID.randomUUID()}", "PROTOCOL", "application/pdf", file, author, paper))
        val day = LocalDate.parse(toSofiaDate(old.storedAt)).plusMonths(12)
        pass(e, day.minusDays(1))
        val system = EntranceScope.System("test: two transactions on one file")
        val stored = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            // the upload: its document written and its entrance's copy found, not yet committed
            val upload = pool.submit<StoredDocument> {
                EntranceScope.within(system) {
                    transactions.execute {
                        documents.store(StoreDocument(e, "assembly:${UUID.randomUUID()}", "NOTICE", "application/pdf", file, author))
                            .also { stored.countDown(); release.await() }
                    }!!
                }
            }
            assertThat(stored.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue()
            // the retention pass deletes the old document and would delete the copy the upload counts on: it waits
            val retention = pool.submit<Pair<Int, Int>> { EntranceScope.within(system) { pass(e, day) } }
            assertThatThrownBy { retention.get(2, java.util.concurrent.TimeUnit.SECONDS) }.isInstanceOf(java.util.concurrent.TimeoutException::class.java)
            release.countDown()
            val notice = upload.get(30, java.util.concurrent.TimeUnit.SECONDS)
            assertThat(retention.get(30, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(0 to 1)
            assertThat(documents.find(e, old.id)).isNull()
            assertThat(sealedCopies(old.contentHash)).containsExactly(e)      // kept: the upload's document names it
            assertThat(documents.content(e, notice.id)).isEqualTo(file)
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }
}
