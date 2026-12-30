package zues.app.money

import org.springframework.stereotype.Component
import zues.app.registry.UnitForCharging
import zues.charges.ChargeRun
import zues.charges.PropertyUnit
import zues.charges.Tariff
import zues.charges.TariffLine
import zues.charges.computeChargeRun
import zues.kernel.IdealParts
import zues.law.AllocationKey
import zues.law.Constant
import zues.law.CostItem
import zues.law.CostStream
import zues.law.FundFloor
import zues.law.fundFloorOn
import java.time.LocalDate
import java.util.UUID

/** The fund's floor the law holds for a day: a seam, so a test can hold a minimum wage the law has no figure for yet. */
@Component
class FundFloors {
    // Rule: PM-FUND-002
    fun on(day: LocalDate): FundFloor? = fundFloorOn(day.toString())
}

/** A version or a stored run whose fund contribution leaves a unit below the floor: refused, with the floor [shown] (PM-FUND-002). */
class FundBelowFloor(val shown: Map<String, Any?>) : RuntimeException(shown["error"] as String)

/** What a version's basis says when no floor could be checked (owner, 2026-12-05). */
const val FLOOR_NOT_CHECKED = "floor not checked: no minimum wage in force — TODO(legal): PM-FUND-002"

/**
 * Rule: PM-FUND-002 — what a tariff version beginning [on] records about the fund's floor. With no [floor] in force it is
 * recorded unchecked, and says so. Otherwise every unit's monthly fund charge, as the engine bills the version's fund
 * lines on [on] with nobody counted, reaches the floor, or the version is refused with the floor shown. Per unit is the
 * owner's reading (2026-12-05); counsel may revisit it (RULES.md §7 Q3).
 */
// Rule: PM-FUND-002
fun fundFloorBasis(entranceId: UUID, decisionId: String, lines: List<AdoptedLine>, units: List<UnitForCharging>, on: LocalDate, floor: FundFloor?): Map<String, Any?> {
    floor ?: return sortedMapOf("checked" to false, "note" to FLOOR_NOT_CHECKED)
    if (units.isEmpty()) return sortedMapOf("checked" to false, "note" to "floor not checked: the entrance has no unit to charge (PM-FUND-002)")
    val charged = fundCharges(entranceId, decisionId, lines, units, on)
    units.minByOrNull { charged.getValue(it.unitId.toString()) }?.let { lowest ->
        val charge = charged.getValue(lowest.unitId.toString())
        if (charge < floor.floorMinor) {
            throw FundBelowFloor(
                sortedMapOf(
                    "error" to "unit ${lowest.designation} would pay $charge minor units a month into the fund, below the floor of " +
                        "${floor.floorMinor}: ${floor.share.value}% of the minimum wage in force on $on, up to the cent (PM-FUND-002)",
                    "rule" to "PM-FUND-002",
                    "legalDate" to on.toString(),
                    "floorMinor" to floor.floorMinor,
                    "minimumWageMinor" to floor.minimumWage.value.toLong(),
                    "sharePct" to floor.share.value,
                    "unit" to lowest.designation,
                    "unitChargeMinor" to charge,
                    "entranceContributionMinor" to contributionMeeting(floor.floorMinor, units),
                ),
            )
        }
    }
    return sortedMapOf(
        "checked" to true,
        "floorMinor" to floor.floorMinor,
        "rounding" to "up to the cent",
        "minimumWage" to floor.minimumWage.dated(),
        "share" to floor.share.dated(),
        "unitsChecked" to units.size,
    )
}

/**
 * Rule: PM-FUND-002 — a stored run against the [floor] it is judged by, read on [FundFloor.on]. A version met the floor
 * of its first day; a later wage can leave it below. Each unit's fund lines as the run built them reach the floor, or this is
 * the refusal, naming every unit that does not. A unit with no fund line pays nothing into the fund.
 */
// Rule: PM-FUND-002
internal fun runBelowFloor(run: ChargeRun, floor: FundFloor): FundBelowFloor? {
    val below = unitsBelow(run, floor)
    if (below.isEmpty()) return null
    return FundBelowFloor(
        sortedMapOf(
            "error" to "the fund contribution is below the floor in force on ${floor.on}, ${floor.floorMinor} minor units a unit a month " +
                "(${floor.share.value}% of the minimum wage, up to the cent): " +
                below.joinToString { "unit ${it.designation} would pay ${it.unitChargeMinor}" } +
                " — record a tariff version that meets it (PM-FUND-002)",
            "rule" to "PM-FUND-002",
            "legalDate" to floor.on,
            "floorMinor" to floor.floorMinor,
            "units" to below.map { sortedMapOf("unit" to it.designation, "unitChargeMinor" to it.unitChargeMinor) },
        ),
    )
}

// Rule: PM-FUND-002
/** The units whose fund lines, as the run built them, do not reach the [floor]. A unit with no fund line pays nothing. */
private fun unitsBelow(run: ChargeRun, floor: FundFloor): List<UnitBelowFloorResponse> = run.charges.map { unit ->
    UnitBelowFloorResponse(unit.unitId, unit.designation, unit.lines.filter { it.stream == CostStream.REPAIR_FUND }.sumOf { it.amount.amountMinor })
}.filter { it.unitChargeMinor < floor.floorMinor }

/** What a preview shows a person when no floor could be checked. The basis keeps [FLOOR_NOT_CHECKED]. */
// TODO(legal): PM-FUND-002 — no floor before the law holds a minimum wage
const val FLOOR_NOT_CHECKED_SHOWN = "floor not checked: no minimum wage in force"

// Rule: PM-FUND-002
/** What a preview says of the floor: nothing when the run meets it, the units below it, or that none was in force. */
internal fun runFloorWarning(run: ChargeRun, floor: FundFloor?): FundFloorWarningResponse? {
    floor ?: return FundFloorWarningResponse(checked = false, note = FLOOR_NOT_CHECKED_SHOWN)
    val below = unitsBelow(run, floor)
    return if (below.isEmpty()) null else FundFloorWarningResponse(
        checked = true, floorMinor = floor.floorMinor, readOn = floor.on, lawVersion = run.lawVersion, units = below,
    )
}

// Rule: PM-FUND-002
/** What an issued run's basis keeps of the floor it was judged by: the figure, its day and the law rows, or that none was in force. */
internal fun runFloorBasis(floor: FundFloor?): Map<String, Any?> = floor?.let {
    sortedMapOf<String, Any?>(
        "floorMinor" to it.floorMinor,
        "readOn" to it.on,
        "rounding" to "up to the cent",
        "minimumWage" to it.minimumWage.dated(),
        "share" to it.share.dated(),
    )
} ?: sortedMapOf("note" to "no floor in force")

private fun Constant.dated() = sortedMapOf("code" to code, "value" to value, "inForceFrom" to inForceFrom, "source" to source, "verified" to verified)

// Rule: PM-FUND-002
/** Each unit's monthly fund charge by its id, as the engine bills the fund lines on [on]. The fund is not per person. */
internal fun fundCharges(entranceId: UUID, decisionId: String, lines: List<AdoptedLine>, units: List<UnitForCharging>, on: LocalDate): Map<String, Long> {
    val fund = lines.filter { it.stream == CostStream.REPAIR_FUND.name }.map {
        TariffLine(CostStream.REPAIR_FUND, AllocationKey.valueOf(it.key), decisionId, it.rateMinor, it.totalMinor, it.item?.let(CostItem::valueOf))
    }
    val run = try {
        computeChargeRun(
            entranceId.toString(),
            units.map { PropertyUnit(it.unitId.toString(), it.designation, IdealParts.of(it.idealParts), occupants = 0) },
            Tariff(entranceId.toString(), on.toString().take(7), on.toString(), fund),
        )
    } catch (e: IllegalStateException) {
        throw IllegalArgumentException(e.message)                       // a fund line the engine would not bill is the caller's to fix
    }
    return run.charges.associate { it.unitId to it.total.amountMinor }
}

// Rule: PM-FUND-002
/**
 * An entrance monthly fund contribution, by ideal parts, at which the smallest share reaches [floorMinor] before any
 * rounding: exact, up. It meets the floor; the engine's half-up rounding may let one a cent or so lower meet it too.
 */
private fun contributionMeeting(floorMinor: Long, units: List<UnitForCharging>): Long? {
    val smallest = units.minOf { IdealParts.of(it.idealParts).ppmPct.toLong() }
    if (smallest == 0L) return null                                     // a unit with no share is never reached by ideal parts
    val whole = IdealParts.WHOLE.ppmPct.toLong()
    return (floorMinor * whole + smallest - 1) / smallest
}
