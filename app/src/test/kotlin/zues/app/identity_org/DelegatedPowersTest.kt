package zues.app.identity_org

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Decision
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.app.policy.Role
import zues.app.policy.RoleSource
import zues.law.DelegableAct
import zues.law.NOT_DELEGABLE
import zues.law.delegableActsOn
import java.time.LocalDate
import java.util.UUID

/** What a firm's staff may do: the checklist in force, of the acts the law marks delegable (ADR-002 amendment 2026-12-22, §2.3–§2.4), with no database. */
class DelegatedPowersTest {

    private val a = UUID.randomUUID()
    private val b = UUID.randomUUID()
    private val firm = UUID.randomUUID()
    private val officer = UUID.randomUUID()
    private val asker = Asking(Login("https://id.example.test/realms/domuvai", "officer"), officer)
    private fun day(iso: String) = LocalDate.parse(iso)

    private val inA = Mandate(UUID.randomUUID(), a, "PMC", firm, day("2026-01-01"), day("2028-01-01"), null)
    private val inB = Mandate(UUID.randomUUID(), b, "PMC", firm, day("2026-01-01"), day("2028-01-01"), null)
    private val assigned = StaffAssignment(UUID.randomUUID(), a, inA.id, firm, officer, day("2026-02-01"), null, "Заповед № 7", null)
    private val alsoInB = assigned.copy(id = UUID.randomUUID(), entranceId = b, mandateId = inB.id)

    /** A test-only delegable act, from a day before the law's own list holds any. */
    private val testOnly = listOf(DelegableAct("READ_FUND", "2026-01-01", "test only"))

    private fun policy(lists: List<DelegatedPowers>, delegable: (LocalDate) -> Set<String>) = Policy(
        listOf(
            RoleSource { who, entranceId, asAt ->
                val mandates = listOf(inA, inB).filter { it.entranceId == entranceId }
                val mine = listOf(assigned, alsoInB).filter { it.personId == who.party && it.entranceId == entranceId }
                setOfNotNull(StaffRoles.staffHeld(entranceId, asAt, mine, mandates, lists, delegable(asAt)))
            },
        ),
    )

    private fun checklist(m: Mandate, from: String, vararg powers: String) = DelegatedPowers(UUID.randomUUID(), m.id, day(from), powers.toList(), "Решение № 4")

    @Test
    fun `PM-PMC-005 a power on the entrance's checklist in force is allowed to its staff — off the checklist, or in another entrance, refused`() {
        val lists = listOf(checklist(inA, "2026-03-01", "READ_FUND"), checklist(inA, "2026-09-01"))   // narrowed to nothing from September
        val policy = policy(lists) { delegableActsOn(it.toString(), testOnly) }
        val fund = Resource.OfEntrance(a)
        assertThat(policy.decide(asker, Action.READ_FUND, fund, day("2026-06-01"))).isEqualTo(Decision(true, "PM-PMC-005", Role.PMC_STAFF, Policy.MATRIX_VERSION))
        assertThat(policy.decide(asker, Action.READ_FUND, fund, day("2026-02-15")).allowed).describedAs("before the checklist").isFalse()
        assertThat(policy.decide(asker, Action.READ_FUND, fund, day("2026-09-01")).allowed).describedAs("off the later checklist").isFalse()
        assertThat(policy.decide(asker, Action.READ_BOOK, fund, day("2026-06-01")).allowed).describedAs("not on the checklist").isFalse()
        // assigned in B too, where B's checklist delegates nothing: A's checklist reaches nothing in B
        assertThat(policy.decide(asker, Action.READ_FUND, Resource.OfEntrance(b), day("2026-06-01")).allowed).describedAs("another entrance").isFalse()
        assertThat(policy.decide(asker, Action.READ_FUND, fund, day("2028-01-01")).allowed).describedAs("the contract over").isFalse()
    }

    @Test
    fun `PM-PMC-017 a board power is delegable and a claim against third parties is not`() {
        // the law's own list, from the catalogue's legal baseline: a board power — the fund — and the firm's risk board are delegable
        assertThat(delegableActsOn("2026-09-03")).contains("READ_FUND", "READ_RISK_BOARD", "CONVENE_ASSEMBLY")
        assertThat(delegableActsOn("2026-09-02")).describedAs("before the baseline").isEmpty()
        // the claim and the signed certificate are held back, each with its ground; keeping the accounts is not (#1263)
        assertThat(delegableActsOn("9999-12-31")).contains("KEEP_ACCOUNTS").doesNotContain("ISSUE_ENFORCEMENT_PACKET", "ISSUE_OBLIGATION_CERTIFICATE")
        assertThat(NOT_DELEGABLE["ISSUE_ENFORCEMENT_PACKET"]).contains("claim against third parties")

        // every act a firm's staff line names is classified exactly once: delegable, or held back with its ground
        val staffLines = Policy.MATRIX.filter { it.role == Role.PMC_STAFF }.map { it.action.name }.toSet()
        val delegable = delegableActsOn("9999-12-31")
        assertThat(delegable intersect NOT_DELEGABLE.keys).isEmpty()
        assertThat(delegable + NOT_DELEGABLE.keys).isEqualTo(staffLines)

        // as wired: a checklist naming everything gives staff the delegable acts only — never the claim, nor the administrator's acts
        val everything = Action.entries.map { it.name }.toTypedArray()
        val policy = policy(listOf(checklist(inA, "2026-09-03", *everything))) { delegableActsOn(it.toString()) }
        val fund = Resource.OfEntrance(a)
        assertThat(policy.decide(asker, Action.READ_FUND, fund, day("2026-10-01")).allowed).isTrue()
        assertThat(policy.decide(asker, Action.READ_RISK_BOARD, fund, day("2026-10-01"))).isEqualTo(Decision(true, "PM-PMC-011", Role.PMC_STAFF, Policy.MATRIX_VERSION))
        assertThat(policy.decide(asker, Action.ISSUE_ENFORCEMENT_PACKET, fund, day("2026-10-01")).allowed).describedAs("the claim stays with the chair").isFalse()
        for (action in Action.entries.filter { it.name !in delegable }) for (resource in listOf(Resource.Deployment, fund))
            assertThat(policy.decide(asker, action, resource, day("2026-10-01")).allowed).describedAs("$action $resource").isFalse()
        assertThat(policy.decide(asker, Action.READ_FUND, fund, day("2026-09-02")).allowed).describedAs("before the checklist").isFalse()
    }

    @Test
    fun `PM-PMC-017 an act delegable from a later day is not delegable before it`() {
        val later = listOf(DelegableAct("READ_FUND", "2026-07-01", "test only"))
        val dated = policy(listOf(checklist(inA, "2026-03-01", "READ_FUND"))) { delegableActsOn(it.toString(), later) }
        assertThat(dated.decide(asker, Action.READ_FUND, Resource.OfEntrance(a), day("2026-06-30")).allowed).isFalse()
        assertThat(dated.decide(asker, Action.READ_FUND, Resource.OfEntrance(a), day("2026-07-01")).allowed).isTrue()
    }

    // Rule: PM-PMC-017
    @Test
    fun `PM-PMC-017 the чл 410 packet is never delegable to firm staff`() {
        val everything = Action.entries.map { it.name }.toTypedArray()
        val policy = policy(listOf(checklist(inA, "2026-09-03", *everything))) { delegableActsOn(it.toString()) }
        for (action in listOf(Action.ISSUE_ENFORCEMENT_PACKET, Action.ISSUE_OBLIGATION_CERTIFICATE)) {
            assertThat(delegableActsOn("9999-12-31")).doesNotContain(action.name)
            val decision = policy.decide(asker, action, Resource.OfEntrance(a), day("2026-10-01"))
            assertThat(decision.allowed).describedAs("$action").isFalse()
            assertThat(decision.ruleId).isEqualTo(action.governedBy)
        }
    }

    // Rule: PM-PMC-017
    @Test
    fun `PM-PMC-017 firm staff keep the books when the mandate delegates it`() {
        val policy = policy(listOf(checklist(inA, "2026-09-03", "KEEP_ACCOUNTS"))) { delegableActsOn(it.toString()) }
        assertThat(policy.decide(asker, Action.KEEP_ACCOUNTS, Resource.OfEntrance(a), day("2026-10-01")))
            .isEqualTo(Decision(true, "PM-PMC-005", Role.PMC_STAFF, Policy.MATRIX_VERSION))
        assertThat(policy.decide(asker, Action.KEEP_ACCOUNTS, Resource.OfEntrance(b), day("2026-10-01")).allowed).describedAs("another entrance").isFalse()
        assertThat(policy.decide(asker, Action.ISSUE_ENFORCEMENT_PACKET, Resource.OfEntrance(a), day("2026-10-01")).allowed).isFalse()
    }
}
