package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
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
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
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
        @Container
        @JvmStatic
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer(DockerImageName.parse("postgres:16"))

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,app,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username", postgres::getUsername)
            registry.add("spring.datasource.password", postgres::getPassword)
        }
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var json: ObjectMapper
    @Autowired lateinit var tariffs: TariffVersions
    @Autowired lateinit var jdbc: JdbcTemplate
    @MockitoBean lateinit var decisions: GaDecisions

    private val announced = UUID.randomUUID().toString()
    private val paper = UUID.randomUUID().toString()

    @BeforeEach
    fun decisions() {
        whenever(decisions.passed(any(), any())).thenReturn(true)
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

    @Test
    fun `PM-DEBT-004 the packet is frozen at issue with its debtor and announcement, and refused without the announcement act`() {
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
}
