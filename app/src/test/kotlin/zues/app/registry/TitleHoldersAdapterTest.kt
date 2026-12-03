package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import zues.app.identity_org.TitleHolders
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/**
 * Who may sit on the management or control board, as the registry answers it through its published holdings — the real
 * [HoldingsAdapter] over mocked repositories, no Spring, no database (PM-GOV-006). An owner and a user hold a title; an
 * occupant in the household does not; a title counts from its first day and up to, not on, its last.
 */
class TitleHoldersAdapterTest {

    private val titles: TitleRepository = mock()
    private val units: PropertyUnitRepository = mock()
    private val household: HouseholdMemberRepository = mock()
    private val holders: TitleHolders = TitleHoldersAdapter(HoldingsAdapter(titles, units, household))

    private val entranceId = UUID.randomUUID()
    private val flat = PropertyUnit(UUID.randomUUID(), entranceId, "ап. 1", "FLAT", null, BigDecimal("100"), false)
    private val owner = UUID.randomUUID()
    private val user = UUID.randomUUID()
    private val occupant = UUID.randomUUID()
    private val elected = LocalDate.parse("2026-05-10")

    private fun title(party: UUID, role: String, from: String, to: String? = null) =
        Title(UUID.randomUUID(), entranceId, flat.id, party, role, BigDecimal.ONE, LocalDate.parse(from), to?.let { LocalDate.parse(it) })

    private fun book(vararg held: Title) {
        whenever(units.findByEntranceId(entranceId)).thenReturn(listOf(flat))
        whenever(titles.findByEntranceId(entranceId)).thenReturn(held.toList())
        whenever(household.findByEntranceId(entranceId)).thenReturn(listOf(HouseholdMember(UUID.randomUUID(), entranceId, flat.id, occupant, false, LocalDate.parse("2020-01-01"), null)))
    }

    @Test
    fun `PM-GOV-006 an owner and a user hold a title on the day, an occupant with none does not`() {
        book(title(owner, "OWN", "2020-01-01"), title(user, "USR", "2024-03-01"))
        assertThat(holders.holdsTitle(entranceId, owner, elected)).isTrue()
        assertThat(holders.holdsTitle(entranceId, user, elected)).isTrue()
        assertThat(holders.holdsTitle(entranceId, occupant, elected)).isFalse()
        assertThat(holders.holdsTitle(UUID.randomUUID(), owner, elected)).isFalse()   // another entrance: no title there
    }

    @Test
    fun `PM-GOV-006 a title that starts after the day, or ended by it, is no title on that day`() {
        book(title(owner, "OWN", "2026-05-11"), title(user, "USR", "2020-01-01", to = "2026-05-10"))
        assertThat(holders.holdsTitle(entranceId, owner, elected)).isFalse()
        assertThat(holders.holdsTitle(entranceId, owner, elected.plusDays(1))).isTrue()
        assertThat(holders.holdsTitle(entranceId, user, elected)).isFalse()
        assertThat(holders.holdsTitle(entranceId, user, elected.minusDays(1))).isTrue()
    }
}
