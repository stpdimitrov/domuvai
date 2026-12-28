package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import zues.app.EntranceScope
import java.sql.DriverManager
import java.util.Base64
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.SharedPostgres
import zues.app.assembly.DecisionAnnouncement
import zues.app.assembly.GaDecisions
import zues.app.assembly.PostingAct
import zues.app.assembly.RecordedTally
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * A чл. 410 ГПК packet against real PostgreSQL (PM-DEBT-003, PM-DEBT-004): bill an owned unit, issue its packet under an
 * announced decision, pay the debt, and read the packet back as issued — the owner named from the book, the table and its
 * log append-only, the basis pinned; a decision with no announcement act refused, nothing stored. The assembly's port is
 * stubbed: its answer from the stored rows is `VotePersistenceIT`'s. Docker-gated — runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class EnforcementPacketIT {

    companion object {
        @JvmStatic
        val postgres = SharedPostgres.database()

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,app,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
        }
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var json: ObjectMapper
    @Autowired lateinit var tariffs: TariffVersions
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var toSeal: EnforcementPacketTextsToSeal
    @MockitoBean lateinit var decisions: GaDecisions
    @MockitoBean lateinit var floors: FundFloors     // not this IT's subject: no fund floor is checked (PM-FUND-002) — TariffVersionIT checks the law's

    private val announced = UUID.randomUUID().toString()
    private val paper = UUID.randomUUID().toString()

    @BeforeEach
    fun decisions() {
        whenever(decisions.passed(any(), any())).thenReturn(true)
        decisions.carriesSplitKeys()
        val tally = RecordedTally("PM-VOTE-002", "TOTAL", "GT", BigDecimal("50"), BigDecimal("100"), BigDecimal("100"), BigDecimal.ZERO, BigDecimal.ZERO, false, "h")
        val act = PostingAct(LocalDate.parse("2026-04-03"), "входа", UUID.randomUUID(), Instant.parse("2026-04-03T07:00:00Z"))
        whenever(decisions.announcement(any(), eq(announced))).thenReturn(DecisionAnnouncement(announced, "Вноска за управление", LocalDate.parse("2026-04-01"), tally, null, act))
        whenever(decisions.announcement(any(), eq(paper))).thenReturn(DecisionAnnouncement(paper, "Вноска", LocalDate.parse("2026-04-01"), null, "Протокол 1", null))
    }

    private fun created(path: String, body: String, field: String) = UUID.fromString(
        json.readTree(
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated).andReturn().response.contentAsString,
        ).get(field).asText(),
    )

    private fun issue(path: String, key: String, decisionId: String) =
        mvc.perform(post(path).header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content("""{"decisionId":"$decisionId"}"""))

    private data class Billed(val entranceId: UUID, val unitId: UUID, val owner: UUID) {
        val path = "/api/money/entrances/$entranceId/units/$unitId/enforcement-packets"
    }

    /** An entrance with one owned flat, billed for April 2026: something past due to claim. */
    private fun billed(): Billed {
        val entranceId = created("/api/registry/entrances", """{"address":"ул. Раковски 1","label":"А","managementForm":"GA"}""", "entranceId")
        val unitId = UUID.fromString(
            json.readTree(
                mvc.perform(
                    post("/api/registry/entrances/$entranceId/units").contentType(MediaType.APPLICATION_JSON)
                        .content("""{"units":[{"designation":"ап. 1","unitType":"FLAT","idealParts":"100.0000","separateEntrance":false}]}"""),
                ).andExpect(status().isCreated).andReturn().response.contentAsString,
            ).get("unitIds")[0].asText(),
        )
        val owner = created("/api/registry/parties", """{"entranceId":"$entranceId","fullName":"Иван Петров"}""", "partyId")
        mvc.perform(
            post("/api/registry/entrances/$entranceId/units/$unitId/titles").contentType(MediaType.APPLICATION_JSON)
                .content("""{"partyId":"$owner","titleRole":"OWN","share":"1","validFrom":"2025-01-01"}"""),
        ).andExpect(status().isCreated)
        mvc.perform(
            post("/api/money/entrances/$entranceId/charge-runs").contentType(MediaType.APPLICATION_JSON).content(
                json.writeValueAsString(
                    tariffs.adopted(entranceId, period = "2026-04", legalDate = "2026-04-01", lines = listOf(AdoptedLine("MANAGEMENT", "BY_IDEAL_PARTS", totalMinor = 10_000))),
                ),
            ),
        ).andExpect(status().isCreated)
        return Billed(entranceId, unitId, owner)
    }

    @Test
    fun `PM-DEBT-004 the packet is frozen at issue with its debtor and announcement, and refused without the announcement act`() {
        val (entranceId, unitId, owner) = billed()

        val path = "/api/money/entrances/$entranceId/units/$unitId/enforcement-packets"
        issue(path, "p-0", paper).andExpect(status().isConflict).andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("announcement")))
        val issued = json.readTree(
            issue(path, "p-1", announced).andExpect(status().isCreated)
                .andExpect(jsonPath("$.contents.claimMinor").value(10_000))
                .andExpect(jsonPath("$.contents.debtors[0].partyId").value(owner.toString()))
                .andExpect(jsonPath("$.contents.debtors[0].name").value("Иван Петров"))
                .andExpect(jsonPath("$.contents.announcement.postedOn").value("2026-04-03"))
                .andExpect(jsonPath("$.contents.tally.forParts").value("100"))
                .andReturn().response.contentAsString,
        )
        val id = issued.get("packetId").asText()
        issue(path, "p-1", announced).andExpect(status().isCreated).andExpect(jsonPath("$.packetId").value(id))

        // the debt is paid after the issue: the packet keeps its claim
        mvc.perform(
            post("/api/money/entrances/$entranceId/payments").header("Idempotency-Key", "pay-1").contentType(MediaType.APPLICATION_JSON)
                .content("""{"unitId":"$unitId","amountMinor":10000,"valueDate":"2026-05-20","receivedInto":"CASH"}"""),
        ).andExpect(status().isCreated)
        mvc.perform(get("$path/$id")).andExpect(status().isOk).andExpect(jsonPath("$.contents.claimMinor").value(10_000))
            .andExpect(jsonPath("$.basisHash").value(issued.get("basisHash").asText()))
        mvc.perform(get(path)).andExpect(jsonPath("$[0].packetId").value(id))
        issue(path, "p-2", announced).andExpect(status().isConflict)                    // nothing owed now: nothing to claim

        // append-only, and one packet stored: the refused ones left nothing
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM money.enforcement_packet WHERE unit_id = ?::uuid", Int::class.java, unitId))
        assertEquals(0, jdbc.update("UPDATE money.enforcement_packet SET claim_minor = 1 WHERE id = ?::uuid", id))
        assertEquals(0, jdbc.update("DELETE FROM money.enforcement_packet WHERE id = ?::uuid", id))
        assertEquals(0, jdbc.update("DELETE FROM money.enforcement_packet_log WHERE unit_id = ?::uuid", unitId))
        val acts = jdbc.queryForList("SELECT act FROM money.enforcement_packet_log WHERE unit_id = ?::uuid ORDER BY at, act", String::class.java, unitId)
        assertEquals(listOf("ISSUE", "READ", "READ", "READ"), acts)
        // ADR-001: the law and engine are pinned
        val pinned = jdbc.queryForMap("SELECT law_version, engine_version FROM money.enforcement_packet WHERE id = ?::uuid", id)
        assertEquals(CATALOGUE_VERSION, pinned["law_version"])
        assertEquals(ENGINE_VERSION, pinned["engine_version"])
    }

    private val words = "Вноска за управление"

    private fun <T> system(work: () -> T): T = EntranceScope.within(EntranceScope.System("test: the record"), work)

    private fun stored(id: UUID) = system { jdbc.queryForObject("SELECT to_jsonb(p)::text FROM money.enforcement_packet p WHERE id = ?", String::class.java, id)!! }

    private fun issued(of: Billed): UUID =
        UUID.fromString(json.readTree(issue(of.path, "p-1", announced).andExpect(status().isCreated).andReturn().response.contentAsString).get("packetId").asText())

    /** A packet as the engine before the cipher wrote it, beside [of]: the words in the hashed basis, no sealed column. */
    private fun legacy(of: UUID, hash: String? = null): Pair<UUID, String> = system {
        val id = UUID.randomUUID()
        val basis = jdbc.queryForObject("SELECT basis::text FROM money.enforcement_packet WHERE id = ?", String::class.java, of)!!
            .replace(Regex("\"textSealed\":\"[^\"]*\""), "\"text\":\"$words\"")
        jdbc.update(
            "INSERT INTO money.enforcement_packet (id, entrance_id, unit_id, decision_id, issued_on, claim_minor, basis, basis_hash, law_version, " +
                "engine_version, idempotency_key, issued_by) SELECT ?, entrance_id, unit_id, decision_id, issued_on, claim_minor, CAST(? AS json), ?, " +
                "law_version, '0.43.0', ?, issued_by FROM money.enforcement_packet WHERE id = ?",
            id, basis, hash ?: BasisJson.hash(basis), id.toString(), of,
        )
        id to basis
    }

    @Test
    fun `PM-SEC-010 a new decision text is stored sealed, never in plaintext`() {
        val b = billed()
        val id = issued(b)
        assertThat(stored(id)).contains("textSealed", "decision_text_sealed").doesNotContain(words)
        mvc.perform(get("${b.path}/$id")).andExpect(jsonPath("$.contents.decision.text").value(words))
        val row = system { jdbc.queryForMap("SELECT basis::text AS basis, basis_hash FROM money.enforcement_packet WHERE id = ?", id) }
        assertThat(row["basis_hash"]).isEqualTo(BasisJson.hash(row["basis"] as String))
        // the words and the sealed form are never both there, nor neither
        assertThatThrownBy {
            system {
                jdbc.update(
                    "INSERT INTO money.enforcement_packet SELECT (jsonb_populate_record(NULL::money.enforcement_packet, to_jsonb(p) || " +
                        "jsonb_build_object('id', gen_random_uuid(), 'idempotency_key', 'neither', 'decision_text_sealed', NULL))).* " +
                        "FROM money.enforcement_packet p WHERE id = ?", id,
                )
            }
        }.hasMessageContaining("enforcement_packet_text_one_way")
    }

    @Test
    fun `PM-SEC-010 sealing existing rows twice changes nothing`() {
        val b = billed()
        val sealedRow = issued(b)
        val (old, written) = legacy(sealedRow)
        val bytes = ByteArray(40)
        val other = "decode(repeat('00', 40), 'hex')"
        // the basis the sealing would store for those bytes: the one member replaced in the text as written
        val resealed = written.replace("\"text\":\"$words\"", "\"textSealed\":\"${Base64.getEncoder().encodeToString(bytes)}\"")
        assertThat(resealed).isNotEqualTo(written)
        val sealing = "UPDATE money.enforcement_packet SET decision_text_sealed = $other, basis = CAST(? AS json)"

        // the sealing's own shape with anything else changed beside it: refused
        system {
            for (beside in listOf("claim_minor = 1", "basis_hash = repeat('0', 64)", "engine_version = '0'")) {
                assertThat(jdbc.update("$sealing, $beside WHERE id = ?", resealed, old)).describedAs(beside).isZero()
            }
            val bases = mapOf(
                "another basis field" to resealed.replace("10000", "1"),
                "the same basis respaced" to "$resealed ",
                "another textSealed beside the decision's" to resealed.replaceFirst("{", "{\"textSealed\":\"AAAA\","),
            )
            for ((what, basis) in bases) {
                assertThat(basis).describedAs(what).isNotEqualTo(resealed)
                assertThat(jdbc.update("$sealing WHERE id = ?", basis, old)).describedAs(what).isZero()
            }
        }
        // no SYSTEM scope named: the trigger alone refuses it
        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { raw ->
            raw.prepareStatement("$sealing WHERE id = ?").use {
                it.setString(1, resealed)
                it.setObject(2, old)
                assertThat(it.executeUpdate()).isZero()
            }
        }

        assertThat(system { toSeal.sealExisting() }).isEqualTo(1)
        val once = stored(old)
        assertThat(once).contains("textSealed").doesNotContain(words)
        assertThat(system { toSeal.sealExisting() }).isZero()
        assertThat(stored(old)).isEqualTo(once)
        mvc.perform(get("${b.path}/$old")).andExpect(jsonPath("$.contents.decision.text").value(words))
            .andExpect(jsonPath("$.basisHash").value(BasisJson.hash(written)))   // the hash is still the one written
        assertThat(system { jdbc.queryForObject("SELECT count(*) FROM money.plaintext_left_log WHERE row_id = ?", Int::class.java, old) }).isZero()

        // nor sealed again with other bytes, on a sealed row, nor removed, nor emptied
        system {
            for (id in listOf(old, sealedRow)) {
                val again = jdbc.queryForObject("SELECT basis::text FROM money.enforcement_packet WHERE id = ?", String::class.java, id)!!
                    .replace(Regex("\"textSealed\":\"[^\"]*\""), "\"textSealed\":\"${Base64.getEncoder().encodeToString(bytes)}\"")
                assertThat(jdbc.update("$sealing WHERE id = ?", again, id)).isZero()
                // a second textSealed put in front of a sealed basis, the column untouched: the hash would stop verifying
                val prepended = jdbc.queryForObject("SELECT basis::text FROM money.enforcement_packet WHERE id = ?", String::class.java, id)!!
                    .replaceFirst("{", "{\"textSealed\":\"AAAA\",")
                assertThat(jdbc.update("UPDATE money.enforcement_packet SET basis = CAST(? AS json) WHERE id = ?", prepended, id))
                    .describedAs("prepended").isZero()
                assertThat(jdbc.update("DELETE FROM money.enforcement_packet WHERE id = ?", id)).isZero()
            }
            assertThatThrownBy { jdbc.execute("TRUNCATE money.enforcement_packet CASCADE") }.hasStackTraceContaining("holds the packets issued")
        }
        assertThat(system { jdbc.queryForObject("SELECT count(*) FROM money.enforcement_packet WHERE unit_id = ?", Int::class.java, b.unitId) }).isEqualTo(2)
    }

    @Test
    fun `PM-SEC-010 a basis whose hash cannot be verified is left as written, its row recorded in the log`() {
        val b = billed()
        val (old, written) = legacy(issued(b), hash = "0".repeat(64))
        assertThat(system { toSeal.sealExisting() }).isZero()
        assertThat(system { toSeal.sealExisting() }).isZero()
        val row = system { jdbc.queryForMap("SELECT basis::text AS basis, decision_text_sealed FROM money.enforcement_packet WHERE id = ?", old) }
        assertThat(row["basis"]).isEqualTo(written)
        assertThat(row["decision_text_sealed"]).isNull()
        assertThat(system { jdbc.queryForList("SELECT what FROM money.plaintext_left_log WHERE row_id = ?", String::class.java, old) })
            .containsExactly("money.enforcement_packet.basis")
        mvc.perform(get("${b.path}/$old")).andExpect(jsonPath("$.contents.decision.text").value(words))   // still served
    }
}
