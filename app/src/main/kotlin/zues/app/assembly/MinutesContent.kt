package zues.app.assembly

import zues.app.registry.HeldOn
import zues.kernel.CivilDate
import java.math.BigDecimal
import java.util.UUID

/** The six things the minutes must record (Rule: PM-GA-021). */
enum class MinutesPart { DATE, PLACE, AGENDA, ATTENDANCE, VOTES, DECISIONS }

/** A line of the sitting's register and the ideal parts it brought: none where they cannot be weighed; zero for a line that brings nobody. */
data class MinutesAttendance(val present: Present, val idealParts: BigDecimal?)

/** An item of the agenda and the decision stored when it was closed at the sitting — none while it is not closed. */
data class MinutesItem(val item: AgendaItem, val decision: Decision?)

/** What the minutes of a sitting record; [representedPct] is the sitting's own weighing, as stored. */
data class MinutesContent(
    val sessionNo: Int,
    val date: CivilDate,
    val place: String,
    val representedPct: BigDecimal?,
    val attendance: List<MinutesAttendance>,
    val agenda: List<MinutesItem>,
) {
    /**
     * Which of the six are not there: the attendance without every line's ideal parts and the represented share, the votes
     * and the decisions without every item's. Whatever draws the minutes up refuses them on this same answer.
     */
    // Rule: PM-GA-021
    val missing: List<MinutesPart>
        get() {
            val undecided = agenda.isEmpty() || agenda.any { it.decision == null }              // a decision is stored with its tally, or not at all
            return MinutesPart.entries.filter {
                when (it) {
                    MinutesPart.DATE -> date.isBlank()
                    MinutesPart.PLACE -> place.isBlank()
                    MinutesPart.AGENDA -> agenda.isEmpty() || agenda.any { line -> line.item.text.isBlank() }
                    MinutesPart.ATTENDANCE -> representedPct == null || attendance.isEmpty() || attendance.any { line -> line.idealParts == null }
                    MinutesPart.VOTES, MinutesPart.DECISIONS -> undecided
                }
            }
        }
    val complete: Boolean get() = missing.isEmpty()
}

/**
 * The ideal parts each line of [register] brought, by title share in the book of the sitting's day ([owned]; [used] is
 * its rights of use), by the quorum's own weighing. An owner brought by two lines counts once, at the first — as the
 * quorum names them. None for a line that counts and brings no owner the book has, or brings a unit the quorum does not
 * weigh: owned for more than the whole of it (PM-ORG-005), or with a holder of a right of use beside its owner.
 */
// Rule: PM-GA-021
// Rule: PM-ORG-005
// TODO(legal): PM-GA-012 — whose ideal parts count for a unit with both an owner and a holder of a right of use
fun broughtParts(register: List<Present>, owned: HeldOn, used: HeldOn): List<MinutesAttendance> {
    val notWeighed = owned.overHeldUnitIds.toSet() + used.holdings.map { it.unitId }
    val byOwner = owned.holdings.groupBy { it.partyId }
    val counted = mutableSetOf<UUID>()
    return register.map { line ->
        val titles = line.represented.filter { counted.add(it) }.flatMap { byOwner[it].orEmpty() }
        val unknown = (line.counted && line.represented.none { it in byOwner }) || titles.any { it.unitId in notWeighed }
        MinutesAttendance(line, if (unknown) null else represented(titles.map(::part), owned.holdings).total)
    }
}
