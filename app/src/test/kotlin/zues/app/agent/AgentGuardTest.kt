package zues.app.agent

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import zues.app.EntranceScope
import zues.app.agent.internal.Interaction
import zues.app.agent.internal.Verdict
import zues.law.LawReads
import zues.law.constantInForce
import zues.law.statutoryDeadline
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** The output guard and the interaction evidence around the one dispatcher (ADR-016 §2.5, §2.7), the log faked. */
class AgentGuardTest {

    private val entrance = UUID.randomUUID()
    private val clock = Clock.fixed(Instant.parse("2026-12-26T22:30:00Z"), ZoneOffset.UTC)   // 27 December in Sofia
    private val day = "2026-12-27"
    private val asking = RequestingSubject("https://id.example.test/realms/domuvai", "resident")
    private val source = UUID.fromString("00000000-0000-0000-0000-000000000042")
    private fun cites(vararg rules: String) = Grounding(listOf(source), rules.toList())

    private var before: EntranceScope? = null
    @BeforeEach fun scoped() { before = EntranceScope.enter(EntranceScope.of(entrance)) }
    @AfterEach fun unscoped() = EntranceScope.restore(before)

    private val logged = mutableListOf<Interaction>()

    /** A handler that asks the model once, then shapes what it said — or answers nothing. */
    private class Asking(override val capability: Capability, val shape: (String?) -> Output?) : CapabilityHandler {
        override fun handle(request: CapabilityRequest, call: AgentCall): Output? =
            shape(call.complete("въпрос: ${request.input}"))?.also { call.retrieved(it.grounding.sourceIds) }
    }

    private fun model(reply: String?) = object : ModelPort {
        override val identity = ModelIdentity("test", "fake", "1")
        override val locality = Locality.LOCAL
        override fun complete(prompt: String) = reply
    }

    private fun dispatcher(handler: CapabilityHandler, port: ModelPort = OffModel) =
        CapabilityDispatcher(listOf(handler), { _, _, _ -> null }, clock, { _, _ -> UUID.randomUUID() }, { true }, { logged += it; UUID.randomUUID() }, port, { it() }, DemotionTest.SET,
            modes = { _, _ -> ProcessingMode.LOCAL_ONLY })

    private fun ask(capability: Capability, handler: CapabilityHandler, port: ModelPort = OffModel) =
        dispatcher(handler, port).dispatch(CapabilityRequest(capability, entrance, asking, "кворум"))

    private fun answering(text: String, grounding: Grounding = cites("PM-GA-013"), figures: List<String> = emptyList()) =
        Asking(Capability.ANSWER_GROUNDED_QUESTION) { Output.Answer(text, grounding, figures) }

    @Test
    fun `PM-AI-004 a stray numeral blocks the output, the person gets the not-in-records answer and the block is logged`() {
        listOf(
            "кворумът е 77 %", "кворумът е ٧٧ %", "вижте PM-GA-012", "дължите 12,40 €",   // digits, of any script; an uncited rule id
            "с ⅔ от гласовете", "решение по т. Ⅻ",                                         // a fraction sign, a number letter
            "по раздел XIV", "решено с VI гласа",                                          // a Roman numeral as a word
            "с две трети от идеалните части", "половината от собствениците", "шестдесетте минути", "една четвърт",   // number words
            "отлага се с {{rule:PM-GA-013 минути", "вижте }} тук",                         // an unfinished slot
        ).forEach { text ->
            logged.clear()
            val refused = ask(Capability.ANSWER_GROUNDED_QUESTION, answering(text)) as Dispatched.Refused
            assertThat(refused.rules).describedAs(text).containsExactly("PM-AI-004")
            assertThat(refused.answer).isEqualTo(NOT_IN_RECORDS)
            val row = logged.single()
            assertThat(row.verdict).isEqualTo(Verdict.BLOCKED)
            assertThat(row.output!!.text).isEqualTo(text)   // what was blocked is kept, as evidence
            assertThat(row.released).isEqualTo(NOT_IN_RECORDS)
        }
        // an unconfirmed constant, a rule the answer does not cite, and an unknown slot form are never filled
        listOf("{{rule:PM-GA-013:GA_REDUCED_QUORUM_PCT}}", "{{rule:PM-GA-014:GA_LAST_SITTING_AFTER_DAYS}}", "{{law:GA_POSTPONE_MINUTES}}").forEach {
            assertThat((ask(Capability.ANSWER_GROUNDED_QUESTION, answering(it)) as Dispatched.Refused).rules).describedAs(it).containsExactly("PM-AI-004")
        }
    }

    @Test
    fun `PM-AI-004 a record figure licenses only itself as fetched, and a majority named without a figure passes`() {
        val meeting = answering("Събранието е на 12 януари; мнозинство решава.", figures = listOf("12 януари"))
        assertThat(ask(Capability.ANSWER_GROUNDED_QUESTION, meeting)).isInstanceOf(Dispatched.Done::class.java)
        // the same figure does not license a bare 12 elsewhere in the text
        val bare = answering("Събранието е на 12 януари, в 12 ч.", figures = listOf("12 януари"))
        assertThat((ask(Capability.ANSWER_GROUNDED_QUESTION, bare) as Dispatched.Refused).reason).contains("[12]")
    }

    @Test
    fun `PM-AI-004 a rendered slot passes with the law's value for the legal day and its rule id, beside records and citations`() {
        val text = "Отлага се с {{rule:PM-GA-013:GA_POSTPONE_MINUTES}} минути (PM-GA-013, запис $source); дължите 12,40 €."
        val done = ask(Capability.ANSWER_GROUNDED_QUESTION, answering(text, figures = listOf("12,40 €"))) as Dispatched.Done
        val value = constantInForce("GA_POSTPONE_MINUTES", day)!!.value   // the law's figure, never one typed here
        assertThat(done.output.text).isEqualTo("Отлага се с $value (PM-GA-013) минути (PM-GA-013, запис $source); дължите 12,40 €.")
        assertThat(logged.single().verdict).isEqualTo(Verdict.PASSED)
        assertThat(logged.single().released).isEqualTo(done.output.text)
        assertThat(logged.single().output!!.text).isEqualTo(text)
    }

    @Test
    fun `PM-AI-007 every dispatch is logged once, with its prompt, model, class and outcome`() {
        val handler = Asking(Capability.ANSWER_GROUNDED_QUESTION) { reply -> reply?.let { Output.Answer(it, cites("PM-GA-013")) } }
        ask(Capability.ANSWER_GROUNDED_QUESTION, handler, model("Отговор от записите."))
        ask(Capability.COMPUTE_DUE_DATE, handler)                         // prohibited: refused before any handler
        ask(Capability.DISPLAY_TALLY, handler)                            // not built
        assertThat(logged.map { it.request.capability }).containsExactly(
            Capability.ANSWER_GROUNDED_QUESTION, Capability.COMPUTE_DUE_DATE, Capability.DISPLAY_TALLY,
        )
        val answered = logged[0]
        assertThat(answered.prompt).isEqualTo("въпрос: кворум")
        assertThat(answered.reply).isEqualTo("Отговор от записите.")
        assertThat(answered.model).isEqualTo(ModelIdentity("test", "fake", "1"))
        assertThat(answered.cls).isEqualTo(CapabilityClass.AUTONOMOUS)
        assertThat(answered.released).isEqualTo("Отговор от записите.")
        assertThat(logged.drop(1).map { it.verdict to it.prompt }).containsOnly(Verdict.NOT_RUN to null)
        assertThat(logged[1].cls).isEqualTo(CapabilityClass.PROHIBITED)
        // the model's reply as it came, though the handler rewrote it; and the records retrieved, cited or not
        logged.clear()
        val other = UUID.randomUUID()
        val rewriting = object : CapabilityHandler {
            override val capability = Capability.ANSWER_GROUNDED_QUESTION
            override fun handle(request: CapabilityRequest, call: AgentCall): Output {
                call.retrieved(listOf(source, other))
                call.complete("въпрос")
                return Output.Answer("Друг отговор.", cites("PM-GA-013"))
            }
        }
        ask(Capability.ANSWER_GROUNDED_QUESTION, rewriting, model("Отговор на модела."))
        assertThat(logged.single().reply).isEqualTo("Отговор на модела.")
        assertThat(logged.single().retrieved).containsExactlyInAnyOrder(source, other)
        // a dispatch out of its one entrance is kept too, with no content
        logged.clear()
        EntranceScope.within(EntranceScope.Entrances(setOf(entrance, other))) { ask(Capability.ANSWER_GROUNDED_QUESTION, handler) }
        assertThat(logged.single().let { listOf(it.verdict, it.prompt, it.output, it.reason) })
            .containsExactly(Verdict.NOT_RUN, null, null, "the agent runs only in the asking person's one entrance")
        // a handler that fails is kept too, and the failure still reaches the caller
        logged.clear()
        val failing = Asking(Capability.ANSWER_GROUNDED_QUESTION) { error("the records could not be read") }
        org.assertj.core.api.Assertions.assertThatThrownBy { ask(Capability.ANSWER_GROUNDED_QUESTION, failing) }.isInstanceOf(IllegalStateException::class.java)
        assertThat(logged.single().reason).isEqualTo("failed: java.lang.IllegalStateException")
    }

    @Test
    fun `PM-AI-005 with the model off the answer is the not-in-records sentence, and the interaction is still logged`() {
        val handler = Asking(Capability.ANSWER_GROUNDED_QUESTION) { reply -> reply?.let { Output.Answer(it, cites("PM-GA-013")) } }
        val refused = ask(Capability.ANSWER_GROUNDED_QUESTION, handler) as Dispatched.Refused
        assertThat(refused.answer).isEqualTo(NOT_IN_RECORDS)
        assertThat(refused.rules).containsExactly("PM-AI-005")
        val row = logged.single()
        assertThat(row.model).isEqualTo(OffModel.identity)
        assertThat(row.prompt).isEqualTo("въпрос: кворум")
        assertThat(row.verdict to row.released).isEqualTo(Verdict.NOT_RUN to NOT_IN_RECORDS)
    }

    @Test
    fun `PM-AI-009 the model off or on, the due date is the engine's, and a date the model types is blocked`() {
        val law = LawReads.live()
        val due = statutoryDeadline("2027-01-04", law.intOn("PAYMENT_TERM_DAYS", day), day)   // the engine's, through the one utility
        val drafter = Asking(Capability.DRAFT_TASK_TEXT) { reply ->
            Output.Proposal("${reply ?: "Платете вноската"}. Срок: $due", "compliance.task", cites("PM-DEBT-002"), listOf(due))
        }
        val off = ask(Capability.DRAFT_TASK_TEXT, drafter) as Dispatched.Done
        val on = ask(Capability.DRAFT_TASK_TEXT, drafter, model("Моля, платете вноската")) as Dispatched.Done
        assertThat(listOf(off, on).map { it.output.text.substringAfter("Срок: ") }).containsOnly(due)
        // a model that computes a date of its own never gets it out
        val typed = ask(Capability.DRAFT_TASK_TEXT, drafter, model("Платете до 2027-01-31")) as Dispatched.Refused
        assertThat(typed.rules).containsExactly("PM-AI-004")
    }
}
