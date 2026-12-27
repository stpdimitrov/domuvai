package zues.app.agent

import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import zues.app.EntranceScope
import zues.app.agent.internal.Interaction
import zues.app.agent.internal.ProcessingModeLog
import zues.app.assembly.Cast
import zues.app.assembly.Represented
import zues.app.assembly.VoteChoice
import zues.app.assembly.tally
import zues.app.compliance.DataCategory
import zues.app.compliance.Register
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Decision
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.app.policy.Role
import zues.app.registry.Holding
import zues.charges.PropertyUnit
import zues.charges.Tariff
import zues.charges.TariffLine
import zues.charges.computeChargeRun
import zues.kernel.IdealParts
import zues.kernel.deadline
import zues.law.AllocationKey
import zues.law.CostStream
import zues.law.majorityRuleOn
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** The entrance's processing mode, and minimisation before the model (PM-AI-013, ADR-016 §2.9). */
class ProcessingModeTest {

    private val entrance = UUID.randomUUID()
    private val clock = Clock.fixed(Instant.parse("2026-12-26T22:30:00Z"), ZoneOffset.UTC)   // 27 December in Sofia
    private val today = LocalDate.parse("2026-12-27")
    private val asking = RequestingSubject("https://id.example.test/realms/domuvai", "resident")
    private val source = UUID.randomUUID()
    private val logged = mutableListOf<Interaction>()

    /** An adapter of [where] that echoes what it was sent, and keeps it. */
    private class Echo(override val locality: Locality?) : ModelPort {
        val sent = mutableListOf<String>()
        override val identity = ModelIdentity("test", "echo", "1")
        override fun complete(prompt: String): String = prompt.also { sent += it }
    }

    private val personal = listOf("Иван Петров", "8001010000", "BG80BNBG96611020345678", "0888 123 456", "ivan.petrov@example.bg")
    private val question = "Данни: Иван Петров, ЕГН 8001010000, IBAN BG80BNBG96611020345678, тел. 0888 123 456, ivan.petrov@example.bg"

    private val echoing = object : CapabilityHandler {
        override val capability = Capability.ANSWER_GROUNDED_QUESTION
        override fun handle(request: CapabilityRequest, call: AgentCall): Output? {
            call.retrieved(listOf(source))
            call.personal(listOf("Иван Петров"))
            val reply = call.complete(request.input) ?: return null
            return Output.Answer(reply, Grounding(listOf(source), listOf("PM-AI-013")), figures = personal)
        }
    }

    private fun dispatcher(port: ModelPort, mode: ProcessingMode?) = CapabilityDispatcher(
        listOf(echoing), { _, _, _ -> null }, clock, { _, _ -> UUID.randomUUID() }, { true }, { logged += it; UUID.randomUUID() }, port, { it() },
        DemotionTest.SET, modes = if (mode == null) ProcessingModesInForce { _, _ -> ProcessingMode.OFF } else ProcessingModesInForce { _, _ -> mode },
    )

    private fun ask(port: ModelPort, mode: ProcessingMode?) =
        dispatcher(port, mode).dispatch(CapabilityRequest(Capability.ANSWER_GROUNDED_QUESTION, entrance, asking, question))

    private var before: EntranceScope? = null
    @BeforeEach fun scoped() { before = EntranceScope.enter(EntranceScope.of(entrance)) }
    @AfterEach fun unscoped() = EntranceScope.restore(before)

    @Test
    fun `PM-AI-013 an entrance switched to local-only keeps every deterministic feature`() {
        val (owner, flat) = UUID.randomUUID() to UUID.randomUUID()
        fun deterministic() = Triple(
            computeChargeRun("e", listOf(PropertyUnit("u1", "ап. 1", IdealParts.of("60.0000"), 0), PropertyUnit("u2", "ап. 2", IdealParts.of("40.0000"), 0)),
                Tariff("e", "2026-12", "2026-12-01", listOf(TariffLine(CostStream.MAINTENANCE, AllocationKey.BY_IDEAL_PARTS, "GA-1", totalMinor = 10_000)))).charges,
            deadline("2026-12-27", 7) { false },
            tally(listOf(Cast(UUID.randomUUID(), owner, flat, BigDecimal("60"), VoteChoice.FOR)), listOf(Holding(owner, flat, "OWN", "-", "60", "60", "DECLARED")),
                Represented(mapOf(flat to BigDecimal("60"), UUID.randomUUID() to BigDecimal("40"))), majorityRuleOn("GENERAL", "2026-12-27")),
        )
        val each = ProcessingMode.entries.associateWith { mode -> ask(Echo(mode.admits()), mode).let { deterministic() } }
        assertThat(each.values.distinct()).hasSize(1)
        assertThat(each.getValue(ProcessingMode.LOCAL_ONLY)).isEqualTo(each.getValue(ProcessingMode.OFF))
        // and nothing deterministic can depend on the mode: no class outside the agent reaches the agent
        val all = ClassFileImporter().withImportOption(ImportOption.DoNotIncludeTests()).importPackages("zues")
        noClasses().that().resideOutsideOfPackage("zues.app.agent..").should().dependOnClassesThat().resideInAPackage("zues.app.agent..")
            .because("PM-AI-013: charges, deadlines and tallies run identically in every processing mode").check(all)
    }

    @Test
    fun `PM-AI-013 an entrance with no processing mode is OFF and no port is called`() {
        val log: ProcessingModeLog = mock()
        val modes = ProcessingModes(log, { _, _ -> true }, mock(), clock)
        assertThat(modes.inForce(entrance, today)).isEqualTo(ProcessingMode.OFF)
        val local = Echo(Locality.LOCAL)
        assertThat(ask(local, null)).isEqualTo(Dispatched.Refused(CapabilityClass.AUTONOMOUS, listOf("PM-AI-005"), "no output: that is not in this building's records", NOT_IN_RECORDS))
        assertThat(local.sent).isEmpty()
        assertThat(logged.single().model).isEqualTo(OffModel.identity)
    }

    @Test
    fun `PM-AI-013 each mode calls only an adapter of its own locality - a mismatch calls none and the refusal is kept`() {
        for (mode in listOf(ProcessingMode.LOCAL_ONLY, ProcessingMode.EXTERNAL_EU)) {
            for (where in listOf(Locality.LOCAL, Locality.EXTERNAL_EU, null)) {
                val port = Echo(where)
                val done = ask(port, mode)
                if (where == mode.admits()) {
                    assertThat(done).describedAs("$mode $where").isInstanceOf(Dispatched.Done::class.java)
                    assertThat(port.sent).hasSize(1)
                } else {
                    assertThat((done as Dispatched.Refused).rules).describedAs("$mode $where").containsExactly("PM-AI-013")
                    assertThat(port.sent).isEmpty()
                    assertThat(logged.last().reason).contains("processing mode $mode admits only")
                }
            }
        }
    }

    @Test
    fun `PM-AI-013 an EGN, an IBAN, a phone, an e-mail and a name never reach the port, are restored in the output, and the log holds none of them`() {
        val port = Echo(Locality.LOCAL)
        val done = ask(port, ProcessingMode.LOCAL_ONLY) as Dispatched.Done
        assertThat(done.output.text).isEqualTo(question)   // re-filled locally
        val sent = port.sent.single()
        personal.forEach { assertThat(sent).doesNotContain(it) }
        assertThat(sent).contains("⟦NAME-1⟧", "⟦EMAIL-", "⟦IBAN-", "⟦EGN-", "⟦PHONE-")
        val kept = logged.single()
        listOfNotNull(kept.prompt, kept.reply, kept.output?.text, kept.released, kept.question).forEach { text -> personal.forEach { assertThat(text).doesNotContain(it) } }
        assertThat(kept.tokenMapHash).matches("[0-9a-f]{64}")
        // the same values give the same tokens within one interaction, so a repeated value is one token
        val again = zues.app.agent.internal.Minimiser()
        assertThat(again.minimise("BG80BNBG96611020345678 и BG80BNBG96611020345678")).isEqualTo("⟦IBAN-1⟧ и ⟦IBAN-1⟧")
    }

    @Test
    fun `PM-AI-013 EXTERNAL_EU is refused without the processing agreement on file, LOCAL_ONLY needs none`() {
        val log: ProcessingModeLog = mock()
        val policy: Policy = mock()
        val manager = Asking(Login("https://id.example.test/realms/domuvai", "manager"), UUID.randomUUID())
        whenever(policy.decide(manager, Action.SET_PROCESSING_MODE, Resource.OfEntrance(entrance), today)).thenReturn(Decision(true, "PM-AI-013", Role.BM, Policy.MATRIX_VERSION))
        val modes = ProcessingModes(log, { _, _ -> false }, policy, clock)
        assertThatThrownBy { modes.record(manager, entrance, ProcessingMode.EXTERNAL_EU, "доставчик в ЕС") }
            .isInstanceOf(ProcessingModeRefused::class.java).hasMessageContaining("processing agreement")
        verify(log, never()).record(any(), eq(ProcessingMode.EXTERNAL_EU), any(), any(), any(), any())
        modes.record(manager, entrance, ProcessingMode.LOCAL_ONLY, "само локален модел")
        verify(log).record(entrance, ProcessingMode.LOCAL_ONLY, today, "само локален модел", manager.login!!, "BM")
        // a recorded EXTERNAL_EU whose agreement is no longer on file resolves to OFF
        whenever(log.recorded(entrance, today)).thenReturn(ProcessingMode.EXTERNAL_EU)
        assertThat(modes.inForce(entrance, today)).isEqualTo(ProcessingMode.OFF)
        assertThat(ProcessingModes(log, { _, _ -> true }, policy, clock).inForce(entrance, today)).isEqualTo(ProcessingMode.EXTERNAL_EU)
        // anybody the matrix does not let record it is refused
        val stranger = Asking(Login("https://id.example.test/realms/domuvai", "stranger"), UUID.randomUUID())
        whenever(policy.decide(stranger, Action.SET_PROCESSING_MODE, Resource.OfEntrance(entrance), today)).thenReturn(Decision(false, "PM-AI-013", null, Policy.MATRIX_VERSION))
        assertThatThrownBy { modes.record(stranger, entrance, ProcessingMode.OFF, "изключен") }.isInstanceOf(ProcessingModeRefused::class.java)
    }

    @Test
    fun `PM-SEC-005 the processing mode log is in the records-of-processing register`() {
        assertThat(Register.TABLES.getValue(DataCategory.ACCESS_AUDIT)).contains("agent.processing_mode_log")
    }
}
