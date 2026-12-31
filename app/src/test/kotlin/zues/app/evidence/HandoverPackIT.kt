package zues.app.evidence

import zues.app.opened
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.FieldCipher
import zues.app.SealedValueRefused
import zues.app.SharedPostgres
import zues.app.identity_org.Logins
import zues.app.registry.ContractClauseSubject
import zues.app.registry.ManagementContract
import zues.app.registry.ManagementContractClause
import zues.app.registry.ManagementContractClauseRepository
import zues.app.registry.ManagementContractRepository
import zues.app.registry.OwnershipService
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegisterParty
import zues.app.registry.RegisterUnit
import zues.app.registry.RegistryHandover
import zues.app.registry.RegistryService
import zues.kernel.toSofiaDate
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.util.HexFormat
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * The handover pack end to end against real PostgreSQL (Rule: PM-PMC-010): one call exports every part through each
 * module's own reads, the pack is stored with its manifest and hashes, and the trail says who exported it and when.
 * Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class HandoverPackIT {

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
    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var ownership: OwnershipService
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var logins: Logins
    @Autowired lateinit var cipher: FieldCipher
    @Autowired lateinit var documents: Documents
    @Autowired lateinit var contracts: ManagementContractRepository
    @Autowired lateinit var clauses: ManagementContractClauseRepository

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    private fun MockHttpServletRequestBuilder.by(subject: String) = with(jwt().jwt { it.subject(subject).issuer(realm) })

    private fun mandate(entrance: UUID, body: String, party: UUID, from: LocalDate, to: LocalDate) = jdbc.update(
        "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, ?, ?, ?, ?)",
        UUID.randomUUID(), entrance, body, party, from, to,
    )

    private class Fixture(val entrance: UUID, val manager: UUID, val firm: UUID)

    /**
     * An entrance with one flat, its new manager in office — and the firm it is leaving, whose manager's mandate ended yesterday:
     * the departing firm holds no role, and nothing it says or is owed can stand between the entrance and its records.
     */
    private fun entrance(): Fixture {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 3", "А", "GA")).entranceId
        registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000")))
        val tag = UUID.randomUUID().toString().take(8)
        val manager = ownership.registerParty(RegisterParty(entrance, "Мария Иванова")).also { logins.tie(realm, "manager-$tag", it) }
        val firm = ownership.registerParty(RegisterParty(entrance, "Управител ЕООД")).also { logins.tie(realm, "firm-$tag", it) }
        mandate(entrance, "BM", firm, today.minusYears(2), today.minusDays(1))      // the firm's manager, until yesterday
        mandate(entrance, "BM", manager, today, today.plusYears(1))
        return Fixture(entrance, manager, firm)
    }

    private fun subject(party: UUID) = jdbc.queryForObject("SELECT subject FROM identity_org.login WHERE party_id = ? AND issuer = ?", String::class.java, party, realm)!!

    private fun sha(bytes: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    /** The archive as stored, read raw — sealed, with the hash of those bytes beside it. */
    private fun stored(entrance: UUID): Pair<ByteArray, String> = jdbc.queryForObject(
        "SELECT archive_sealed, stored_hash FROM evidence.handover_pack WHERE entrance_id = ? AND archive IS NULL", { rs, _ -> rs.getBytes(1) to rs.getString(2) }, entrance,
    )!!

    private fun export(f: Fixture) = mvc.perform(post("/api/evidence/entrances/${f.entrance}/handover-packs").by(subject(f.manager)))
        .andExpect(status().isCreated).andReturn().response.contentAsByteArray

    private fun unzipped(archive: ByteArray) =
        ZipInputStream(ByteArrayInputStream(archive)).use { zip -> generateSequence { zip.nextEntry }.associate { it.name to zip.readAllBytes() } }

    /** A signed certificate whose validation report names the signer. */
    private fun signed(f: Fixture, report: ByteArray): StoredDocument = EntranceScope.within(EntranceScope.of(f.entrance)) {
        documents.store(
            StoreDocument(
                f.entrance, "entrance:${f.entrance}", "CERTIFICATE", "application/pdf", "удостоверение".toByteArray(), f.manager,
                signatureReport = SignatureReport("Валидатор ООД", Instant.now(), "TOTAL-PASSED", "application/xml", report),
            ),
        )
    }

    @Test
    fun `PM-SEC-010 a new handover pack stores no plaintext name`() {
        val f = entrance()
        val report = "<signer>Мария Иванова</signer>".toByteArray()
        val document = signed(f, report)
        val download = export(f)
        assertThat(unzipped(download)["documents/documents/${document.id}.signature-report"]).isEqualTo(report)

        val (sealed, hash) = stored(f.entrance)
        assertThat(String(sealed, Charsets.ISO_8859_1)).doesNotStartWith("PK").doesNotContain("manifest.json", "signature-report")
        assertThat(String(sealed, Charsets.UTF_8)).doesNotContain("Мария")
        assertThat(hash).isEqualTo(sha(sealed))
        // the hash the console shows is that of the ZIP downloaded (PM-PMC-010)
        val contentHash = jdbc.queryForObject("SELECT content_hash FROM evidence.handover_pack WHERE entrance_id = ?", String::class.java, f.entrance)
        assertThat(contentHash).isEqualTo(sha(download))
        // the report's own bytes are sealed too, its hash still that of the report as issued (PM-DOC-008)
        val row = jdbc.queryForMap("SELECT signature_report, signature_report_sealed, signature_report_hash FROM evidence.document WHERE id = ?", document.id)
        assertThat(row["signature_report"]).isNull()
        assertThat(String(row["signature_report_sealed"] as ByteArray, Charsets.UTF_8)).doesNotContain("Мария", "signer")
        assertThat(row["signature_report_hash"]).isEqualTo(sha(report))
    }

    @Test
    fun `PM-SEC-010 the handover pack still exports the same content`() {
        val f = entrance()
        val report = "<signer>Мария Иванова</signer>".toByteArray()
        val document = signed(f, report)
        val download = export(f)
        val opened = EntranceScope.within(EntranceScope.of(f.entrance)) { cipher.openBytes(f.entrance, HANDOVER_ARCHIVE, stored(f.entrance).first) }
        assertThat(opened).isEqualTo(download)
        val files = unzipped(download)
        assertThat(files.getValue("documents/documents/${document.id}.signature-report")).isEqualTo(report)
        assertThat(String(files.getValue("book/book.json"))).contains("ап. 1")
        // every file is still the one the manifest hashes
        val manifest = jdbc.queryForObject("SELECT basis::text FROM evidence.handover_pack WHERE entrance_id = ?", String::class.java, f.entrance)!!
        assertThat(files.getValue("manifest.json")).isEqualTo(manifest.toByteArray())
        files.filterKeys { it != "manifest.json" }.values.forEach { assertThat(manifest).contains(sha(it)) }
    }

    @Test
    fun `PM-SEC-010 neither the sealed archive nor the sealed report opens under another entrance`() {
        val a = entrance()
        val b = entrance()
        val document = signed(a, "<signer>Мария Иванова</signer>".toByteArray())
        export(a)
        val archive = stored(a.entrance).first
        val report = jdbc.queryForObject("SELECT signature_report_sealed FROM evidence.document WHERE id = ?", ByteArray::class.java, document.id)!!
        EntranceScope.within(EntranceScope.of(b.entrance)) {
            assertThatThrownBy { cipher.openBytes(b.entrance, HANDOVER_ARCHIVE, archive) }.isInstanceOf(SealedValueRefused::class.java)
            assertThatThrownBy { cipher.openBytes(b.entrance, SIGNATURE_REPORT, report) }.isInstanceOf(SealedValueRefused::class.java)
            // and A's key is not used under B's scope
            assertThatThrownBy { cipher.openBytes(a.entrance, HANDOVER_ARCHIVE, archive) }.hasMessageContaining("outside this work's scope")
        }
    }

    @Test
    fun `PM-PMC-010 one call exports the complete pack and the audit trail records what was handed over, by whom and when`() {
        val f = entrance()
        val result = mvc.perform(post("/api/evidence/entrances/${f.entrance}/handover-packs").by(subject(f.manager)))
            .andExpect(status().isCreated).andExpect(header().string("Content-Type", "application/zip")).andReturn()
        val archive = result.response.contentAsByteArray
        val files = ZipInputStream(ByteArrayInputStream(archive)).use { zip -> generateSequence { zip.nextEntry }.associate { it.name to zip.readAllBytes() } }

        assertThat(files.keys).contains(
            "book/book.json", "protocols/decisions.json", "ledgers/journal.json", "fund_balance/fund.json",
            "contracts/firm-contract.json", "contracts/management-contracts.json", "contracts/management-contract-clauses.json",
            "compliance_history/filing-tasks.json", "compliance_history/deviations.json", "manifest.json",
        )
        assertThat(String(files.getValue("book/book.json"))).contains("ап. 1")

        val row = jdbc.queryForMap("SELECT * FROM evidence.handover_pack WHERE entrance_id = ?", f.entrance)
        assertThat(row["id"].toString()).isEqualTo(result.response.getHeader("X-Handover-Pack-Id"))
        assertThat(row["exported_by"]).isEqualTo(f.manager)
        assertThat(row["on_date"].toString()).isEqualTo(today.toString())
        assertThat(row["content_hash"]).isEqualTo(sha(archive))
        assertThat(row["basis_hash"]).isEqualTo(sha(files.getValue("manifest.json")))
        assertThat(row["law_version"]).isNotNull(); assertThat(row["engine_version"]).isNotNull()
        // the book's own log enters this read of it, as every read (PM-BOOK-007)
        assertThat(jdbc.queryForList("SELECT purpose_sealed FROM registry.book_access WHERE entrance_id = ? AND actor = ?", f.entrance, f.manager)
            .map { cipher.opened(f.entrance, it)["purpose_sealed"] })
            .contains(RegistryHandover.PURPOSE)

        mvc.perform(get("/api/evidence/entrances/${f.entrance}/handover-packs").by(subject(f.manager)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].exportedBy").value(f.manager.toString()))
            .andExpect(jsonPath("$[0].contentHash").value(sha(archive)))
            .andExpect(jsonPath("$[0].manifest[?(@.path == 'book/book.json')].sha256").value(sha(files.getValue("book/book.json"))))

        // what was handed over stays as it was
        assertThatThrownBy { jdbc.update("UPDATE evidence.handover_pack SET on_date = on_date - 1 WHERE entrance_id = ?", f.entrance) }
            .hasStackTraceContaining("neither changed nor removed")
    }

    @Test
    fun `PM-PMC-010 the pack hands over the recorded clauses of each contract record`() {
        val f = entrance()
        EntranceScope.within(EntranceScope.of(f.entrance)) {
            val contract = contracts.insert(
                ManagementContract(
                    UUID.randomUUID(), f.entrance, "нот. акт № 5", today.minusYears(1), null, null, UUID.randomUUID(), "a".repeat(64),
                    null, null, null, Instant.now(),
                ),
            )
            clauses.insert(
                ManagementContractClause(
                    UUID.randomUUID(), f.entrance, contract.id, "чл. 7", ContractClauseSubject.CHARGE_AMOUNT, "вноска за поддръжка",
                    null, null, Instant.now(),
                ),
            )
        }
        val handed = unzipped(export(f)).getValue("contracts/management-contract-clauses.json")
        assertThat(String(handed)).contains("чл. 7", "вноска за поддръжка", "CHARGE_AMOUNT")
    }

    @Test
    fun `PM-PMC-010 the departing firm's ended mandate blocks nothing, and one who may not read every part is refused with nothing stored`() {
        val f = entrance()
        mvc.perform(post("/api/evidence/entrances/${f.entrance}/handover-packs").by(subject(f.firm)))
            .andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-BOOK-006"))
        assertThat(jdbc.queryForObject("SELECT count(*) FROM evidence.handover_pack WHERE entrance_id = ?", Long::class.java, f.entrance)).isZero()

        mvc.perform(post("/api/evidence/entrances/${f.entrance}/handover-packs").by(subject(f.manager))).andExpect(status().isCreated)
        mvc.perform(post("/api/evidence/entrances/${f.entrance}/handover-packs").by(subject(f.manager))).andExpect(status().isCreated)   // as often as asked
        assertThat(jdbc.queryForObject("SELECT count(*) FROM evidence.handover_pack WHERE entrance_id = ?", Long::class.java, f.entrance)).isEqualTo(2)
    }
}
