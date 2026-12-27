package zues.app.identity_org

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.app.policy.Role
import zues.app.policy.RoleSource
import java.time.LocalDate
import java.util.UUID

/** PMC_STAFF derived from a staff assignment and the firm's mandate on the day asked (ADR-002 amendment 2026-12-22), with no database. */
class StaffAssignmentTest {

    private val a = UUID.randomUUID()
    private val b = UUID.randomUUID()
    private val firm = UUID.randomUUID()
    private val officer = UUID.randomUUID()
    private fun day(iso: String) = LocalDate.parse(iso)

    private fun firmMandate(entrance: UUID, to: String = "2028-01-01", ended: String? = null) =
        Mandate(UUID.randomUUID(), entrance, "PMC", firm, day("2026-01-01"), day(to), ended?.let(::day))

    private fun assignment(m: Mandate, to: String? = null, ended: String? = null, person: UUID = officer) =
        StaffAssignment(UUID.randomUUID(), m.entranceId, m.id, firm, person, day("2026-02-01"), to?.let(::day), "Заповед № 7", ended?.let(::day))

    /** The policy over assignments and mandates held in memory, per entrance, as [StaffRoles] reads them. */
    private fun policy(assignments: List<StaffAssignment>, mandates: List<Mandate>) = Policy(
        listOf(
            RoleSource { who, entranceId, asAt ->
                val all = mandates.filter { it.entranceId == entranceId }
                if (assignments.any { it.entranceId == entranceId && it.personId == who.party && it.carriesStaffOn(asAt, all) }) setOf(Held(Role.PMC_STAFF, entranceId)) else emptySet()
            },
        ),
    )

    private val asker = Asking(Login("https://id.example.test/realms/domuvai", "officer"), officer)

    @Test
    fun `PM-PMC-007 a property officer assigned to entrance A holds PMC_STAFF in A and nothing in B — where the same firm holds a mandate too`() {
        val inA = firmMandate(a)
        val inB = firmMandate(b)
        val policy = policy(listOf(assignment(inA)), listOf(inA, inB))
        assertThat(policy.rolesOf(asker, a, day("2026-06-01"))).containsExactly(Held(Role.PMC_STAFF, a))
        assertThat(policy.rolesOf(asker, b, day("2026-06-01"))).isEmpty()
        for (action in Action.entries) assertThat(policy.decide(asker, action, Resource.OfEntrance(b), day("2026-06-01")).allowed).describedAs("$action in B").isFalse()
        // an assignment that names A's entrance but B's mandate serves under nothing
        val crossed = assignment(inA).copy(mandateId = inB.id)
        assertThat(crossed.carriesStaffOn(day("2026-06-01"), listOf(inA, inB))).isFalse()
    }

    @Test
    fun `PM-PMC-007 an ended assignment removes the role from the next day — the day before it still held`() {
        val m = firmMandate(a)
        val ended = assignment(m, ended = "2026-06-02")
        assertThat(ended.carriesStaffOn(day("2026-06-01"), listOf(m))).isTrue()
        assertThat(ended.carriesStaffOn(day("2026-06-02"), listOf(m))).isFalse()
        val dated = assignment(m, to = "2026-06-02")
        assertThat(dated.carriesStaffOn(day("2026-06-01"), listOf(m))).isTrue()
        assertThat(dated.carriesStaffOn(day("2026-06-02"), listOf(m))).isFalse()
        assertThat(dated.carriesStaffOn(day("2026-01-31"), listOf(m))).describedAs("before its first day").isFalse()
    }

    @Test
    fun `PM-PMC-007 an ended firm's mandate removes the role from the next day — every assignment under it, with nothing revoked by hand`() {
        val m = firmMandate(a, ended = "2026-09-01")
        val open = assignment(m)
        assertThat(open.carriesStaffOn(day("2026-08-31"), listOf(m))).isTrue()
        assertThat(open.carriesStaffOn(day("2026-09-01"), listOf(m))).isFalse()
        val expired = firmMandate(a, to = "2026-10-01")
        assertThat(assignment(expired).carriesStaffOn(day("2026-10-01"), listOf(expired))).describedAs("past the contract's last day").isFalse()
        // a later sole manager succeeds the firm: its staff go with it
        val manager = Mandate(UUID.randomUUID(), a, "BM", UUID.randomUUID(), day("2026-11-01"), day("2028-11-01"), null)
        val all = listOf(firmMandate(a), manager)
        assertThat(assignment(all[0]).carriesStaffOn(day("2026-11-01"), all)).isFalse()
    }

    @Test
    fun `PM-PMC-007 a manager's or a board member's mandate carries no staff — only the firm's own, naming the assignment's firm`() {
        val manager = Mandate(UUID.randomUUID(), a, "BM", firm, day("2026-01-01"), day("2028-01-01"), null)
        assertThat(assignment(manager).carriesStaffOn(day("2026-06-01"), listOf(manager))).isFalse()
        val otherFirm = firmMandate(a).copy(partyId = UUID.randomUUID())
        assertThat(assignment(otherFirm).carriesStaffOn(day("2026-06-01"), listOf(otherFirm))).isFalse()
    }

    @Test
    fun `PM-SEC-001 a staff member holding PMC_STAFF with no power delegated is refused every action`() {
        val m = firmMandate(a)
        val policy = policy(listOf(assignment(m)), listOf(m))
        assertThat(policy.rolesOf(asker, a, day("2026-06-01"))).containsExactly(Held(Role.PMC_STAFF, a))
        for (action in Action.entries - Action.READ_RISK_BOARD) assertThat(policy.decide(asker, action, Resource.OfEntrance(a), day("2026-06-01")).allowed).describedAs("$action").isFalse()
        // save the firm's own risk board of the entrances it serves, which no checklist delegates (PM-PMC-011)
        assertThat(policy.decide(asker, Action.READ_RISK_BOARD, Resource.OfEntrance(a), day("2026-06-01")).allowed).isTrue()
    }
}
