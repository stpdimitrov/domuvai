package zues.app.agent

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.agent.internal.ProcessingModeLog
import zues.app.policy.Login
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegistryService
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/**
 * The processing mode and the minimised interaction against real PostgreSQL (PM-AI-013, ADR-016 §2.9): the mode is
 * dated, added only and entrance-scoped; an entrance without one is OFF; the interaction keeps no raw value, only the
 * token map's hash. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
class AgentProcessingModeIT {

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
            registry.add("domuvai.agent.demotion.correction-threshold") { "0.5" }   // the fixture's product settings, not law
            registry.add("domuvai.agent.demotion.window") { "P30D" }
        }

        val SOURCE: UUID = UUID.fromString("7d1e2f3a-4b5c-4d6e-8f70-819203a4b5c6")
        const val IBAN = "BG80BNBG96611020345678"
        const val EGN = "8001010000"
    }

    /** A local adapter that echoes what it was sent; and a capability that sends the question to it. */
    class LocalEcho : ModelPort {
        val sent = mutableListOf<String>()
        override val identity = ModelIdentity("test", "local-echo", "1")
        override val locality = Locality.LOCAL
        override fun complete(prompt: String): String = prompt.also { sent += it }
    }

    @TestConfiguration
    class Fixture {
        @Bean fun model() = LocalEcho()

        @Bean
        fun echoingDrafter() = object : CapabilityHandler {
            override val capability = Capability.DISPLAY_TALLY
            override fun handle(request: CapabilityRequest, call: AgentCall): Output? {
                call.retrieved(listOf(SOURCE))
                val reply = call.complete(request.input) ?: return null
                return Output.Proposal(reply, "assembly.notice", Grounding(listOf(SOURCE), listOf("PM-AI-013")), figures = listOf(IBAN, EGN))
            }
        }
    }

    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var log: ProcessingModeLog
    @Autowired lateinit var modes: ProcessingModes
    @Autowired lateinit var dispatcher: CapabilityDispatcher
    @Autowired lateinit var model: LocalEcho
    @Autowired lateinit var clock: Clock
    @Autowired lateinit var cipher: zues.app.FieldCipher

    private val by = Login("https://id.example.test/realms/domuvai", "manager")
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(clock.instant()))
    private fun entrance(): UUID = registry.registerEntrance(RegisterEntrance("ул. Шипка 5", "В", "GA")).entranceId
    private fun <T> within(entrance: UUID, work: () -> T): T = EntranceScope.within(EntranceScope.of(entrance), work)

    @Test
    fun `PM-AI-013 an entrance without a mode is OFF - a mode is dated, added only, and read in its own entrance alone`() {
        val (a, b) = entrance() to entrance()
        assertThat(within(a) { modes.inForce(a, today) }).isEqualTo(ProcessingMode.OFF)
        within(a) { log.record(a, ProcessingMode.LOCAL_ONLY, today, "само локален модел", by, "BM") }
        assertThat(within(a) { modes.inForce(a, today) to modes.inForce(a, today.minusDays(1)) }).isEqualTo(ProcessingMode.LOCAL_ONLY to ProcessingMode.OFF)
        assertThat(within(b) { modes.inForce(a, today) }).isEqualTo(ProcessingMode.OFF)   // row-level security hides another entrance's
        // refused before row-level security is reached: the cipher uses no key outside the work's scope (PM-SEC-010)
        assertThatThrownBy { within(b) { log.record(a, ProcessingMode.LOCAL_ONLY, today, "чужд вход", by, "BM") } }.hasMessageContaining("outside this work's scope")
        within(a) { log.record(a, ProcessingMode.OFF, today, "изключен", by, "BM") }   // the later of one day's rows stands
        assertThat(within(a) { modes.inForce(a, today) }).isEqualTo(ProcessingMode.OFF)
        assertThatThrownBy { jdbc.update("UPDATE agent.processing_mode_log SET mode = 'EXTERNAL_EU' WHERE entrance_id = ?", a) }.hasMessageContaining("none is changed")
        // EXTERNAL_EU recorded straight into the log still resolves OFF with no provider agreement in force (none is recorded here)
        within(a) { log.record(a, ProcessingMode.EXTERNAL_EU, today, "доставчик в ЕС", by, "BM") }
        assertThat(within(a) { modes.inForce(a, today) }).isEqualTo(ProcessingMode.OFF)
    }

    @Test
    fun `PM-AI-013 the interaction keeps the minimised prompt and the token map's hash - never the raw value`() {
        val e = entrance()
        within(e) { log.record(e, ProcessingMode.LOCAL_ONLY, today, "само локален модел", by, "BM") }
        val question = "Сметка $IBAN, ЕГН $EGN"
        val done = within(e) { dispatcher.kept(CapabilityRequest(Capability.DISPLAY_TALLY, e, RequestingSubject(by.issuer, by.subject), question)) }
        assertThat((done.dispatched as Dispatched.Done).output.text).isEqualTo(question)   // re-filled locally
        assertThat(model.sent.last()).doesNotContain(IBAN, EGN)
        val row = within(e) { cipher.opened("agent.interaction", jdbc.queryForMap("SELECT * FROM agent.interaction WHERE id = ?", done.interactionId)) }
        listOf("prompt", "reply", "output", "released", "question").forEach { column ->
            assertThat(row[column] as String?).describedAs(column).isNotNull().doesNotContain(IBAN).doesNotContain(EGN)
            assertThat(row["${column}_sealed"]).describedAs("$column, sealed").isNotNull()   // and kept only sealed (PM-SEC-010)
        }
        assertThat(row["token_map_hash"] as String).matches("[0-9a-f]{64}")
    }
}
