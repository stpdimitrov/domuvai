package zues.app.agent

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import zues.app.EntranceScope
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** PM-AI-011 ⚠: what every answer says of itself, with the interaction it is kept as (ADR-016 §2.10). */
class DisclosureTest {

    private val entrance = UUID.randomUUID()
    private val clock = Clock.fixed(Instant.parse("2026-12-26T22:30:00Z"), ZoneOffset.UTC)
    private val asking = RequestingSubject("https://id.example.test/realms/domuvai", "resident")
    private val source = UUID.randomUUID()
    private val kept = mutableListOf<UUID>()

    private class Answering(private val output: Output?) : CapabilityHandler {
        override val capability = Capability.DISPLAY_TALLY
        override fun handle(request: CapabilityRequest, call: AgentCall): Output? { output?.let { call.retrieved(it.grounding.sourceIds) }; return output }
    }

    private fun answer(output: Output?): AgentAnswer {
        val dispatcher = CapabilityDispatcher(
            listOf(Answering(output)), { _, _, _ -> null }, clock, { _, _ -> UUID.randomUUID() }, { true },
            { UUID.randomUUID().also(kept::add) }, OffModel, { it() }, DemotionTest.SET,
        )
        val result = EntranceScope.within(EntranceScope.of(entrance)) { dispatcher.kept(CapabilityRequest(Capability.DISPLAY_TALLY, entrance, asking, "?")) }
        assertThat(result.interactionId).isEqualTo(kept.last())   // the id is the row the dispatch was kept as
        return when (val d = result.dispatched) {
            is Dispatched.Done -> disclosed(entrance, result, d.output.text, d.output.grounding)
            is Dispatched.Refused -> disclosed(entrance, result, d.answer!!, null)
        }
    }

    @Test
    fun `PM-AI-011 every answer discloses the assistant and offers the route to the manager`() {
        val grounded = answer(Output.Answer("за: 61,2 %", Grounding(listOf(source), emptyList()), listOf("61,2")))
        val notInRecords = answer(null)
        assertThat(grounded.grounded).isTrue()
        assertThat(notInRecords.answer).isEqualTo(NOT_IN_RECORDS)
        listOf(grounded, notInRecords).forEach { a ->
            assertThat(a.disclosure.automated).isTrue()
            assertThat(a.disclosure.text).isEqualTo(AGENT_DISCLOSURE).contains("автоматизиран асистент").contains("управителя")
            assertThat(a.disclosure.escalation)
                .isEqualTo(EscalationRoute("POST", "/api/agent/entrances/$entrance/escalations", a.interactionId))
        }
        assertThat(grounded.interactionId).isNotEqualTo(notInRecords.interactionId)
    }

    @Test
    fun `PM-AI-011 a failed dispatch kept as an interaction names it, and dispatch still throws the failure itself`() {
        val boom = object : CapabilityHandler {
            override val capability = Capability.DISPLAY_TALLY
            override fun handle(request: CapabilityRequest, call: AgentCall): Output? = throw IllegalStateException("boom")
        }
        val dispatcher = CapabilityDispatcher(
            listOf(boom), { _, _, _ -> null }, clock, { _, _ -> UUID.randomUUID() }, { true },
            { UUID.randomUUID().also(kept::add) }, OffModel, { it() }, DemotionTest.SET,
        )
        val request = CapabilityRequest(Capability.DISPLAY_TALLY, entrance, asking, "?")
        EntranceScope.within(EntranceScope.of(entrance)) {
            assertThatThrownBy { dispatcher.kept(request) }.isInstanceOfSatisfying(DispatchFailed::class.java) {
                assertThat(it.interactionId).isEqualTo(kept.last())
                assertThat(it.cause).hasMessage("boom")
            }
            assertThatThrownBy { dispatcher.dispatch(request) }.isInstanceOf(IllegalStateException::class.java).hasMessage("boom")
        }
        assertThat(disclosure(entrance, kept.last()).escalation.interactionId).isEqualTo(kept.last())
    }
}
