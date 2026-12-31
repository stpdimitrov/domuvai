package zues.app.money

import org.springframework.stereotype.Service
import zues.app.registry.HouseholdCounting
import zues.app.registry.MemberCounted
import zues.app.registry.UnitForCharging
import zues.app.registry.Units
import zues.charges.ChargeRun
import zues.charges.ConsumptionLine
import zues.charges.PropertyUnit
import zues.charges.Tariff
import zues.charges.TariffLine
import zues.charges.absentShareOf
import zues.charges.personWeight
import zues.charges.computeChargeRun
import zues.kernel.IdealParts
import zues.law.AllocationKey
import zues.law.CostItem
import zues.law.CostStream
import zues.law.FundFloor
import zues.law.Constant
import zues.law.constantOn
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeParseException
import java.util.UUID

/**
 * A charge run over an entrance's stored units. Neither the units nor the amounts are sent: the units come from
 * registry, the amounts from the tariff version in force for [period] (PM-FEE-012). A meter reading is a fact of the
 * period, not an amount the assembly sets, so it is still sent (PM-FEE-017).
 */
data class StoredChargeRunRequest(
    val period: String,
    val legalDate: String,
    /** Refused when sent (PM-FEE-010): the multiple is the tariff version's, set per unit by its decision. Kept on the wire until the console stops sending it. */
    val businessMultiplier: Int? = null,
    val readings: List<ReadingRequest>? = null,
    /** Refused when sent (PM-FEE-010): the decision behind the multiple is the version's own. */
    val businessMultiplierDecisionId: String? = null,
)

/**
 * Who the period's management and maintenance charges count (Rule: PM-FEE-005): each resident, counted or not, and
 * whether from the month of birth on record or the hand-set flag; [childAge] is the law's row the registry read.
 */
data class HouseholdCountingBasis(val childAge: Constant, val members: List<MemberCounted>)

/** A computed run together with the registry units, the tariff version and the household count it was computed from (the store needs all four). */
data class ComputedRun(
    val run: ChargeRun,
    val units: List<UnitForCharging>,
    val version: TariffVersionView,
    val counting: HouseholdCountingBasis? = null,
    /** Why the run is not stored: a unit's fund contribution is below the floor in force (PM-FUND-002). */
    val belowFloor: FundBelowFloor? = null,
    /** The floor the run was judged by; none where neither of its days has one in force (PM-FUND-002). */
    val floor: FundFloor? = null,
)

/**
 * Computes a charge run for an entrance from the units `registry` holds and the tariff version in force for the
 * period (PM-FEE-012; a period with none is refused). The units are reached through registry's
 * published [Units] port — never its tables (ADR-003). A `PER_PERSON` line now bills on the
 * registered household headcount, less the residents registry's [HouseholdCounting] does not count in the period
 * — from the month of birth, a child counted from the period after the sixth birthday, or with none on record the
 * hand-set flag (PM-FEE-005). A per-person run with no chargeable occupant is refused, not billed as a division by zero.
 */
@Service
class ChargeRunService(
    private val units: Units,
    private val tariffs: TariffVersions,
    private val household: HouseholdCounting,
    private val floors: FundFloors,
) {

    // Rule: PM-FEE-012
    // Rule: PM-FEE-010
    // Rule: PM-FEE-005
    // Rule: PM-FUND-002
    fun compute(entranceId: UUID, request: StoredChargeRunRequest): ComputedRun {
        require(request.businessMultiplier == null && request.businessMultiplierDecisionId.isNullOrBlank()) {   // Rule: PM-FEE-010
            "a run takes no multiple: each business unit's is the one the tariff version in force adopted under its decision (PM-FEE-010)"
        }
        val on = try {
            LocalDate.parse(request.legalDate)
        } catch (e: DateTimeParseException) {
            throw IllegalArgumentException("legalDate must be an ISO date (YYYY-MM-DD): ${request.legalDate}")
        }
        val period = try {
            YearMonth.parse(request.period)
        } catch (e: DateTimeParseException) {
            throw IllegalArgumentException("period must be a month (YYYY-MM): ${request.period}")
        }
        val version = tariffs.list(entranceId, request.period).singleOrNull()             // Rule: PM-FEE-012
            ?: throw IllegalArgumentException(
                "no tariff version of this entrance is in force in ${request.period}: nothing is billed without a GA decision — or a closed complex's registered contract clause — behind it (PM-FEE-012)",
            )
        val stored = units.forEntrance(entranceId, on)   // occupancy as of the period, not today
        if (stored.isEmpty()) {
            throw NoSuchElementException("entrance $entranceId has no registered units")
        }
        val members = household.forPeriod(entranceId, period, on)                     // Rule: PM-FEE-005
        val notCounted = members.filter { !it.counted }.groupingBy { it.unitId }.eachCount()
        val readings = readingsByUnit(request.readings.orEmpty(), stored.map { it.unitId.toString() }.toSet())   // Rule: PM-FEE-017
        val multiples = version.businessMultiples.associate { it.unitId to it.multiple }   // Rule: PM-FEE-010, as the version adopted them
        val propertyUnits = stored.map {
            PropertyUnit(
                unitId = it.unitId.toString(),
                designation = it.designation,
                idealParts = IdealParts.of(it.idealParts),
                occupants = it.occupants,
                childrenUnder6 = notCounted[it.unitId] ?: 0,   // Rule: PM-FEE-005 — the period's count, not the flag alone
                animals = it.animals,
                absentDays = it.absentDays,   // PM-FEE-006 — a filed absence exempts the unit (via the engine)
                // Rule: PM-FEE-010 — the multiple is for business or professional use reached through the common
                // parts; a separate street entrance (PM-ORG-009) returns the unit to the standard rate.
                businessUse = it.businessUse && !it.separateEntrance,
                businessMultiple = multiples[it.unitId.toString()],
                readings = readings[it.unitId.toString()].orEmpty(),
            )
        }
        val absentShare = version.absentShare?.let { absentShareOf(it) }   // Rule: PM-FEE-006, as the version adopted it
        val perPerson = version.lines.any { AllocationKey.valueOf(it.key) == AllocationKey.PER_PERSON }
        if (perPerson && propertyUnits.all { personWeight(it, request.legalDate, absentShare = absentShare).signum() == 0 }) {
            throw IllegalArgumentException(
                "a PER_PERSON charge needs at least one chargeable occupant; this entrance has none registered",
            )
        }
        val ground = version.basisRef()                                                  // Rule: PM-FEE-012 — the GA decision, or a closed complex's contract clause
        val tariff = Tariff(
            entranceId = entranceId.toString(),
            period = request.period,
            legalDate = request.legalDate,
            lines = version.lines.map {                                                   // every line under the version's ground
                TariffLine(
                    CostStream.valueOf(it.stream), AllocationKey.valueOf(it.key), ground, it.rateMinor, it.totalMinor,
                    it.item?.let { item -> CostItem.valueOf(item) },
                )
            },
            // Rule: PM-FEE-010 — the decision that set the multiples is the version's; named only where one is set
            businessMultiplierDecisionId = ground.takeIf { multiples.isNotEmpty() },
            consumption = version.consumption.map { ConsumptionLine(meteredItem(it.item), it.priceMinor, ground) },
            absentShare = absentShare,
            absentShareDecisionId = absentShare?.let { ground },
        )
        requireMultiple(propertyUnits, tariff.lines, null, tariff.businessMultiplierDecisionId)   // Rule: PM-FEE-010
        val counting = HouseholdCountingBasis(constantOn("CHILD_AGE_NOT_COUNTED", on.toString()), members)   // the row registry read
        val run = computeChargeRun(entranceId.toString(), propertyUnits, tariff)
        val floor = runFloor(period.atDay(1), on)                                           // Rule: PM-FUND-002
        return ComputedRun(run, stored, version, counting, floor?.let { runBelowFloor(run, it) }, floor)
    }

    /**
     * The higher of the floors in force on the first day of the month billed and on the run's legal date, so a legal date
     * sent from an earlier year does not lower it. A day with no floor row in the law (before 2026) has no floor: with
     * none on either day the run is not checked.
     */
    // Rule: PM-FUND-002
    private fun runFloor(monthStart: LocalDate, legalDate: LocalDate): FundFloor? =
        listOfNotNull(floors.on(monthStart), floors.on(legalDate)).maxByOrNull { it.floorMinor }

    /** Computes whatever the floor says: a unit below it is a warning here, and a refusal at issuing (PM-FUND-002). */
    // Rule: PM-FUND-002
    fun preview(entranceId: UUID, request: StoredChargeRunRequest): ChargeRunResponse {
        val computed = compute(entranceId, request)
        return computed.run.toResponse().copy(
            warnings = listOfNotNull(computed.belowFloor?.message),
            fundFloor = runFloorWarning(computed.run, computed.floor),
        )
    }
}
