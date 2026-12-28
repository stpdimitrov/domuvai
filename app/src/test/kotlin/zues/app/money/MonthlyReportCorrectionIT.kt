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
import zues.kernel.toSofiaDate
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/** A report's snapshots over real rows and the real journal (PM-SYS-012). [MonthlyReportCorrectionTest] has the pure half. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class MonthlyReportCorrectionIT {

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
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var sealing: MoneyFieldsToSeal

    private val today = LocalDate.parse(toSofiaDate(Instant.now()))
    private val lastMonth = YearMonth.from(today).minusMonths(1)

    private fun entrance(): UUID {
        val made = mvc.perform(
            post("/api/registry/entrances").header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                .content("""{"address":"ул. Раковски 1","label":"А","managementForm":"GA"}"""),
        ).andExpect(status().isCreated).andReturn().response.contentAsString
        return UUID.fromString(json.readTree(made).get("entranceId").asText())
    }

    /** One balanced journal, in one statement so its deferred balance check runs on a whole journal. */
    private fun income(entrance: UUID, amountMinor: Long, on: LocalDate): UUID {
        val journal = UUID.randomUUID()
        jdbc.update(
            "INSERT INTO money.posting (id, entrance_id, journal_id, account, amount_minor, value_date, acting_user_issuer, acting_user_id) VALUES (?, ?, ?, 'BANK:OPERATING', ?, ?, 'https://id.example.test', 'fixture'), (?, ?, ?, 'INCOME:MAINTENANCE', ?, ?, 'https://id.example.test', 'fixture')",
            UUID.randomUUID(), entrance, journal, amountMinor, on, UUID.randomUUID(), entrance, journal, -amountMinor, on,
        )
        return journal
    }

    private fun correct(path: String, reason: String) =
        post("$path/corrections").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(mapOf("reason" to reason)))

    private fun export(path: String) = mvc.perform(get("$path/export")).andExpect(status().isOk).andReturn().response.contentAsString

    @Test
    fun `PM-SYS-012 a re-export is byte-identical until a documented correction, which supersedes the snapshot and never overwrites it`() {
        val entrance = entrance()
        income(entrance, 23_000, lastMonth.atDay(10))
        val path = "/api/money/entrances/$entrance/monthly-reports/$lastMonth"
        val reportId = json.readTree(mvc.perform(post(path)).andExpect(status().isCreated).andReturn().response.contentAsString).get("id").asText()
        val first = export(path)
        mvc.perform(correct(path, "nothing posted since")).andExpect(status().isConflict)

        val late = income(entrance, 700, lastMonth.atDay(20))                                // posted after the export, dated into the month
        assertThat(export(path)).isEqualTo(first)                                           // the stored snapshot, not the journal
        mvc.perform(correct(path, " ")).andExpect(status().isBadRequest)
        mvc.perform(correct(path, "a late receipt of the 20th")).andExpect(status().isCreated)
            .andExpect(jsonPath("$.sequence").value(1)).andExpect(jsonPath("$.supersedes").value(reportId))
            .andExpect(jsonPath("$.figures.incomeMinor").value(23700)).andExpect(jsonPath("$.citedJournals[0]").value(late.toString()))
        val corrected = export(path)
        assertThat(json.readTree(corrected).get("figures").get("incomeMinor").asLong()).isEqualTo(23_700)
        assertThat(export(path)).isEqualTo(corrected)
        mvc.perform(correct(path, "again, with nothing new")).andExpect(status().isConflict)

        income(entrance, 50, lastMonth.atDay(21))
        mvc.perform(correct(path, "a second late receipt")).andExpect(status().isCreated).andExpect(jsonPath("$.sequence").value(2))
        mvc.perform(get("$path/snapshots")).andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(3)).andExpect(jsonPath("$[0].figures.incomeMinor").value(23000))
            .andExpect(jsonPath("$[0].figuresHash").value(json.readTree(first).get("figuresHash").asText()))
            .andExpect(jsonPath("$[2].supersedes").value(json.readTree(corrected).get("snapshotId").asText()))

        assertThat(jdbc.update("UPDATE money.monthly_report_correction SET reason = 'x' WHERE entrance_id = ?", entrance)).isZero()
        assertThat(jdbc.update("DELETE FROM money.monthly_report_correction WHERE entrance_id = ?", entrance)).isZero()
        assertThatThrownBy { jdbc.execute("TRUNCATE money.monthly_report_correction") }.hasMessageContaining("not emptied")
        val row = jdbc.queryForMap("SELECT basis_hash, law_version, engine_version FROM money.monthly_report_correction WHERE entrance_id = ? AND seq = 1", entrance)
        assertThat(row["basis_hash"] as String).matches("[0-9a-f]{64}")
        assertThat(listOf(row["law_version"], row["engine_version"])).containsExactly(zues.law.CATALOGUE_VERSION, zues.law.ENGINE_VERSION)
    }

    @Test
    fun `PM-SEC-010 a new correction reason is stored sealed, never in plaintext, and sealing existing rows twice changes nothing`() {
        val entrance = entrance()
        income(entrance, 23_000, lastMonth.atDay(10))
        val path = "/api/money/entrances/$entrance/monthly-reports/$lastMonth"
        mvc.perform(post(path)).andExpect(status().isCreated)
        income(entrance, 700, lastMonth.atDay(20))
        mvc.perform(correct(path, "вноската на Петров")).andExpect(status().isCreated).andExpect(jsonPath("$.reason").value("вноската на Петров"))
        val id = jdbc.queryForObject("SELECT id FROM money.monthly_report_correction WHERE entrance_id = ?", UUID::class.java, entrance)!!
        assertThat(jdbc.asStored("money.monthly_report_correction", id)).doesNotContain("Петров")

        val old = jdbc.legacyCopy(
            "money.monthly_report_correction", id,
            mapOf("reason" to "Петров закъсня", "reason_sealed" to null, "seq" to 2, "supersedes_id" to id.toString()),
        )
        EntranceScope.within(EntranceScope.of(entrance)) {
            assertThatThrownBy {
                jdbc.update("UPDATE money.monthly_report_correction SET reason = NULL, reason_sealed = decode(repeat('00', 40), 'hex') WHERE id = ?", old)
            }.hasStackTraceContaining("permission denied")
        }
        for (row in listOf(old, id)) assertThat(jdbc.update("UPDATE money.monthly_report_correction SET month = '2000-01' WHERE id = ?", row)).isZero()

        val system = EntranceScope.System("MonthlyReportCorrectionIT: the one-off sealing")
        val other = "decode(repeat('00', 40), 'hex')"
        // the sealing's own shape, with another column changed beside it — a JSON column only respaced, too: refused
        EntranceScope.within(system) {
            val besides = listOf("month = '2000-01'") + listOf("basis", "report", "cited_journals").map { "$it = ($it::text || ' ')::json" }
            for (beside in besides) {
                assertThat(jdbc.update("UPDATE money.monthly_report_correction SET reason = NULL, reason_sealed = $other, $beside WHERE id = ?", old))
                    .describedAs(beside).isZero()
            }
        }
        assertThat(EntranceScope.within(system) { sealing.sealExisting() }).isEqualTo(1)
        val once = jdbc.asStored("money.monthly_report_correction", old)
        assertThat(once).doesNotContain("Петров")
        assertThat(EntranceScope.within(system) { sealing.sealExisting() }).isZero()
        assertThat(jdbc.asStored("money.monthly_report_correction", old)).isEqualTo(once)
        EntranceScope.within(system) {                                              // nor sealed again with other bytes
            for (row in listOf(old, id)) assertThat(jdbc.update("UPDATE money.monthly_report_correction SET reason_sealed = $other WHERE id = ?", row)).isZero()
        }
        mvc.perform(get("$path/snapshots")).andExpect(jsonPath("$[2].reason").value("Петров закъсня"))
    }
}
