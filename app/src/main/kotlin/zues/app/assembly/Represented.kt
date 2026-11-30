package zues.app.assembly

import zues.app.registry.Holding
import java.math.BigDecimal
import java.util.UUID

/** Half a unit of a share's last decimal as the schema stores it (`title.share numeric(7,6)`), as Holdings bounds an excess. */
private val HALF_LAST_DECIMAL = BigDecimal("0.0000005")   // not-legal: a storage precision, not a threshold

/**
 * Whether [parts] of a unit, the sum of [shares] stored shares of it, are short of its [whole] ideal parts by no more than
 * the rounding of those shares: half a unit of a share's last decimal for each, of the unit's parts.
 */
// Rule: PM-GA-012
// Rule: PM-VOTE-011
internal fun wholeButForRounding(parts: BigDecimal, shares: Int, whole: BigDecimal): Boolean =
    whole - parts <= HALF_LAST_DECIMAL * BigDecimal(shares) * whole

/** The ideal parts ([parts]) [partyId] is represented with in a unit of [whole] ideal parts. */
data class Part(val partyId: UUID, val unitId: UUID, val parts: BigDecimal, val whole: BigDecimal)

/** A title as the book weighs it. */
internal fun part(of: Holding) = Part(of.partyId, of.unitId, BigDecimal(of.idealParts), BigDecimal(of.unitIdealParts))

/** The represented share, unit by unit; [rounded] are the units counted whole though their stored shares fall short of it. */
data class Represented(val byUnit: Map<UUID, BigDecimal>, val rounded: Set<UUID> = emptySet()) {
    val total: BigDecimal get() = byUnit.values.fold(BigDecimal.ZERO, BigDecimal::add)

    /** Whether [unit] is represented with its [whole] ideal parts. */
    // Rule: PM-VOTE-002
    // Rule: PM-VOTE-011
    fun whole(unit: UUID, whole: BigDecimal): Boolean = byUnit[unit]?.compareTo(whole) == 0
}

/**
 * The represented share of [present] (Rule: PM-GA-012), the one weighing of the quorum, the close and the absentee merge,
 * of a petition (Rule: PM-GA-003), whose [present] are its signatories, and of the concentration of ownership (Rule:
 * PM-GA-015), whose [present] is one owner.
 * A unit counts no more than its ideal parts, however its co-owners' rounded shares add up (PM-ORG-005); and it counts
 * them whole when every owner the book ([owned]) has in it that day is present and their parts are short of it by the
 * rounding of the stored shares alone — thirds are stored as 0.333333 × 3 (#556). A missing co-owner is never rounded in.
 */
// Rule: PM-GA-003
// Rule: PM-GA-012
// Rule: PM-GA-015
// Rule: PM-GA-017
// Rule: PM-ORG-005
fun represented(present: List<Part>, owned: List<Holding>): Represented {
    val titles = owned.groupBy({ it.unitId }, { it.partyId })
    val rounded = mutableSetOf<UUID>()
    val byUnit = present.groupBy { it.unitId }.mapValues { (unit, ofUnit) ->
        val whole = ofUnit.first().whole
        val parts = ofUnit.fold(BigDecimal.ZERO) { sum, it -> sum + it.parts }
        val owners = titles[unit].orEmpty()                                                // none in the book: no rounding to make good
        val everyOwner = ofUnit.map { it.partyId }.containsAll(owners)
        if (parts < whole && everyOwner && wholeButForRounding(parts, owners.size, whole)) whole.also { rounded += unit } else parts.min(whole)
    }
    return Represented(byUnit, rounded)
}
