package zues.app.agent

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import zues.app.EntranceScope
import zues.app.policy.Policy
import zues.app.policy.Role
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** The capability registry and its one dispatcher (ADR-016 §2.3), with the class log faked. */
class CapabilityRegistryTest {

    private val entrance = UUID.randomUUID()
    private val clock = Clock.fixed(Instant.parse("2026-12-26T22:30:00Z"), ZoneOffset.UTC)   // 27 December in Sofia
    private val asking = RequestingSubject("https://id.example.test/realms/domuvai", "resident")
    private fun request(capability: Capability) = CapabilityRequest(capability, entrance, asking, "въпрос")

    private class Fixed(override val capability: Capability, private val output: Output) : CapabilityHandler {
        var calls = 0
        override fun handle(request: CapabilityRequest, call: AgentCall): Output { calls++; call.retrieved(output.grounding.sourceIds); return output }
    }

    /** Every call runs in the asking person's one entrance (PM-AI-006), unless a test names another scope. */
    private var before: EntranceScope? = null
    @BeforeEach fun scoped() { before = EntranceScope.enter(EntranceScope.of(entrance)) }
    @AfterEach fun unscoped() = EntranceScope.restore(before)

    private val CATALOGUE = setOf("PM-GA-004", "PM-GA-013")
    private val grounded = Grounding(listOf(UUID.randomUUID()), listOf("PM-GA-004"))
    private fun draft(text: String) = Output.Proposal(text, "assembly.minutes", grounded)

    /** The proposals the fake writer was handed: the dispatcher's one write. */
    private val written = mutableListOf<Pair<CapabilityRequest, Output.Proposal>>()
    private val proposalId = UUID.randomUUID()

    private fun dispatcher(vararg handlers: CapabilityHandler, recorded: Map<Capability, CapabilityClass> = emptyMap()) =
        CapabilityDispatcher(handlers.toList(), { _, capability, on ->
            assertThat(on).isEqualTo(LocalDate.of(2026, 12, 27))   // the legal day is Sofia's, not the UTC clock's
            recorded[capability]
        }, clock, { request, proposal -> written += request to proposal; proposalId }, { it in CATALOGUE }, { logged += it; UUID.randomUUID() }, OffModel, { it() }, DemotionTest.SET)

    /** The interactions the fake log was handed (PM-AI-007). */
    private val logged = mutableListOf<zues.app.agent.internal.Interaction>()

    private fun prohibited(rule: String) = Capability.entries.filter { it.cls == CapabilityClass.PROHIBITED && rule in it.rules }

    private fun refusedAlways(rule: String) {
        val named = prohibited(rule)
        assertThat(named).describedAs("a PROHIBITED entry names $rule").isNotEmpty()
        val everyOtherHandler = Capability.entries.filter { it.cls != CapabilityClass.PROHIBITED }.map { Fixed(it, draft("чернова")) }
        named.forEach { capability ->
            val dispatched = dispatcher(*everyOtherHandler.toTypedArray()).dispatch(request(capability))
            assertThat(dispatched).isInstanceOf(Dispatched.Refused::class.java)
            assertThat((dispatched as Dispatched.Refused).rules).contains(rule)
        }
        // and no handler for it can be put beside the dispatcher
        named.forEach { capability ->
            assertThatThrownBy { dispatcher(Fixed(capability, draft("x"))) }.hasMessageContaining("no handler")
        }
    }

    @Test
    fun `PM-AI-003 every capability carries a class and cites only rules that exist in the catalogue`() {
        val catalogue = jacksonObjectMapper().readTree(File("..").canonicalFile.resolve("docs/rules.json"))["rules"].map { it["id"].asText() }.toSet()
        assertThat(CapabilityClass.entries.map { it.name }).containsExactly("AUTONOMOUS", "HUMAN_RELEASE", "PROHIBITED")
        Capability.entries.forEach { capability ->
            assertThat(capability.rules).describedAs(capability.name).isNotEmpty()
            assertThat(catalogue).describedAs(capability.name).containsAll(capability.rules)
        }
    }

    @Test
    fun `PM-AI-003 the runtime refuses a call outside the class in force, and a recorded class only ever makes it stricter`() {
        val tally = Fixed(Capability.DISPLAY_TALLY, Output.Answer("за: 61,2 %", grounded, listOf("61,2")))
        assertThat(dispatcher(tally).dispatch(request(Capability.DISPLAY_TALLY))).isEqualTo(Dispatched.Done(CapabilityClass.AUTONOMOUS, Output.Answer("за: 61,2 %", grounded, listOf("61,2"))))

        // demoted for this entrance: the same answer is now refused
        val demoted = dispatcher(tally, recorded = mapOf(Capability.DISPLAY_TALLY to CapabilityClass.HUMAN_RELEASE))
        assertThat(demoted.dispatch(request(Capability.DISPLAY_TALLY))).isInstanceOf(Dispatched.Refused::class.java)
        assertThat(dispatcher(tally, recorded = mapOf(Capability.DISPLAY_TALLY to CapabilityClass.PROHIBITED)).dispatch(request(Capability.DISPLAY_TALLY)))
            .isInstanceOf(Dispatched.Refused::class.java)

        // a looser row (were one ever written) does not loosen it
        val notice = Fixed(Capability.DRAFT_NOTICE, Output.Answer("поканата е публикувана", grounded))
        val loosened = dispatcher(notice, recorded = mapOf(Capability.DRAFT_NOTICE to CapabilityClass.AUTONOMOUS))
        assertThat(loosened.classInForce(entrance, Capability.DRAFT_NOTICE)).isEqualTo(CapabilityClass.HUMAN_RELEASE)
        assertThat(loosened.dispatch(request(Capability.DRAFT_NOTICE))).isInstanceOf(Dispatched.Refused::class.java)

        // a capability with no handler yet is refused, not guessed at
        assertThat(dispatcher().dispatch(request(Capability.ANSWER_GROUNDED_QUESTION))).isEqualTo(
            Dispatched.Refused(CapabilityClass.AUTONOMOUS, Capability.ANSWER_GROUNDED_QUESTION.rules, "not built"),
        )
        assertThatThrownBy { dispatcher(tally, Fixed(Capability.DISPLAY_TALLY, Output.Answer("x", grounded))) }.hasMessageContaining("one handler")
    }

    @Test
    fun `PM-AI-001 the agent cannot hold an office - the capability is prohibited and it has no role in the permission matrix`() {
        refusedAlways("PM-AI-001")
        // "the agent has no role in the permission matrix": every line of it names a person's derived role, none the agent's
        assertThat(Role.entries.map { it.name }).doesNotContain("AGENT", "AI", "ASSISTANT", "BOT")
        assertThat(Policy.MATRIX.map { it.role }.toSet()).isSubsetOf(Role.entries)
    }

    @Test
    fun `PM-AI-002 an act with legal effect is never the agent's - release is prohibited, and a HUMAN_RELEASE capability yields only a proposal`() {
        refusedAlways("PM-AI-002")
        val asAct = Fixed(Capability.DRAFT_MINUTES, Output.Answer("протоколът е публикуван", grounded))
        val refused = dispatcher(asAct).dispatch(request(Capability.DRAFT_MINUTES))
        assertThat(refused).isInstanceOf(Dispatched.Refused::class.java)
        assertThat((refused as Dispatched.Refused).rules).contains("PM-AI-002")

        assertThat(written).describedAs("a refusal writes nothing").isEmpty()

        val asDraft = Fixed(Capability.DRAFT_MINUTES, draft("проект на протокол"))
        val done = EntranceScope.within(EntranceScope.of(entrance)) { dispatcher(asDraft).dispatch(request(Capability.DRAFT_MINUTES)) }
        assertThat(done).isEqualTo(Dispatched.Done(CapabilityClass.HUMAN_RELEASE, draft("проект на протокол"), proposalId))
        assertThat(written.single().second.text).isEqualTo("проект на протокол")   // the exact content goes to the store
    }

    @Test
    fun `PM-AI-005 a proposal with no grounding is refused and never written`() {
        val ungrounded = Fixed(Capability.DRAFT_NOTICE, Output.Proposal("покана", "assembly.notice", Grounding(emptyList(), emptyList())))
        val refused = EntranceScope.within(EntranceScope.of(entrance)) { dispatcher(ungrounded).dispatch(request(Capability.DRAFT_NOTICE)) }
        assertThat(refused).isEqualTo(Dispatched.Refused(CapabilityClass.HUMAN_RELEASE, listOf("PM-AI-005"), "no grounding: that is not in this building's records", NOT_IN_RECORDS))
        assertThat(written).isEmpty()
        // an answer as much as a draft: none ungrounded, and none citing a rule the catalogue in force (faked here) does not have
        val ungroundedAnswer = Fixed(Capability.DISPLAY_TALLY, Output.Answer("за: 61,2 %", Grounding(emptyList(), emptyList()), listOf("61,2")))
        assertThat((dispatcher(ungroundedAnswer).dispatch(request(Capability.DISPLAY_TALLY)) as Dispatched.Refused).rules).containsExactly("PM-AI-005")
        val unknownRule = Fixed(Capability.DISPLAY_TALLY, Output.Answer("за: 61,2 %", Grounding(emptyList(), listOf("PM-SEC-004")), listOf("61,2")))
        assertThat((dispatcher(unknownRule).dispatch(request(Capability.DISPLAY_TALLY)) as Dispatched.Refused).reason).contains("PM-SEC-004")
        // a rule is cited by its id, and one grounding has one canonical form whatever the order cited
        assertThatThrownBy { Grounding(emptyList(), listOf("чл. 13")) }.isInstanceOf(IllegalArgumentException::class.java)
        val a = UUID.fromString("00000000-0000-0000-0000-00000000000a")
        val b = UUID.fromString("00000000-0000-0000-0000-00000000000b")
        assertThat(Grounding(listOf(b, a, b), listOf("PM-GA-013", "PM-GA-004")).canonical())
            .isEqualTo(Grounding(listOf(a, b), listOf("PM-GA-004", "PM-GA-013")).canonical())
            .isEqualTo("""{"rules":["PM-GA-004","PM-GA-013"],"sources":["$a","$b"]}""")
    }

    @Test
    fun `PM-AI-006 the agent runs and writes a proposal only in the asking person's one entrance - never a system scope, a firm's or another entrance's`() {
        val notice = Fixed(Capability.DRAFT_NOTICE, Output.Proposal("покана", "assembly.notice", grounded))
        val tally = Fixed(Capability.DISPLAY_TALLY, Output.Answer("за: 61,2 %", grounded, listOf("61,2")))
        val scopes = listOf(
            EntranceScope.None,
            EntranceScope.System("test: no draft under the system's authority"),
            EntranceScope.Entrances(setOf(entrance, UUID.randomUUID())),   // a firm's portfolio
            EntranceScope.of(UUID.randomUUID()),                            // another entrance
        )
        scopes.forEach { scope ->
            val refused = EntranceScope.within(scope) { dispatcher(notice).dispatch(request(Capability.DRAFT_NOTICE)) }
            assertThat(refused).describedAs(scope.toString()).isInstanceOf(Dispatched.Refused::class.java)
            assertThat((refused as Dispatched.Refused).rules).containsExactly("PM-AI-006")
            assertThat(EntranceScope.within(scope) { dispatcher(tally).dispatch(request(Capability.DISPLAY_TALLY)) }).isInstanceOf(Dispatched.Refused::class.java)
        }
        assertThat(written).isEmpty()
        assertThat(notice.calls + tally.calls).describedAs("refused before the handler ran: nothing read as anyone else").isZero()
        EntranceScope.within(EntranceScope.of(entrance)) { dispatcher(notice).dispatch(request(Capability.DRAFT_NOTICE)) }
        assertThat(written.single().first.onBehalfOf).isEqualTo(asking)   // the asking person's subject, carried to the row
    }

    @Test
    fun `PM-AI-008 the agent posts no entry and moves no money - it may only propose a draft posting`() {
        refusedAlways("PM-AI-008")
        assertThat(Capability.DRAFT_POSTING.cls).isEqualTo(CapabilityClass.HUMAN_RELEASE)
        val posting = Fixed(Capability.DRAFT_POSTING, Output.Answer("осчетоводено", grounded))
        assertThat(dispatcher(posting).dispatch(request(Capability.DRAFT_POSTING))).isInstanceOf(Dispatched.Refused::class.java)
    }

    @Test
    fun `PM-AI-009 a due date is never the agent's to compute - it may draft only the text of a task`() {
        refusedAlways("PM-AI-009")
        assertThat(Capability.DRAFT_TASK_TEXT.cls).isEqualTo(CapabilityClass.HUMAN_RELEASE)
    }

    @Test
    fun `PM-AI-012 the agent cannot vote, decide or hold a proxy - it may display a tally`() {
        refusedAlways("PM-AI-012")
        assertThat(Capability.DISPLAY_TALLY.cls).isEqualTo(CapabilityClass.AUTONOMOUS)
    }

    @Test
    fun `PM-LAW-009 the agent drafts a rule amendment but never approves it`() {
        refusedAlways("PM-LAW-009")
        assertThat(Capability.DRAFT_RULE_AMENDMENT.cls).isEqualTo(CapabilityClass.HUMAN_RELEASE)
        val approving = Fixed(Capability.DRAFT_RULE_AMENDMENT, Output.Answer("правилото е одобрено", grounded))
        assertThat(dispatcher(approving).dispatch(request(Capability.DRAFT_RULE_AMENDMENT))).isInstanceOf(Dispatched.Refused::class.java)
    }
}
