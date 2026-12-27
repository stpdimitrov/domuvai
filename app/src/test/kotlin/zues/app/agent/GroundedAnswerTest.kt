package zues.app.agent

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import zues.app.EntranceScope
import zues.app.agent.internal.GroundedAnswer
import zues.app.agent.internal.Interaction
import zues.app.identity_org.HouseRulesInForce
import zues.app.identity_org.HouseRulesVersion
import zues.app.identity_org.MandateAnswer
import zues.app.money.MoneyReadForbidden
import zues.app.money.StatementLine
import zues.app.money.UnitStatement
import zues.app.money.UnitStatements
import zues.app.policy.Action
import zues.app.policy.Held
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.app.policy.Role
import zues.app.policy.RoleSource
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** The grounded answer over the owning modules' reads (ADR-016 §2.2, §2.6), the reads and the log faked, the policy real. */
class GroundedAnswerTest {

    private val entrance = UUID.randomUUID()
    private val flat1 = UUID.randomUUID()
    private val flat2 = UUID.randomUUID()
    private val clock = Clock.fixed(Instant.parse("2026-12-26T22:30:00Z"), ZoneOffset.UTC)   // 27 December in Sofia
    private val issuer = "https://id.example.test/realms/domuvai"

    private val roles = mutableMapOf<UUID, Held>()
    private val policy = Policy(listOf(RoleSource { who, at, _ -> setOfNotNull(roles[who.party]?.takeIf { it.entranceId == at }) }))

    private val line = UUID.randomUUID()
    private var rules: HouseRulesVersion? = null
    private val statementsRead = mutableListOf<UUID>()

    /** Money's read as money decides it: by the policy's READ_UNIT_CHARGES line, refused with its rule. */
    private val statements = UnitStatements { unit, who ->
        if (!policy.decide(who, Action.READ_UNIT_CHARGES, Resource.OfUnit(entrance, unit), LocalDate.parse("2026-12-27")).allowed) throw MoneyReadForbidden("PM-SEC-002")
        statementsRead += unit
        UnitStatement(unit, 6_000, if (unit == flat1) listOf(statementLine()) else emptyList())
    }
    /** The internal rules as identity_org decides them: by the policy's READ_HOUSE_RULES line. */
    private val houseRules = HouseRulesInForce { who, at, on ->
        if (policy.decide(who, Action.READ_HOUSE_RULES, Resource.OfEntrance(at), on).allowed) MandateAnswer.Done(rules) else MandateAnswer.Refused("PM-SEC-001")
    }
    private val elsewhere = UUID.randomUUID()
    private val registryHolds = zues.app.UnitEntrance { unit -> if (unit == elsewhere) null else entrance }   // another entrance's unit is hidden here

    private fun statementLine() = StatementLine("2026-11", "MAINTENANCE", "BY_IDEAL_PARTS", BigDecimal("60.0000"), 6_000, "60 % от 100,00 €",
        chargeLineId = line, correctedMinor = 6_000, notes = emptyList())

    private val logged = mutableListOf<Interaction>()
    private val dispatcher = CapabilityDispatcher(
        listOf(GroundedAnswer(policy, statements, houseRules, clock, registryHolds)), { _, _, _ -> null }, clock, { _, _ -> UUID.randomUUID() }, { true },
        { logged += it; UUID.randomUUID() }, OffModel, { it() }, DemotionTest.SET,
    )

    private var before: EntranceScope? = null
    @BeforeEach fun scoped() { before = EntranceScope.enter(EntranceScope.of(entrance)) }
    @AfterEach fun unscoped() = EntranceScope.restore(before)

    private fun person(role: Role?, vararg units: UUID): UUID = UUID.randomUUID().also { p -> role?.let { roles[p] = Held(it, entrance, units.toSet()) } }

    private fun ask(party: UUID, about: UUID? = null) = dispatcher.dispatch(
        CapabilityRequest(Capability.ANSWER_GROUNDED_QUESTION, entrance, RequestingSubject(issuer, "s-$party"), "колко дължа?", party = party, about = about),
    )

    @Test
    fun `PM-AI-005 with nothing the asker may read, the answer is the not-in-records sentence - never a reconstruction`() {
        val owner = person(Role.OWN, flat2)   // ап. 2 has nothing charged, and no internal rules are recorded
        val refused = ask(owner) as Dispatched.Refused
        assertThat(refused.answer).isEqualTo(NOT_IN_RECORDS)
        assertThat(refused.rules).containsExactly("PM-AI-005")
        assertThat(logged.single().let { it.retrieved to it.released }).isEqualTo(emptyList<UUID>() to NOT_IN_RECORDS)
    }

    @Test
    fun `PM-AI-005 a grounded answer lists and cites only what the asker's own reads returned, past the guard`() {
        val version = UUID.randomUUID()
        rules = HouseRulesVersion(version, 1, "Правилник", "x", "протокол", LocalDate.parse("2026-03-01"), LocalDate.parse("2026-03-15"), Instant.EPOCH)
        val owner = person(Role.OWN, flat1)
        val done = ask(owner) as Dispatched.Done
        assertThat(done.output.grounding.sourceIds).containsExactlyInAnyOrder(flat1, line, version)
        assertThat(done.output.text).contains("$line, период 2026-11", "$version, в сила от 2026-03-15").doesNotContain("€", "%")
        assertThat(done.output.text).endsWith("Това са записите, които мога да покажа; не тълкувам въпроса.")   // the model off reads no question
        assertThat(statementsRead).containsExactly(flat1)   // their own unit only, never the neighbour's
        assertThat(logged.single().retrieved).containsExactlyInAnyOrder(flat1, line, version)
    }

    @Test
    fun `PM-AI-005 a record no read returned to this person cannot be cited`() {
        val invented = UUID.randomUUID()
        val citing = object : CapabilityHandler {
            override val capability = Capability.ANSWER_GROUNDED_QUESTION
            override fun handle(request: CapabilityRequest, call: AgentCall) = Output.Answer("вижте $invented", Grounding(listOf(invented), emptyList()))
        }
        val bare = CapabilityDispatcher(listOf(citing), { _, _, _ -> null }, clock, { _, _ -> UUID.randomUUID() }, { true }, { logged += it; UUID.randomUUID() }, OffModel, { it() }, DemotionTest.SET)
        val refused = bare.dispatch(CapabilityRequest(Capability.ANSWER_GROUNDED_QUESTION, entrance, RequestingSubject(issuer, "s"), "?")) as Dispatched.Refused
        assertThat(refused.answer to refused.rules).isEqualTo(NOT_IN_RECORDS to listOf("PM-AI-005"))
        assertThat(refused.reason).contains(invented.toString())
    }

    @Test
    fun `PM-AI-006 a resident asking about a neighbour's unit is refused and the refusal is kept - though the manager is answered`() {
        val resident = person(Role.OWN, flat2)
        val refused = ask(resident, about = flat1) as Dispatched.Refused
        assertThat(refused.answer).isNull()
        assertThat(refused.rules).containsExactly("PM-AI-006", "PM-SEC-002")
        val entry = logged.single()
        assertThat(entry.request.onBehalfOf).isEqualTo(RequestingSubject(issuer, "s-$resident"))
        assertThat(entry.reason).contains("PM-SEC-002", flat1.toString())
        assertThat(entry.retrieved).isEmpty()
        assertThat(statementsRead).isEmpty()

        val manager = person(Role.BM)
        val answered = ask(manager, about = flat1) as Dispatched.Done
        assertThat(answered.output.grounding.sourceIds).contains(flat1, line)
    }

    @Test
    fun `PM-AI-006 one who holds no role in the entrance is refused by the assistant's own line, and it is kept`() {
        val stranger = person(null)
        val refused = ask(stranger) as Dispatched.Refused
        assertThat(refused.rules).containsExactly("PM-AI-006")
        assertThat(logged.single().reason).startsWith("refused the asking person by PM-AI-006")
        assertThat(statementsRead).isEmpty()
    }

    @Test
    fun `PM-AI-006 a unit of another entrance is refused before anything is read, and kept`() {
        val owner = person(Role.OWN, flat1)
        val refused = ask(owner, about = elsewhere) as Dispatched.Refused
        assertThat(refused.rules).containsExactly("PM-AI-006")
        assertThat(logged.single().reason).contains("unit $elsewhere is not in entrance $entrance")
        assertThat(statementsRead).isEmpty()
    }

    @Test
    fun `PM-AI-006 a read refused on the way is said in the answer and kept in the interaction - never dropped`() {
        rules = HouseRulesVersion(UUID.randomUUID(), 1, "Правилник", "x", "протокол", LocalDate.parse("2026-03-01"), LocalDate.parse("2026-03-15"), Instant.EPOCH)
        val user = person(Role.USR, flat1)   // a holder of use reads the internal rules, not the unit's charges
        val done = ask(user) as Dispatched.Done
        assertThat(done.output.text).contains("— извлечение за ваш обект: нямате достъп до него", "в сила от 2026-03-15")
        assertThat(logged.single().reason).contains("withheld by PM-SEC-002: the charges of unit $flat1")
        logged.clear()
        val cashier = person(Role.CSH)   // asks, but reads neither: nothing to cite, and the refusal is kept
        assertThat((ask(cashier) as Dispatched.Refused).answer).isEqualTo(NOT_IN_RECORDS)
        assertThat(logged.single().reason).contains("withheld by PM-SEC-001: the internal rules of entrance $entrance")
    }
}
