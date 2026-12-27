package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.SharedPostgres
import zues.app.assembly.GaDecisions
import zues.app.intake.FeeSheetDryRunRequest
import zues.app.intake.TariffInput
import java.util.UUID

/**
 * The go-live gate on a professional deployment's charge runs and debit notes (ADR-012 §7) against real PostgreSQL: the reproduction is
 * recorded through intake's own endpoint and read back under the request's entrance scope. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.deployment.mode=PROFESSIONAL"])
@AutoConfigureMockMvc
class ChargeRunGoLiveIT {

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
    @Autowired lateinit var tariffs: TariffVersions
    @Autowired lateinit var chargeRuns: ChargeRunRepository
    @Autowired lateinit var chargeLines: ChargeLineRepository
    @MockitoBean lateinit var decisions: GaDecisions
    @MockitoBean lateinit var floors: FundFloors     // not this IT's subject: no fund floor is checked (PM-FUND-002)

    @BeforeEach
    fun everyCitedDecisionPassed() { whenever(decisions.passed(any(), any())).thenReturn(true); decisions.carriesSplitKeys() }

    private fun send(path: String, body: String) = mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body))

    /** An entrance with two units (60% and 40%) and a run request on an adopted tariff of 100,00 € by ideal parts. */
    private fun entranceAndRun(): Pair<UUID, String> {
        val response = send("/api/registry/entrances", """{"address":"ул. Раковски 1","label":"А","managementForm":"GA"}""")
            .andExpect(status().isCreated).andReturn().response.contentAsString
        val entranceId = UUID.fromString(json.readTree(response).get("entranceId").asText())
        send(
            "/api/registry/entrances/$entranceId/units",
            """{"units":[{"designation":"ап. 1","unitType":"FLAT","idealParts":"60.0000","separateEntrance":false},
                         {"designation":"ап. 2","unitType":"FLAT","idealParts":"40.0000","separateEntrance":false}]}""",
        ).andExpect(status().isCreated)
        val run = tariffs.adopted(
            entranceId, period = "2026-05", legalDate = "2026-05-01",
            lines = listOf(AdoptedLine("MAINTENANCE", "BY_IDEAL_PARTS", totalMinor = 10_000)),
        )
        return entranceId to json.writeValueAsString(run)
    }

    /** The firm's sheet for the same tariff: [feeB] 4000 reproduces to the cent, any other figure does not. */
    private fun reproduce(entranceId: UUID, feeB: Long) = send(
        "/api/intake/entrances/$entranceId/fee-sheet/reproductions",
        json.writeValueAsString(
            FeeSheetDryRunRequest(
                period = "2026-05", legalDate = "2026-05-01",
                lines = listOf(TariffInput("MAINTENANCE", "BY_IDEAL_PARTS", "GA-2026-1", totalMinor = 10_000)),
                csv = "designation,ideal_parts,occupants,fee_minor\nап. 1,60.0000,2,6000\nап. 2,40.0000,1,$feeB",
            ),
        ),
    ).andExpect(status().isCreated).andExpect(jsonPath("$.report.reproduced").value(feeB == 4_000L))

    private fun issue(entranceId: UUID, run: String) = send("/api/money/entrances/$entranceId/charge-runs", run)

    private fun refused(entranceId: UUID, run: String) {
        issue(entranceId, run).andExpect(status().isConflict)
            .andExpect(jsonPath("$.error").value(NotReproducedYet().message!!))
        assertThat(chargeRuns.existsByEntranceIdAndPeriod(entranceId, "2026-05")).isFalse()
    }

    @Test
    fun `PM-FEE-014 a professional entrance with no reproduced sheet cannot store a charge run`() {
        val (entranceId, run) = entranceAndRun()
        val (other, _) = entranceAndRun()
        reproduce(other, 4_000)                                              // another entrance's sheet opens nothing here

        refused(entranceId, run)
    }

    @Test
    fun `PM-FEE-014 after a reproduced sheet the charge run is stored`() {
        val (entranceId, run) = entranceAndRun()
        reproduce(entranceId, 4_000)
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/intake/entrances/$entranceId/fee-sheet/go-live"))
            .andExpect(jsonPath("$.gated").value(true)).andExpect(jsonPath("$.open").value(true))

        issue(entranceId, run).andExpect(status().isCreated).andExpect(jsonPath("$.totalMinor").value(10_000))
    }

    @Test
    fun `PM-FEE-014 after a reproduced sheet a debit note on the stored run is issued`() {
        val (entranceId, run) = entranceAndRun()
        reproduce(entranceId, 4_000)
        val stored = issue(entranceId, run).andExpect(status().isCreated).andReturn().response.contentAsString
        val line = chargeLines.findByChargeRunId(UUID.fromString(json.readTree(stored).get("chargeRunId").asText())).first()

        mvc.perform(
            post("/api/money/entrances/$entranceId/charge-notes").header("Idempotency-Key", "n-1").contentType(MediaType.APPLICATION_JSON)
                .content("{\"chargeLineId\":\"${line.id}\",\"kind\":\"DEBIT\",\"amountMinor\":500,\"valueDate\":\"2026-05-05\",\"reason\":\"грешна площ\"}"),
        ).andExpect(status().isCreated).andExpect(jsonPath("$.correctedMinor").value(line.amountMinor + 500))
    }

    @Test
    fun `PM-FEE-014 a failed reproduction does not open the gate`() {
        val (entranceId, run) = entranceAndRun()
        reproduce(entranceId, 4_001)

        refused(entranceId, run)
    }

    @Test
    fun `PM-FEE-014 a preview is never gated`() {
        val (entranceId, run) = entranceAndRun()

        send("/api/money/entrances/$entranceId/charge-runs/preview", run).andExpect(status().isOk)
        send(
            "/api/money/charge-runs/preview",
            """{"entranceId":"$entranceId","period":"2026-05","legalDate":"2026-05-01",
                "units":[{"unitId":"u1","designation":"ап. 1","idealParts":"100.0000","occupants":1}],
                "lines":[{"stream":"MAINTENANCE","key":"BY_IDEAL_PARTS","decisionId":"GA-2026-1","totalMinor":10000}]}""",
        ).andExpect(status().isOk)
    }
}
