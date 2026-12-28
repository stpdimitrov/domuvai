package zues.app.agent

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
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.assembly.GaDecisions
import zues.app.identity_org.Logins
import zues.app.money.AdoptedLine
import zues.app.money.FundFloors
import zues.app.money.TariffVersions
import zues.app.money.adopted
import zues.app.money.carriesSplitKeys
import zues.app.registry.AssignTitle
import zues.app.registry.OwnershipService
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegisterParty
import zues.app.registry.RegisterUnit
import zues.app.registry.RegistryService
import zues.kernel.toSofiaDate
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * The agent's HTTP entry against real PostgreSQL (ADR-016 §2.2, §2.6): the sign-in says who asks, the owning modules'
 * reads decide what they see, and every call is kept in agent.interaction. The model is off. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class AgentAskIT {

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
            // PM-AI-014: unset, nothing runs AUTONOMOUS — the fixture's product settings, not law
            registry.add("domuvai.agent.demotion.correction-threshold") { "0.5" }
            registry.add("domuvai.agent.demotion.window") { "P30D" }
        }
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var json: ObjectMapper
    @Autowired lateinit var tariffs: TariffVersions
    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var ownership: OwnershipService
    @Autowired lateinit var logins: Logins
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var cipher: zues.app.FieldCipher
    @MockitoBean lateinit var decisions: GaDecisions
    @MockitoBean lateinit var floors: FundFloors

    @BeforeEach
    fun everyCitedDecisionPassed() {
        whenever(decisions.passed(any(), any())).thenReturn(true)
        decisions.carriesSplitKeys()
    }

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    private fun person(entrance: UUID, name: String, subject: String): UUID =
        ownership.registerParty(RegisterParty(entrance, name)).also { logins.tie(realm, subject, it) }

    private fun ask(entrance: UUID, subject: String, body: Map<String, Any?>) =
        mvc.perform(
            post("/api/agent/entrances/$entrance/ask").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body))
                .with(jwt().jwt { it.subject(subject).issuer(realm) }),
        )

    private fun interactions(entrance: UUID): List<Map<String, Any?>> = EntranceScope.within(EntranceScope.of(entrance)) {
        jdbc.queryForList("SELECT * FROM agent.interaction WHERE entrance_id = ? ORDER BY created_at", entrance)
            .map { cipher.opened("agent.interaction", it) }   // as a reviewer reads them, through the cipher (PM-SEC-010)
    }

    @Test
    fun `PM-AI-006 PM-AI-005 PM-AI-007 the asker is the sign-in, a neighbour's unit is refused and kept, the manager is answered, nothing read is the fixed sentence`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 3", "А", "GA")).entranceId
        val (flat1, flat2) = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "60.0000"), RegisterUnit("ап. 2", "APARTMENT", idealParts = "40.0000")))
        ownership.assignTitle(entrance, flat1, AssignTitle(person(entrance, "Иван Петров", "owner-1"), "OWN", validFrom = "2020-01-01"))
        ownership.assignTitle(entrance, flat2, AssignTitle(person(entrance, "Георги Стоянов", "owner-2"), "OWN", validFrom = "2020-01-01"))
        jdbc.update(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, ?, ?, ?, ?)",
            UUID.randomUUID(), entrance, "BM", person(entrance, "Мария Иванова", "manager"), today.minusMonths(1), today.plusMonths(11),
        )

        // nothing charged yet, no internal rules recorded: the fixed sentence, never a reconstruction (PM-AI-005)
        ask(entrance, "owner-1", mapOf("question" to "Колко дължа?", "subject" to "manager"))
            .andExpect(status().isOk).andExpect(jsonPath("$.answer").value(NOT_IN_RECORDS)).andExpect(jsonPath("$.grounded").value(false))

        mvc.perform(
            post("/api/money/entrances/$entrance/charge-runs").contentType(MediaType.APPLICATION_JSON).content(
                json.writeValueAsString(tariffs.adopted(entrance, "2026-05", "2026-05-01", lines = listOf(AdoptedLine("MAINTENANCE", "BY_IDEAL_PARTS", totalMinor = 10_000)))),
            ),
        ).andExpect(status().isCreated)

        // their own unit: answered from its statement, citing its charge line and the unit
        ask(entrance, "owner-1", mapOf("question" to "Колко дължа?"))
            .andExpect(status().isOk).andExpect(jsonPath("$.grounded").value(true)).andExpect(jsonPath("$.sourceIds[?(@ == '$flat1')]").exists())
            .andExpect(jsonPath("$.answer").value(org.hamcrest.Matchers.endsWith("не тълкувам въпроса.")))
        // the neighbour's unit: refused by money's own rule, though the agent could read it for the manager (PM-AI-006)
        ask(entrance, "owner-1", mapOf("question" to "Колко дължи съседът?", "unitId" to flat2))
            .andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-002"))
        ask(entrance, "manager", mapOf("question" to "Колко дължи ап. 2?", "unitId" to flat2))
            .andExpect(status().isOk).andExpect(jsonPath("$.sourceIds[?(@ == '$flat2')]").exists())
        // a unit of another entrance: refused before anything is read, though the asker owns it there
        val other = registry.registerEntrance(RegisterEntrance("ул. Шипка 5", "А", "GA")).entranceId
        val (theirs) = registry.registerUnits(other, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000")))
        ask(entrance, "manager", mapOf("question" to "А там?", "unitId" to theirs)).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-AI-006"))
        // a login of no role in the entrance: the assistant's own line refuses it
        ask(entrance, "a-login-tied-to-nobody", mapOf("question" to "?")).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-AI-006"))

        // every call is evidence, as the sign-in's subject — the body's "subject" is nobody's word (PM-AI-007, PM-AI-006)
        val rows = interactions(entrance)
        assertThat(rows.map { it["requested_by_subject"] }).containsExactly("owner-1", "owner-1", "owner-1", "manager", "manager", "a-login-tied-to-nobody")
        assertThat(rows.map { it["requested_by_issuer"] }.toSet()).containsExactly(realm)
        assertThat(rows[2]["reason"] as String).contains("PM-SEC-002", flat2.toString())
        assertThat(rows[2]["question"]).isEqualTo("Колко дължи съседът?")   // what was asked is kept, though no model saw it
        assertThat(rows.map { it["prompt"] }.toSet()).containsOnly(null)
        assertThat(rows.map { it["model_provider"] }.toSet()).containsExactly("off")
        assertThat(rows.map { it["verdict"] }).containsExactly("NOT_RUN", "PASSED", "NOT_RUN", "PASSED", "NOT_RUN", "NOT_RUN")
        assertThat(rows[4]["reason"] as String).contains("unit $theirs is not in entrance $entrance")
    }
}
