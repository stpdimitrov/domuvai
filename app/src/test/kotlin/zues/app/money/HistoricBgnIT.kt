package zues.app.money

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
import java.time.LocalDate
import java.util.UUID

/**
 * Lev records against real PostgreSQL (PM-FEE-016): a pre-2026 opening debt in leva is stored as euro postings each
 * keeping its origin, the statement reads both amounts, and the database refuses an origin that does not match its
 * posting, one dated in the euro, or an edit. Docker-gated — runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class HistoricBgnIT {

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
    @Autowired lateinit var service: HistoricBgnService
    @Autowired lateinit var jdbc: JdbcTemplate

    private val dec2025 = LocalDate.of(2025, 12, 1)

    private fun entranceWithUnit(): Pair<UUID, UUID> {
        val entrance = mvc.perform(
            post("/api/registry/entrances").contentType(MediaType.APPLICATION_JSON)
                .content("""{"address":"ул. Шипка 3","label":"Б","managementForm":"GA"}"""),
        ).andExpect(status().isCreated).andReturn().response.contentAsString
        val entranceId = UUID.fromString(json.readTree(entrance).get("entranceId").asText())
        val units = mvc.perform(
            post("/api/registry/entrances/$entranceId/units").contentType(MediaType.APPLICATION_JSON).content(
                """{"units":[{"designation":"ап. 1","unitType":"FLAT","idealParts":"100.0000","separateEntrance":false}]}""",
            ),
        ).andExpect(status().isCreated).andReturn().response.contentAsString
        return entranceId to UUID.fromString(json.readTree(units).get("unitIds")[0].asText())
    }

    private fun opening(entranceId: UUID, unitId: UUID, stotinki: Long) = EntranceScope.within(EntranceScope.of(entranceId)) {
        service.post(entranceId, dec2025, listOf(BgnLeg(Ledger.RECEIVABLE, unitId, stotinki), BgnLeg("INCOME:MANAGEMENT", null, -stotinki)), PostingActor.SYSTEM)
    }

    private fun <T> system(work: () -> T): T = EntranceScope.within(EntranceScope.System("HistoricBgnIT"), work)

    @Test
    fun `PM-FEE-016 a lev opening debt is stored in euro, keeps its origin, and the statement shows both`() {
        val (entranceId, unitId) = entranceWithUnit()
        opening(entranceId, unitId, 100_000)

        val row = system { jdbc.queryForMap("SELECT original_minor, rate, converted_minor FROM money.posting_bgn_origin o JOIN money.posting p ON p.id = o.posting_id WHERE p.unit_id = ?", unitId) }
        assertThat(row["original_minor"].toString()).isEqualTo("100000")
        assertThat(row["rate"].toString()).isEqualTo("1.95583")
        assertThat(row["converted_minor"].toString()).isEqualTo("51129")

        mvc.perform(get("/api/money/units/$unitId/statement"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.balanceMinor").value(51_129))
            .andExpect(jsonPath("$.bgnHistory[0].originalMinor").value(100_000))
            .andExpect(jsonPath("$.bgnHistory[0].originalCurrency").value("BGN"))
            .andExpect(jsonPath("$.bgnHistory[0].rate").value("1.95583"))
            .andExpect(jsonPath("$.bgnHistory[0].convertedMinor").value(51_129))
            .andExpect(jsonPath("$.bgnHistory[0].valueDate").value("2025-12-01"))
    }

    @Test
    fun `PM-FEE-016 the database refuses an origin that disagrees with its posting, one dated in the euro, and an edit`() {
        val (entranceId, unitId) = entranceWithUnit()
        val posting = opening(entranceId, unitId, 200).single { it.posting.unitId == unitId }.posting   // 2.00 лв → 1.02 €
        fun origin(original: Long, converted: Long, date: String, from: String = "2026-01-01") = system {
            jdbc.update(
                """INSERT INTO money.posting_bgn_origin (posting_id, entrance_id, original_minor, original_currency, rate,
                     rate_in_force_from, converted_minor, value_date, law_version, engine_version)
                   VALUES (?, ?, ?, 'BGN', 1.95583, ?::date, ?, ?::date, 'x', 'x')""",
                UUID.randomUUID(), entranceId, original, from, converted, date,
            )
        }
        // no posting under the id, or a posting of another amount: the foreign key
        assertThatThrownBy { origin(200, 102, "2025-12-01") }.hasMessageContaining("foreign key")
        // the conversion itself: 2.00 лв is 1.02 €, never 1.03
        assertThatThrownBy {
            system {
                jdbc.update(
                    "INSERT INTO money.posting_bgn_origin VALUES (?, ?, 201, 'BGN', 1.95583, '2026-01-01', ?, ?, 'x', 'x')",
                    UUID.randomUUID(), entranceId, posting.amountMinor, posting.valueDate,
                )
            }
        }.hasMessageContaining("bgn_origin_converted")
        // a lev record on the euro's first day
        assertThatThrownBy { origin(200, 102, "2026-01-01", from = "2026-01-01") }.hasMessageContaining("bgn_origin_before_the_euro")
        // kept as it was
        assertThatThrownBy { system { jdbc.update("UPDATE money.posting_bgn_origin SET law_version = 'y' WHERE posting_id = ?", posting.id) } }
            .hasMessageContaining("append-only")
    }
}
