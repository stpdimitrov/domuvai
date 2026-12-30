package zues.app.money

import zues.charges.PropertyUnit
import zues.charges.Tariff
import zues.charges.TariffLine
import zues.charges.absentShareOf
import zues.charges.computeChargeRun
import zues.charges.requireBusinessMultiple
import zues.kernel.IdealParts
import zues.law.AllocationKey
import zues.law.CostItem
import zues.law.CostStream

/**
 * Pure translation between the HTTP DTOs and the charge engine (`:charges`). No clock, no
 * I/O — so the same request always yields the same figures (Rule: PM-FEE-014). The engine
 * enforces the statutory guards (a tariff line needs a GA decision, the ideal parts sum
 * to a full share per PM-ORG-002, the business multiplier sits inside its range) and
 * throws when they fail. One guard is this edge's own: a run that would charge the multiple
 * carries the assembly's figure and names the decision that chose it, or is refused (PM-FEE-010, [requireMultiple]).
 */
object ChargeCalculator {

    // Rule: PM-FEE-001 — every produced line is typed to one of the three cost streams.
    fun run(request: ChargeRunRequest): ChargeRunResponse {
        val readings = readingsByUnit(request.readings.orEmpty(), request.units.map { it.unitId }.toSet())   // Rule: PM-FEE-017
        val units = request.units.map { it.toDomain().copy(readings = readings[it.unitId].orEmpty()) }
        val tariff = Tariff(
            entranceId = request.entranceId,
            period = request.period,
            legalDate = request.legalDate,
            lines = request.lines.map { it.toDomain() },
            businessMultiplier = request.businessMultiplier,
            businessMultiplierDecisionId = request.businessMultiplierDecisionId,   // Rule: PM-FEE-010
            consumption = request.consumption.orEmpty().map { it.toDomain() },
            absentShare = request.absentShare?.let { absentShareOf(it) },          // Rule: PM-FEE-006
            absentShareDecisionId = request.absentShareDecisionId,
        )
        if (tariff.absentShare == null) {                                          // Rule: PM-FEE-006
            require(request.absentShareDecisionId.isNullOrBlank()) { "a decision for a reduced share is named, and no share with it (PM-FEE-006)" }
        } else {
            require(tariff.lines.any { it.key == AllocationKey.PER_PERSON }) {
                "a reduced share for absence weighs persons, and this run has no per-person line (PM-FEE-006)"
            }
        }
        request.businessMultiplier?.let { requireBusinessMultiple(it, request.legalDate) }   // Rule: PM-FEE-010 — in range whether or not a unit pays it
        requireMultiple(units, tariff.lines, tariff.businessMultiplier, tariff.businessMultiplierDecisionId)   // Rule: PM-FEE-010
        return computeChargeRun(request.entranceId, units, tariff).toResponse()
    }

    private fun UnitRequest.toDomain() = PropertyUnit(
        unitId = unitId,
        designation = designation,
        idealParts = IdealParts.of(idealParts),
        occupants = occupants,
        childrenUnder6 = childrenUnder6,
        animals = animals,
        absentDays = absentDays,
        businessUse = businessUse,
    )

    private fun TariffLineRequest.toDomain() = TariffLine(
        stream = CostStream.valueOf(stream),
        key = AllocationKey.valueOf(key),
        decisionId = decisionId,
        rateMinor = rateMinor,
        totalMinor = totalMinor,
        item = item?.let { CostItem.valueOf(it) },
    )
}
