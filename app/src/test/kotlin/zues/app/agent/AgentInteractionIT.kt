package zues.app.agent

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.agent.internal.sha256Hex
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegistryService
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.util.UUID

/**
 * agent.interaction against real PostgreSQL (ADR-016 §2.7): one row per dispatch, written as the agent's role in the
 * asking person's one entrance, with the model off (no adapter in the context), append-only. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@Import(AgentInteractionIT.Handlers::class)
class AgentInteractionIT {

    companion object {
        @JvmStatic
        val postgres = SharedPostgres.database()

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,intake,app,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
            // PM-AI-014: unset, nothing runs AUTONOMOUS — the fixture's product settings, not law
            registry.add("domuvai.agent.demotion.correction-threshold") { "0.5" }
            registry.add("domuvai.agent.demotion.window") { "P30D" }
        }

        val SOURCE: UUID = UUID.fromString("5f0c7c1e-7a4b-4d61-9a77-0d1e2f3a4b5c")
    }

    /** An answer that asks the model (off here), and a draft that states a number no record gave it. */
    @TestConfiguration
    class Handlers {
        @Bean
        fun asker() = object : CapabilityHandler {
            override val capability = Capability.EXPLAIN_COMPUTED_FIGURE
            override fun handle(request: CapabilityRequest, call: AgentCall): Output? =
                call.complete("въпрос: ${request.input}")?.let { call.retrieved(listOf(SOURCE)); Output.Answer(it, Grounding(listOf(SOURCE), emptyList())) }
        }

        @Bean
        fun stray() = object : CapabilityHandler {
            override val capability = Capability.DRAFT_NOTICE
            override fun handle(request: CapabilityRequest, call: AgentCall): Output =
                Output.Proposal("Кворумът е 77 %", "assembly.notice", Grounding(listOf(SOURCE), listOf("PM-GA-004")))
        }
    }

    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var dispatcher: CapabilityDispatcher
    @Autowired lateinit var cipher: zues.app.FieldCipher

    private val asking = RequestingSubject("https://id.example.test/realms/domuvai", "resident")
    private fun entrance(): UUID = registry.registerEntrance(RegisterEntrance("ул. Шипка 3", "Б", "GA")).entranceId
    private fun ask(entrance: UUID, capability: Capability) =
        EntranceScope.within(EntranceScope.of(entrance)) { dispatcher.dispatch(CapabilityRequest(capability, entrance, asking, "кворум")) }

    private fun rows(entrance: UUID): List<Map<String, Any?>> = EntranceScope.within(EntranceScope.of(entrance)) {
        jdbc.queryForList("SELECT * FROM agent.interaction WHERE entrance_id = ? ORDER BY created_at, capability", entrance)
            .map { cipher.opened("agent.interaction", it) }   // as a reviewer reads them, through the cipher (PM-SEC-010)
    }

    private fun keyed(entrance: UUID, column: String, text: String, sealed: Any?) = EntranceScope.within(EntranceScope.of(entrance)) {
        zues.app.agent.internal.keyedHash(cipher, entrance, zues.app.PersonalField("agent.interaction.$column"), text, sealed as ByteArray)
    }

    @Test
    fun `PM-AI-007 every dispatch writes one interaction row with its prompt, model, versions and verdict`() {
        val a = entrance()
        ask(a, Capability.EXPLAIN_COMPUTED_FIGURE)
        ask(a, Capability.DRAFT_NOTICE)
        ask(a, Capability.VOTE_DECIDE_OR_HOLD_PROXY)
        val rows = rows(a).associateBy { it["capability"] }
        assertThat(rows.keys).containsExactlyInAnyOrder("EXPLAIN_COMPUTED_FIGURE", "DRAFT_NOTICE", "VOTE_DECIDE_OR_HOLD_PROXY")
        val off = rows.getValue("EXPLAIN_COMPUTED_FIGURE")
        assertThat(off["prompt"]).isEqualTo("въпрос: кворум")
        // keyed under the key that sealed it (PM-SEC-010, #1411)
        assertThat(off["prompt_hash"]).isEqualTo(keyed(a, "prompt", "въпрос: кворум", off["prompt_sealed"])).isNotEqualTo(sha256Hex("въпрос: кворум"))
        assertThat(listOf(off["model_provider"], off["verdict"], off["released"])).containsExactly("off", "NOT_RUN", NOT_IN_RECORDS)
        assertThat(listOf(off["requested_by_subject"], off["law_version"], off["engine_version"])).containsExactly("resident", CATALOGUE_VERSION, ENGINE_VERSION)
        assertThat(rows.getValue("VOTE_DECIDE_OR_HOLD_PROXY")["cls"]).isEqualTo("PROHIBITED")
        // a dispatch out of its one entrance is kept too, as a row with no content (PM-AI-006)
        val b = entrance()
        EntranceScope.within(EntranceScope.Entrances(setOf(a, b))) {
            dispatcher.dispatch(CapabilityRequest(Capability.EXPLAIN_COMPUTED_FIGURE, a, asking, "кворум"))
        }
        assertThat(rows(a).filter { it["reason"] == "the agent runs only in the asking person's one entrance" }.map { it["prompt"] to it["output"] })
            .containsExactly(null to null)
        // and B's scope reads none of A's evidence
        assertThat(rows(entrance()).size).isZero()
        assertThat(EntranceScope.within(EntranceScope.of(entrance())) { jdbc.queryForObject("SELECT count(*) FROM agent.interaction", Int::class.java) }).isZero()
    }

    @Test
    fun `PM-AI-004 a blocked draft is logged with its verdict and output, and no proposal is stored`() {
        val a = entrance()
        assertThat((ask(a, Capability.DRAFT_NOTICE) as Dispatched.Refused).answer).isEqualTo(NOT_IN_RECORDS)
        val row = rows(a).single()
        assertThat(listOf(row["verdict"], row["output"], row["output_hash"], row["proposal_id"]))
            .containsExactly("BLOCKED", "Кворумът е 77 %", keyed(a, "output", "Кворумът е 77 %", row["output_sealed"]), null)
        assertThat(row["reason"] as String).contains("77")
        EntranceScope.within(EntranceScope.System("test: even the login cannot change the evidence")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM agent.proposal WHERE entrance_id = ?", Int::class.java, a)).isZero()
            assertThatThrownBy { jdbc.update("UPDATE agent.interaction SET output = 'друго' WHERE entrance_id = ?", a) }
                .hasStackTraceContaining("none is changed or removed")
            assertThatThrownBy { jdbc.update("DELETE FROM agent.interaction WHERE entrance_id = ?", a) }.hasStackTraceContaining("none is changed or removed")
        }
    }
}
