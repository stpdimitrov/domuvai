package zues.app.compliance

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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.SharedPostgres
import zues.app.identity_org.Logins
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegisterParty
import zues.app.registry.RegisterUnit
import zues.app.registry.OwnershipService
import zues.app.registry.RegistryService
import zues.kernel.PreconditionNotMet
import zues.kernel.toSofiaDate
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * "Filed, acknowledgement to follow" against real PostgreSQL (PM-REG-008, PM-SYS-006): refused without a deviation and
 * for any precondition but late-upload, with nothing written; under a late-upload deviation the task is
 * FILED_ACK_PENDING and the deviation is listed by GET …/deviations; the acknowledgement files it, and the deviation
 * stays. Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class FilingLodgedIT {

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
    @Autowired lateinit var sweep: ComplianceSweep
    @Autowired lateinit var filings: MunicipalFilings

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    private fun count(table: String, entrance: UUID): Long =
        jdbc.queryForObject("SELECT count(*) FROM compliance.$table WHERE entrance_id = ?", Long::class.java, entrance)!!

    private fun deviationsKept(entrance: UUID): Long {
        repeat(200) {   // kept after the act's commit, on the listener's thread
            count("precondition_deviation", entrance).let { if (it > 0) return it }
            Thread.sleep(50)
        }
        return 0
    }

    @Test
    fun `PM-SYS-006 PM-REG-008 a filing lodged under a late-upload deviation is FILED_ACK_PENDING, its deviation listed, until the acknowledgement files it`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 7", "А", "GA")).entranceId
        registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000")))
        val manager = ownership.registerParty(RegisterParty(entrance, "Мария Иванова"))
        val controller = ownership.registerParty(RegisterParty(entrance, "Петър Колев")).also { logins.tie(realm, "login-controller", it) }
        for ((body, party) in listOf("BM" to manager, "CTL" to controller)) {
            jdbc.update(
                "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref) VALUES (?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), entrance, body, party, today.minusDays(3), today.plusMonths(11), "Протокол ОС 1",
            )
        }
        sweep.run()
        val task = filings.of(entrance, today).single().task.id
        val asController = jwt().jwt { it.subject("login-controller").issuer(realm) }

        // Without a deviation, and with one from a precondition off the paperwork list: refused, nothing written.
        assertThatThrownBy { filings.lodge(entrance, task, LodgeFiling(today), manager) }.isInstanceOf(PreconditionNotMet::class.java)
        assertThatThrownBy { filings.lodge(entrance, task, LodgeFiling(today, "notice", "the notice went out late"), manager) }
            .isInstanceOf(DeviationRefused::class.java)
        Thread.sleep(300)
        assertThat(count("filing_lodged", entrance)).isZero()
        assertThat(count("precondition_deviation", entrance)).isZero()

        val lodged = filings.lodge(entrance, task, LodgeFiling(today, PaperworkPrecondition.LATE_UPLOAD.code, "the stamped copy is still at the municipality"), manager)
        assertThat(deviationsKept(entrance)).isEqualTo(1)
        mvc.perform(get("/api/compliance/entrances/$entrance/deviations").with(asController))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].module").value("compliance"))
            .andExpect(jsonPath("$[0].actId").value(lodged.id.toString()))
            .andExpect(jsonPath("$[0].id").value(lodged.deviationId.toString()))
            .andExpect(jsonPath("$[0].precondition").value("late-upload"))
            .andExpect(jsonPath("$[0].reason").value("the stamped copy is still at the municipality"))
        mvc.perform(get("/api/compliance/entrances/$entrance/filings").with(asController))
            .andExpect(status().isOk).andExpect(jsonPath("$[0].status").value("FILED_ACK_PENDING"))
            .andExpect(jsonPath("$[0].lodgedOn").value(today.toString()))
        assertThat(jdbc.queryForObject("SELECT count(*) FROM compliance.statutory_task_met WHERE task_id = ?", Long::class.java, task)).isZero()

        filings.acknowledge(entrance, task, AcknowledgeFiling("СО-94-00-123", null, today), manager)
        mvc.perform(get("/api/compliance/entrances/$entrance/filings").with(asController))
            .andExpect(status().isOk).andExpect(jsonPath("$[0].status").value("FILED"))
        mvc.perform(get("/api/compliance/entrances/$entrance/deviations").with(asController))
            .andExpect(status().isOk).andExpect(jsonPath("$.length()").value(1))
        assertThat(jdbc.update("DELETE FROM compliance.filing_lodged WHERE id = ?", lodged.id)).isZero()
    }
}
