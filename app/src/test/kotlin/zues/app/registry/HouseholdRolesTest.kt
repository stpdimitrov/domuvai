package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Role
import java.time.LocalDate
import java.util.UUID

/** The occupant's role from the book's household: the units a party lives in on the date, in that entrance, and nothing else. */
class HouseholdRolesTest {

    private val household: HouseholdMemberRepository = mock()
    private val roles = HouseholdRoles(household)
    private val block = UUID.randomUUID()
    private val maria = UUID.randomUUID()
    private val flat1 = UUID.randomUUID()
    private val flat2 = UUID.randomUUID()

    private fun member(unit: UUID, party: UUID?, from: String, to: String? = null, at: UUID = block) =
        HouseholdMember(UUID.randomUUID(), at, unit, party, false, LocalDate.parse(from), to?.let { LocalDate.parse(it) })

    private fun held(party: UUID?, on: String, at: UUID = block) = roles.held(Asking(null, party), at, LocalDate.parse(on))

    @Test
    fun `PM-BOOK-002 a household member tied to a party is the occupant of that unit while they live there — from the first day, up to and not including the day they left`() {
        whenever(household.findByEntranceId(block)).thenReturn(
            listOf(
                member(flat1, maria, "2025-01-01", "2026-06-01"),                     // moved out on 1 June
                member(flat2, maria, "2026-06-01"),
                member(flat1, UUID.randomUUID(), "2026-06-01"),                       // the next household
            ),
        )
        assertThat(held(maria, "2024-12-31")).isEmpty()
        assertThat(held(maria, "2025-01-01")).containsExactly(Held(Role.OCC, block, setOf(flat1)))
        assertThat(held(maria, "2026-05-31")).containsExactly(Held(Role.OCC, block, setOf(flat1)))
        assertThat(held(maria, "2026-06-01")).containsExactly(Held(Role.OCC, block, setOf(flat2)))
    }

    @Test
    fun `PM-SEC-001 a member entered with no party, another party's entry, another entrance's and a login tied to no party are no role`() {
        val another = UUID.randomUUID()
        whenever(household.findByEntranceId(block)).thenReturn(listOf(member(flat1, null, "2025-01-01"), member(flat2, maria, "2025-01-01")))
        whenever(household.findByEntranceId(another)).thenReturn(listOf(member(flat2, maria, "2025-01-01", at = block)))   // a careless read
        assertThat(held(UUID.randomUUID(), "2026-01-01")).isEmpty()
        assertThat(held(null, "2026-01-01")).isEmpty()
        assertThat(held(maria, "2026-01-01", at = another)).isEmpty()
    }
}
