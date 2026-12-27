package zues.app.registry

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Role
import zues.app.policy.RoleSource
import java.time.LocalDate
import java.util.UUID

/**
 * The occupant's role from the book's household (ADR-002): a party the book records as a member of a unit's household
 * (Rule: PM-BOOK-002) is an occupant of that unit — of it alone — on the days they live there, from the first day up to
 * and not including the day they left. Derived from the household entry, never copied beside it. A member entered with
 * no party, and a temporary occupant (no party either), name nobody a login can be: they hold nothing. A title the same
 * party holds is [TitleRoles]'s to answer, and stays as it is.
 */
@Service
class HouseholdRoles(private val household: HouseholdMemberRepository) : RoleSource {

    // Rule: PM-SEC-001
    // Rule: PM-BOOK-002
    @Transactional(readOnly = true)
    override fun held(who: Asking, entranceId: UUID, asAt: LocalDate): Set<Held> {
        val units = living(who, entranceId, asAt).mapTo(mutableSetOf()) { it.unitId }
        return if (units.isEmpty()) emptySet() else setOf(Held(Role.OCC, entranceId, units))
    }

    /**
     * The first day of this person's current stay in this unit, as the book records it: the earliest day of the household
     * entries in force on [asAt], carried back over every earlier entry of theirs for the unit that reaches it — adjacent
     * (ending the day the next begins) or overlapping — so one stay recorded as several rows begins where the first does.
     * Null when the book has them living there not. What the unit was charged before that day is a previous household's
     * (Rule: PM-SEC-002), so money shows an occupant nothing older.
     */
    // Rule: PM-SEC-002
    @Transactional(readOnly = true)
    fun stayBegan(who: Asking, entranceId: UUID, unitId: UUID, asAt: LocalDate): LocalDate? {
        val rows = entries(who, entranceId).filter { it.unitId == unitId }
        var began = rows.filter { it.livesOn(asAt) }.minOfOrNull { it.validFrom } ?: return null
        while (true) {
            began = rows.filter { it.validFrom < began && (it.validTo == null || it.validTo >= began) }.minOfOrNull { it.validFrom } ?: return began
        }
    }

    private fun living(who: Asking, entranceId: UUID, asAt: LocalDate): List<HouseholdMember> = entries(who, entranceId).filter { it.livesOn(asAt) }

    private fun entries(who: Asking, entranceId: UUID): List<HouseholdMember> {
        val party = who.party ?: return emptyList()
        return household.findByEntranceId(entranceId).filter { it.partyId == party && it.entranceId == entranceId }
    }

    private fun HouseholdMember.livesOn(day: LocalDate) = validFrom <= day && (validTo == null || day < validTo)
}
