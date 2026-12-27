package zues.app.intake

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.util.UUID

/**
 * The go-live reproduction against real PostgreSQL (ADR-012 §7): each run of a real sheet through the dry-run is kept as
 * evidence — its hash, its per-unit diff, its versions — and the gate opens on the first one that reproduces to the cent.
 * Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class FeeSheetReproductionIT {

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
    @Autowired lateinit var gate: GoLiveGate

    private fun createEntrance(): UUID {
        val response = mvc.perform(
            post("/api/registry/entrances").contentType(MediaType.APPLICATION_JSON)
                .content("""{"address":"ул. Раковски 1","label":"А","managementForm":"GA"}"""),
        ).andExpect(status().isCreated).andReturn().response.contentAsString
        val entranceId = UUID.fromString(json.readTree(response).get("entranceId").asText())
        mvc.perform(
            post("/api/registry/entrances/$entranceId/units").contentType(MediaType.APPLICATION_JSON).content(
                """{"units":[{"designation":"ап. 1","unitType":"FLAT","idealParts":"60.0000","separateEntrance":false},
                             {"designation":"ап. 2","unitType":"FLAT","idealParts":"40.0000","separateEntrance":false}]}""",
            ),
        ).andExpect(status().isCreated)
        return entranceId
    }

    private fun csv(feeA: Long, feeB: Long) = "designation,ideal_parts,occupants,fee_minor\nап. 1,60.0000,2,$feeA\nап. 2,40.0000,1,$feeB"

    private fun body(sheet: String, totalMinor: Long = 10_000) = json.writeValueAsString(
        FeeSheetDryRunRequest(
            period = "2026-05", legalDate = "2026-05-01",
            lines = listOf(TariffInput("MAINTENANCE", "BY_IDEAL_PARTS", "GA-2026-1", totalMinor = totalMinor)),
            csv = sheet,
        ),
    )

    private fun body(feeA: Long, feeB: Long) = body(csv(feeA, feeB))

    private fun send(entranceId: UUID, body: String) =
        mvc.perform(post("/api/intake/entrances/$entranceId/fee-sheet/reproductions").contentType(MediaType.APPLICATION_JSON).content(body))

    private fun reproduce(entranceId: UUID, feeA: Long, feeB: Long) = send(entranceId, body(feeA, feeB))

    private fun open(e: UUID) = EntranceScope.within(EntranceScope.of(e)) { gate.reproducedFor(e) }

    private fun <T> system(work: () -> T): T = EntranceScope.within(EntranceScope.System("test: the reproductions as stored"), work)

    @Test
    fun `PM-FEE-014 a reproduced sheet is recorded with its hash, diff and versions`() {
        val entranceId = createEntrance()
        val id = reproduce(entranceId, 6000, 4000).andExpect(status().isCreated)
            .andExpect(jsonPath("$.report.reproduced").value(true))
            .andExpect(jsonPath("$.report.matched").value(2))
            .andExpect(jsonPath("$.sheetSha256").value(ReproductionBasis.sha256(csv(6000, 4000))))
            .andExpect(jsonPath("$.lawVersion").value(CATALOGUE_VERSION))
            .andExpect(jsonPath("$.engineVersion").value(ENGINE_VERSION))
            .andReturn().response.contentAsString.let { UUID.fromString(json.readTree(it).get("id").asText()) }

        val row = system { jdbc.queryForMap("SELECT * FROM intake.fee_sheet_reproduction WHERE id = ?", id) }
        assertThat(row["entrance_id"]).isEqualTo(entranceId)
        assertThat(row["sheet_sha256"]).isEqualTo(ReproductionBasis.sha256(csv(6000, 4000)))
        assertThat(row["reproduced"]).isEqualTo(true)
        assertThat(row["rows_parsed"]).isEqualTo(2)
        assertThat(row["law_version"]).isEqualTo(CATALOGUE_VERSION)
        assertThat(row["engine_version"]).isEqualTo(ENGINE_VERSION)
        val basis = system { jdbc.queryForObject("SELECT basis::text FROM intake.fee_sheet_reproduction WHERE id = ?", String::class.java, id) }!!
        assertThat(json.readTree(basis).get("sheetSha256").asText()).isEqualTo(row["sheet_sha256"])
        assertThat(row["basis_hash"]).isEqualTo(ReproductionBasis.sha256(ReproductionBasis.of(entranceId, json.readValue(body(6000, 4000), FeeSheetDryRunRequest::class.java), row["sheet_sha256"] as String, listOf("ап. 2", "ап. 1"))))
    }

    @Test
    fun `PM-FEE-014 a sheet off by one cent is recorded as not reproduced with that unit's delta`() {
        val entranceId = createEntrance()
        reproduce(entranceId, 6000, 4001).andExpect(status().isCreated)
            .andExpect(jsonPath("$.report.reproduced").value(false))
            .andExpect(jsonPath("$.report.differing").value(1))
            .andExpect(jsonPath("$.report.differences[0].designation").value("ап. 2"))
            .andExpect(jsonPath("$.report.differences[0].theirMinor").value(4001))
            .andExpect(jsonPath("$.report.differences[0].ourMinor").value(4000))
            .andExpect(jsonPath("$.report.differences[0].deltaMinor").value(-1))

        mvc.perform(get("/api/intake/entrances/$entranceId/fee-sheet/reproductions"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].report.reproduced").value(false))
            .andExpect(jsonPath("$[0].report.differences[0].deltaMinor").value(-1))
    }

    @Test
    fun `PM-FEE-014 the go-live gate opens only after a reproduced record`() {
        val entranceId = createEntrance()
        val other = createEntrance()
        assertThat(open(entranceId)).isFalse()
        reproduce(entranceId, 6000, 4001).andExpect(status().isCreated)
        assertThat(open(entranceId)).`as`("a failed reproduction is evidence, not a pass").isFalse()
        reproduce(entranceId, 6000, 4000).andExpect(status().isCreated)
        assertThat(open(entranceId)).isTrue()
        assertThat(open(other)).`as`("another entrance's reproduction opens nothing here").isFalse()
        assertThat(EntranceScope.within(EntranceScope.of(other)) { gate.reproducedFor(entranceId) }).`as`("a scope that does not name it sees none").isFalse()

        mvc.perform(get("/api/intake/entrances/$entranceId/fee-sheet/reproductions"))
            .andExpect(jsonPath("$.length()").value(2))
            .andExpect(jsonPath("$[0].report.reproduced").value(true))                  // newest first
            .andExpect(jsonPath("$[1].report.reproduced").value(false))
    }

    @Test
    fun `PM-FEE-014 the go-live read is open only after a covered reproduction`() {
        val entranceId = createEntrance()
        fun verdict() = mvc.perform(get("/api/intake/entrances/$entranceId/fee-sheet/go-live")).andExpect(status().isOk)
        fun recorded(sheet: String) = send(entranceId, body(sheet)).andExpect(status().isCreated)
            .andReturn().response.contentAsString.let { json.readTree(it).get("id").asText() }
        verdict().andExpect(jsonPath("$.open").value(false)).andExpect(jsonPath("$.reproductionId").doesNotExist())
        recorded(csv(6000, 4001))
        recorded("designation,ideal_parts,occupants,fee_minor\nап. 1,100.0000,2,10000")     // cent-exact, one unit missing
        verdict().andExpect(jsonPath("$.open").value(false))
        val opened = recorded(csv(6000, 4000))
        recorded(csv(6000, 4001))                                                            // a later failure closes nothing
        verdict().andExpect(jsonPath("$.open").value(true)).andExpect(jsonPath("$.reproductionId").value(opened))
    }

    @Test
    fun `PM-FEE-014 a sheet missing a unit does not open the gate`() {
        val entranceId = createEntrance()
        // one unit alone, at the whole of the ideal parts: cent-exact, and half the entrance
        send(entranceId, body("designation,ideal_parts,occupants,fee_minor\nап. 1,100.0000,2,10000")).andExpect(status().isCreated)
            .andExpect(jsonPath("$.report.reproduced").value(true))
            .andExpect(jsonPath("$.covered").value(false))
            .andExpect(jsonPath("$.coverage.missingUnits[0]").value("ап. 2"))
        assertThat(open(entranceId)).isFalse()
        mvc.perform(get("/api/intake/entrances/$entranceId/fee-sheet/reproductions"))
            .andExpect(jsonPath("$[0].covered").value(false))
            .andExpect(jsonPath("$[0].coverage.missingUnits[0]").value("ап. 2"))
    }

    @Test
    fun `PM-FEE-014 a sheet naming an unknown unit does not open the gate`() {
        val entranceId = createEntrance()
        send(entranceId, body(csv(6000, 4000).replace("ап. 2", "ап. 9"))).andExpect(status().isCreated)
            .andExpect(jsonPath("$.report.reproduced").value(true))
            .andExpect(jsonPath("$.covered").value(false))
            .andExpect(jsonPath("$.coverage.unknownUnits[0]").value("ап. 9"))
        assertThat(open(entranceId)).isFalse()
    }

    @Test
    fun `PM-FEE-014 a zero-total sheet does not open the gate`() {
        val entranceId = createEntrance()
        send(entranceId, body(csv(0, 0), totalMinor = 0)).andExpect(status().isCreated)
            .andExpect(jsonPath("$.report.reproduced").value(true))
            .andExpect(jsonPath("$.covered").value(false))
            .andExpect(jsonPath("$.coverage.zeroTotal").value(true))
        assertThat(open(entranceId)).isFalse()
    }

    @Test
    fun `PM-FEE-014 a full sheet that reproduces opens the gate`() {
        val entranceId = createEntrance()
        reproduce(entranceId, 6000, 4000).andExpect(status().isCreated).andExpect(jsonPath("$.covered").value(true))
        assertThat(open(entranceId)).isTrue()
    }

    @Test
    fun `PM-SEC-004 a reproduction is never changed, removed or emptied`() {
        val entranceId = createEntrance()
        reproduce(entranceId, 6000, 4001).andExpect(status().isCreated)
        system {
            assertThatThrownBy { jdbc.update("UPDATE intake.fee_sheet_reproduction SET reproduced = false WHERE entrance_id = ?", entranceId) }
                .hasMessageContaining("never changed nor removed")
            assertThatThrownBy { jdbc.update("DELETE FROM intake.fee_sheet_reproduction WHERE entrance_id = ?", entranceId) }
                .hasMessageContaining("never changed nor removed")
            assertThatThrownBy { jdbc.execute("TRUNCATE intake.fee_sheet_reproduction") }
                .hasMessageContaining("never changed nor removed")
            assertThat(jdbc.queryForObject("SELECT count(*) FROM intake.fee_sheet_reproduction WHERE entrance_id = ?", Int::class.java, entranceId)).isEqualTo(1)
        }
    }

    @Test
    fun `PM-PMC-007 another entrance's reproductions are neither listed nor read`() {
        val entranceId = createEntrance()
        val other = createEntrance()
        reproduce(entranceId, 6000, 4000).andExpect(status().isCreated)
        mvc.perform(get("/api/intake/entrances/$other/fee-sheet/reproductions")).andExpect(status().isOk).andExpect(jsonPath("$.length()").value(0))
        val seen = EntranceScope.within(EntranceScope.of(other)) {
            jdbc.queryForObject("SELECT count(*) FROM intake.fee_sheet_reproduction WHERE entrance_id = ?", Int::class.java, entranceId)
        }
        assertThat(seen).`as`("row-level security hides the other entrance's rows").isZero()
    }
}
