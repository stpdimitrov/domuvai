package zues.app.agent

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import zues.app.EntranceScope
import zues.app.agent.internal.CapabilityMetrics
import zues.app.agent.internal.DemotionSettings
import zues.app.agent.internal.Rate
import java.math.BigDecimal
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** PM-AI-014's settings, the class they leave in force, and the measured rates (ADR-016 §2.8) — no database. */
class DemotionTest {

    companion object {
        /** A test's settings: product numbers of the fixture, not law, and nothing the deployment inherits. */
        val SET = DemotionSettings(BigDecimal("0.5"), Duration.ofDays(30))
    }

    private val entrance = UUID.randomUUID()
    private val clock = Clock.fixed(Instant.parse("2026-12-26T22:30:00Z"), ZoneOffset.UTC)
    private val asking = RequestingSubject("https://id.example.test/realms/domuvai", "resident")
    private val source = UUID.randomUUID()
    private val answering = object : CapabilityHandler {
        override val capability = Capability.ANSWER_GROUNDED_QUESTION
        override fun handle(request: CapabilityRequest, call: AgentCall): Output {
            call.retrieved(listOf(source))
            return Output.Answer("Отговор от документите.", Grounding(listOf(source), listOf("PM-GA-004")))
        }
    }

    private fun dispatcher(settings: DemotionSettings) = CapabilityDispatcher(
        listOf(answering), { _, _, _ -> null }, clock, { _, _ -> UUID.randomUUID() }, { true }, { UUID.randomUUID() }, OffModel, { it() }, settings,
    )

    private var before: EntranceScope? = null
    @BeforeEach fun scoped() { before = EntranceScope.enter(EntranceScope.of(entrance)) }
    @AfterEach fun unscoped() = EntranceScope.restore(before)

    @Test
    fun `PM-AI-014 with the threshold and window unset no capability runs AUTONOMOUS`() {
        val unset = dispatcher(DemotionSettings.UNSET)
        Capability.entries.filter { it.cls == CapabilityClass.AUTONOMOUS }.forEach {
            assertThat(unset.classInForce(entrance, it)).describedAs("$it").isEqualTo(CapabilityClass.HUMAN_RELEASE)
        }
        val refused = unset.dispatch(CapabilityRequest(Capability.ANSWER_GROUNDED_QUESTION, entrance, asking, "въпрос"))
        assertThat(refused).isInstanceOf(Dispatched.Refused::class.java)
        assertThat((refused as Dispatched.Refused).cls).isEqualTo(CapabilityClass.HUMAN_RELEASE)
        // set, the registry's class holds again
        val set = dispatcher(SET)
        assertThat(set.classInForce(entrance, Capability.ANSWER_GROUNDED_QUESTION)).isEqualTo(CapabilityClass.AUTONOMOUS)
        assertThat(set.dispatch(CapabilityRequest(Capability.ANSWER_GROUNDED_QUESTION, entrance, asking, "въпрос"))).isInstanceOf(Dispatched.Done::class.java)
        // and a stricter class is never loosened by the settings
        assertThat(set.classInForce(entrance, Capability.DRAFT_NOTICE)).isEqualTo(CapabilityClass.HUMAN_RELEASE)
    }

    @Test
    fun `PM-AI-014 the threshold and window are set together or not at all, the threshold a share from 0 to 1`() {
        assertThat(DemotionSettings("", "").isSet).isFalse()
        assertThat(DemotionSettings("0.25", "P30D").let { it.correctionThreshold to it.window }).isEqualTo(BigDecimal("0.25") to Duration.ofDays(30))
        assertThatThrownBy { DemotionSettings("0.25", "") }.hasMessageContaining("set together")
        assertThatThrownBy { DemotionSettings("", "P30D") }.hasMessageContaining("set together")
        assertThatThrownBy { DemotionSettings("1.5", "P30D") }.hasMessageContaining("from 0 to 1")
        assertThatThrownBy { DemotionSettings("0.25", "PT0S") }.hasMessageContaining("positive")
    }

    private fun metrics(released: Int, corrected: Int, asked: Int = released, escalated: Int = 0) =
        CapabilityMetrics(entrance, Capability.ANSWER_GROUNDED_QUESTION, OffModel.identity, clock.instant(), released, corrected, asked, escalated)

    @Test
    fun `PM-AI-014 a draft released unchanged counts as acceptance, an edited one as correction, and escalation over every interaction`() {
        val m = metrics(released = 3, corrected = 1, asked = 5, escalated = 2)
        assertThat(m.acceptance).isEqualTo(Rate.Measured(2, 3))
        assertThat(m.correction).isEqualTo(Rate.Measured(1, 3))
        assertThat(m.escalation).isEqualTo(Rate.Measured(2, 5)).isNotEqualTo(Rate.NotMeasured)
        // no demotion on escalation: ADR-016 names no threshold for it
        assertThat(metrics(released = 4, corrected = 0, asked = 4, escalated = 4).past(BigDecimal.ZERO)).isFalse()
    }

    @Test
    fun `PM-AI-014 past the threshold is strictly above it, and no release is never past it`() {
        val half = BigDecimal("0.5")
        assertThat(metrics(released = 4, corrected = 2).past(half)).isFalse()
        assertThat(metrics(released = 4, corrected = 3).past(half)).isTrue()
        assertThat(metrics(released = 0, corrected = 0).past(BigDecimal.ZERO)).isFalse()
        assertThat(metrics(released = 1, corrected = 1).past(BigDecimal.ONE)).isFalse()
    }
}
