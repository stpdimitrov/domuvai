package zues.app.agent

import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.agent.internal.CapabilityDemotion
import zues.app.agent.internal.Rate
import zues.app.agent.internal.sha256Hex
import zues.app.assembly.NoticeReleased
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegistryService
import java.time.Clock
import java.time.Duration
import java.util.UUID

/**
 * PM-AI-014 end to end (ADR-016 §2.8): an AUTONOMOUS capability's drafts are released, as drafted or edited, through
 * assembly's NoticeReleased; the agent measures the releases per entrance and model version and demotes one way.
 * Threshold one half over thirty days — the fixture's product settings. Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@Import(AgentDemotionIT.Fixture::class)
class AgentDemotionIT {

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
            registry.add("domuvai.agent.demotion.correction-threshold") { "0.5" }
            registry.add("domuvai.agent.demotion.window") { "P30D" }
        }

        val SOURCE: UUID = UUID.fromString("0b6c1f4e-2d3a-4e5f-8a9b-1c2d3e4f5a6b")
        const val DRAFT = "Покана за общо събрание на етажната собственост."
    }

    /** A model whose version a test switches, and an AUTONOMOUS capability that drafts — so it has releases to measure. */
    class SwitchedModel : ModelPort {
        @Volatile var version = "v1"
        override val identity get() = ModelIdentity("test", "test-model", version)
        override fun complete(prompt: String): String? = null
    }

    @TestConfiguration
    class Fixture {
        @Bean fun model() = SwitchedModel()

        @Bean
        fun tallyDrafter() = object : CapabilityHandler {
            override val capability = Capability.DISPLAY_TALLY
            override fun handle(request: CapabilityRequest, call: AgentCall): Output {
                call.retrieved(listOf(SOURCE))
                return Output.Proposal(DRAFT, "assembly.notice", Grounding(listOf(SOURCE), listOf("PM-GA-004")))
            }
        }
    }

    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var dispatcher: CapabilityDispatcher
    @Autowired lateinit var demotion: CapabilityDemotion
    @Autowired lateinit var events: ApplicationEventPublisher
    @Autowired lateinit var transactions: PlatformTransactionManager
    @Autowired lateinit var model: SwitchedModel
    @Autowired lateinit var clock: Clock
    @Autowired lateinit var log: zues.app.agent.internal.CapabilityClassLog

    @BeforeEach fun firstModel() { model.version = "v1" }

    private val asking = RequestingSubject("https://id.example.test/realms/domuvai", "chair-of-board")
    private fun entrance(): UUID = registry.registerEntrance(RegisterEntrance("ул. Шипка 5", "В", "GA")).entranceId

    private fun draft(entrance: UUID): UUID = EntranceScope.within(EntranceScope.of(entrance)) {
        (dispatcher.dispatch(CapabilityRequest(Capability.DISPLAY_TALLY, entrance, asking, "")) as Dispatched.Done).proposalId!!
    }

    private fun released(entrance: UUID, proposal: UUID, edited: Boolean, at: java.time.Instant = clock.instant()) = NoticeReleased(
        UUID.randomUUID(), entrance, UUID.randomUUID(), proposal, sha256Hex(DRAFT), sha256Hex(if (edited) "$DRAFT Поправена." else DRAFT),
        at, "https://id.example.test/realms/domuvai", "the-releaser",
    )

    private fun <T> asSystem(work: () -> T): T = EntranceScope.within(EntranceScope.System("test: read the whole record"), work)

    private fun deliver(event: NoticeReleased) {
        EntranceScope.within(EntranceScope.of(event.entranceId)) {
            TransactionTemplate(transactions).executeWithoutResult { events.publishEvent(event) }
        }
        await().until { asSystem { jdbc.queryForObject("SELECT count(*) FROM event_publication WHERE completion_date IS NULL", Int::class.java) } == 0 }
    }

    private fun release(entrance: UUID, edited: Boolean) = deliver(released(entrance, draft(entrance), edited))

    private fun demotions(entrance: UUID): List<Map<String, Any>> = asSystem {
        jdbc.queryForList(
            "SELECT capability, cls, by_issuer, by_subject FROM agent.capability_class_log WHERE entrance_id = ?", entrance,
        )
    }

    private fun notices(entrance: UUID): Int = asSystem {
        jdbc.queryForObject(
            "SELECT count(*) FROM event_publication WHERE event_type = ? AND serialized_event LIKE ?",
            Int::class.java, CapabilityDemoted::class.java.name, "%$entrance%",
        )!!
    }

    private fun classOf(entrance: UUID) = EntranceScope.within(EntranceScope.of(entrance)) { dispatcher.classInForce(entrance, Capability.DISPLAY_TALLY) }

    @Test
    fun `PM-AI-014 a capability past the correction threshold is demoted and CapabilityDemoted is raised through the outbox`() {
        val a = entrance()
        val b = entrance()
        assertThat(classOf(a)).isEqualTo(CapabilityClass.AUTONOMOUS)
        release(a, edited = true)   // one of one corrected: past one half
        assertThat(demotions(a)).containsExactly(
            mapOf("capability" to "DISPLAY_TALLY", "cls" to "HUMAN_RELEASE", "by_issuer" to CapabilityDemotion.DEMOTED_BY_ISSUER, "by_subject" to CapabilityDemotion.DEMOTED_BY_SUBJECT),
        )
        assertThat(classOf(a)).isEqualTo(CapabilityClass.HUMAN_RELEASE)
        assertThat(notices(a)).isEqualTo(1)
        // another entrance's class is its own
        assertThat(classOf(b)).isEqualTo(CapabilityClass.AUTONOMOUS)
        assertThat(demotions(b)).isEmpty()
    }

    @Test
    fun `PM-AI-014 a draft released unchanged counts as acceptance and demotes nothing`() {
        val a = entrance()
        release(a, edited = false)
        release(a, edited = false)
        val metrics = EntranceScope.within(EntranceScope.of(a)) {
            demotion.metrics(a, Capability.DISPLAY_TALLY, model.identity, clock.instant().minus(Duration.ofDays(30)))
        }
        assertThat(metrics.acceptance).isEqualTo(Rate.Measured(2, 2))
        assertThat(metrics.correction).isEqualTo(Rate.Measured(0, 2))
        assertThat((metrics.escalation as Rate.Measured).count).isZero()   // nobody handed one to the manager
        assertThat(demotions(a)).isEmpty()
        assertThat(classOf(a)).isEqualTo(CapabilityClass.AUTONOMOUS)
    }

    @Test
    fun `PM-AI-014 a new model version restarts the count`() {
        val a = entrance()
        repeat(3) { release(a, edited = false) }
        model.version = "v2"
        release(a, edited = true)   // one of four overall, but one of one for v2: past one half
        assertThat(demotions(a)).singleElement().satisfies({ assertThat(it["cls"]).isEqualTo("HUMAN_RELEASE") })
        val v1 = EntranceScope.within(EntranceScope.of(a)) {
            demotion.metrics(a, Capability.DISPLAY_TALLY, ModelIdentity("test", "test-model", "v1"), clock.instant().minus(Duration.ofDays(30)))
        }
        assertThat(v1.correction).isEqualTo(Rate.Measured(0, 3))
    }

    @Test
    fun `PM-AI-014 a re-run writes no second demotion row`() {
        val a = entrance()
        val proposal = draft(a)
        val first = released(a, proposal, edited = true)
        deliver(first)
        deliver(first)                // redelivered
        release(a, edited = true)     // and another correction after the demotion
        assertThat(EntranceScope.within(EntranceScope.of(a)) { demotion.check(a, Capability.DISPLAY_TALLY) }).isNull()
        assertThat(demotions(a)).hasSize(1)
        assertThat(notices(a)).isEqualTo(1)
    }

    @Test
    fun `PM-AI-014 a correction released before the window opened is not counted`() {
        val a = entrance()
        deliver(released(a, draft(a), edited = true, at = clock.instant().minus(Duration.ofDays(31))))
        assertThat(demotions(a)).isEmpty()
        assertThat(classOf(a)).isEqualTo(CapabilityClass.AUTONOMOUS)
        val metrics = EntranceScope.within(EntranceScope.of(a)) {
            demotion.metrics(a, Capability.DISPLAY_TALLY, model.identity, clock.instant().minus(Duration.ofDays(30)))
        }
        assertThat(metrics.correction).isEqualTo(Rate.Measured(0, 0))
    }

    @Test
    fun `PM-AI-014 a demotion is one way - no later row records AUTONOMOUS again`() {
        val a = entrance()
        release(a, edited = true)
        val today = java.time.LocalDate.parse(zues.kernel.toSofiaDate(clock.instant()))
        EntranceScope.within(EntranceScope.of(a)) {
            org.assertj.core.api.Assertions.assertThatThrownBy {
                log.record(a, Capability.DISPLAY_TALLY, CapabilityClass.AUTONOMOUS, today.plusDays(1), "обратно", asking.issuer, asking.subject)
            }.isInstanceOf(zues.app.agent.internal.LooserThanRegistry::class.java)
            // nor past the code, straight into the table as the agent's role
            org.assertj.core.api.Assertions.assertThatThrownBy {
                TransactionTemplate(transactions).execute {
                    jdbc.execute("SET LOCAL ROLE ${zues.app.agent.internal.CapabilityClassLog.AGENT_ROLE}")
                    jdbc.update(
                        """INSERT INTO agent.capability_class_log (id, entrance_id, capability, cls, in_force_from, reason, by_issuer, by_subject, recorded_at, law_version, engine_version)
                           VALUES (?, ?, 'DISPLAY_TALLY', 'AUTONOMOUS', ?, 'обратно', 'i', 's', now(), 'v', 'e')""",
                        UUID.randomUUID(), a, today.plusDays(1),
                    )
                }
            }.hasStackTraceContaining("capability_class_log_never_autonomous")
        }
        assertThat(asSystem { jdbc.queryForObject("SELECT engine_version FROM agent.capability_class_log WHERE entrance_id = ?", String::class.java, a) })
            .isEqualTo(zues.law.ENGINE_VERSION)
        assertThat(EntranceScope.within(EntranceScope.of(a)) { dispatcher.classInForce(a, Capability.DISPLAY_TALLY) }).isEqualTo(CapabilityClass.HUMAN_RELEASE)
    }
}
