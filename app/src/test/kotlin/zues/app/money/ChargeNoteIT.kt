package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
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
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.SharedPostgres
import zues.app.assembly.GaDecisions
import java.util.UUID

/**
 * Credit and debit notes against real PostgreSQL (PM-FEE-015): bill a unit for April, correct the bill by notes, and see
 * the charge line untouched, the journal balanced and the debt lowered or raised. Docker-gated — runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class ChargeNoteIT {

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
    @Autowired lateinit var chargeLines: ChargeLineRepository
    @MockitoBean lateinit var decisions: GaDecisions
    @MockitoBean lateinit var floors: FundFloors     // not this IT's subject: no fund floor is checked (PM-FUND-002) — TariffVersionIT checks the law's

    @BeforeEach
    fun everyDecisionPassed() {
        whenever(decisions.passed(any(), any())).thenReturn(true)
        decisions.carriesSplitKeys()
    }

    /** An entrance with one unit (100%) billed 10 000 management for April; returns (entrance, its management line). */
    private fun billedLine(): Pair<UUID, ChargeLineRow> {
        val entrance = mvc.perform(
            post("/api/registry/entrances").contentType(MediaType.APPLICATION_JSON)
                .content("""{"address":"ул. Шипка 3","label":"Б","managementForm":"GA"}"""),
        ).andExpect(status().isCreated).andReturn().response.contentAsString
        val entranceId = UUID.fromString(json.readTree(entrance).get("entranceId").asText())
        val units = mvc.perform(
            post("/api/registry/entrances/$entranceId/units").contentType(MediaType.APPLICATION_JSON)
                .content("""{"units":[{"designation":"ап. 1","unitType":"FLAT","idealParts":"100.0000","separateEntrance":false}]}"""),
        ).andExpect(status().isCreated).andReturn().response.contentAsString
        val run = mvc.perform(
            post("/api/money/entrances/$entranceId/charge-runs").contentType(MediaType.APPLICATION_JSON).content(
                json.writeValueAsString(
                    tariffs.adopted(entranceId, period = "2026-04", legalDate = "2026-04-01", lines = listOf(AdoptedLine("MANAGEMENT", "BY_IDEAL_PARTS", totalMinor = 10_000))),
                ),
            ),
        ).andExpect(status().isCreated).andReturn().response.contentAsString
        val unitId = UUID.fromString(json.readTree(units).get("unitIds")[0].asText())
        val runId = UUID.fromString(json.readTree(run).get("chargeRunId").asText())
        return entranceId to chargeLines.findByChargeRunId(runId).single { it.unitId == unitId && it.component == "MANAGEMENT" }
    }

    private fun note(entranceId: UUID, key: String, lineId: UUID, kind: String, amountMinor: Long): ResultActions = mvc.perform(
        post("/api/money/entrances/$entranceId/charge-notes").header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
            .content("""{"chargeLineId":"$lineId","kind":"$kind","amountMinor":$amountMinor,"valueDate":"2026-05-05","reason":"грешна площ"}"""),
    )

    private fun owed(unitId: UUID): Long =
        jdbc.queryForObject("SELECT COALESCE(sum(amount_minor),0) FROM money.posting WHERE unit_id = ? AND account = 'RECEIVABLE'", Long::class.java, unitId)!!

    @Test
    fun `PM-FEE-015 an issued charge line can be neither updated nor deleted — it stands as issued`() {
        val (_, line) = billedLine()
        assertEquals(0, jdbc.update("UPDATE money.charge_line SET amount_minor = 1 WHERE id = ?", line.id))
        assertEquals(0, jdbc.update("DELETE FROM money.charge_line WHERE id = ?", line.id))
        assertEquals(line.amountMinor, chargeLines.findById(line.id).orElseThrow().amountMinor)
    }

    @Test
    fun `PM-FEE-015 a credit note and a debit note correct the charge in the journal, the charge line untouched`() {
        val (entranceId, line) = billedLine()
        val noteId = json.readTree(
            note(entranceId, "n-1", line.id, "CREDIT", 4_000).andExpect(status().isCreated)
                .andExpect(jsonPath("$.issuedMinor").value(10_000)).andExpect(jsonPath("$.correctedMinor").value(6_000))
                .andReturn().response.contentAsString,
        ).get("noteId").asText()
        note(entranceId, "n-1", line.id, "CREDIT", 4_000).andExpect(status().isCreated).andExpect(jsonPath("$.noteId").value(noteId))   // a retry posts nothing more
        assertEquals(6_000, owed(line.unitId))

        note(entranceId, "n-2", line.id, "DEBIT", 500).andExpect(status().isCreated).andExpect(jsonPath("$.correctedMinor").value(6_500))
        assertEquals(6_500, owed(line.unitId))
        note(entranceId, "n-3", line.id, "CREDIT", 6_501).andExpect(status().isConflict)                                // never past what stands
        note(entranceId, "n-1", line.id, "CREDIT", 1).andExpect(status().isConflict)                                    // the key is the first note's

        mvc.perform(get("/api/money/entrances/$entranceId/journal").param("from", "2026-05-05").param("to", "2026-05-05"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.journals.length()").value(2))
            .andExpect(jsonPath("$.journals[?(@.journalId == '$noteId')].source").value("CHARGE_NOTE"))
        assertEquals(10_000, chargeLines.findById(line.id).orElseThrow().amountMinor)

        // The statement names the line, so a note can be issued against it, and lists what was noted on it.
        val statement = json.readTree(mvc.perform(get("/api/money/units/${line.unitId}/statement")).andExpect(status().isOk).andReturn().response.contentAsString)
        val shown = statement.get("lines").single { it.get("chargeLineId").asText() == line.id.toString() }
        assertEquals(10_000, shown.get("amountMinor").asLong())
        assertEquals(6_500, shown.get("correctedMinor").asLong())
        assertEquals(setOf("CREDIT", "DEBIT"), shown.get("notes").map { it.get("kind").asText() }.toSet())
        assertEquals(
            1,
            jdbc.queryForObject(
                "SELECT count(*) FROM money.charge_note WHERE id = ?::uuid AND basis_hash <> '' AND law_version <> '' AND engine_version <> ''",
                Int::class.java, noteId,
            ),
        )
    }
}
