package zues.app.registry

import org.springframework.stereotype.Component
import zues.app.UnitEntrance
import zues.kernel.calendarDaysBetween
import zues.law.AbsenceRegime
import zues.law.absenceRegimeOn
import zues.law.numberOn
import zues.law.statutoryDeadline
import java.time.LocalDate
import java.util.UUID

/**
 * The registry's published view of a unit for charging — the subset another module needs
 * to compute a run. Money depends on this port, never on `registry`'s tables (ADR-003).
 *
 * `occupants` is the current headcount and `childrenUnder6` the subset that a management or
 * maintenance charge excludes (Rules PM-FEE-008, PM-FEE-005); `animals` are the current pets,
 * each an occupant-equivalent (Rule PM-FEE-009). `absentDays` is the qualifying non-use the
 * unit has on record for the run's calendar year (Rule PM-FEE-006) — from filed declarations
 * only, and only those filed in time (Rule PM-FEE-007). The engine decides what that count
 * exempts; the registry only reports what its book of declarations holds.
 *
 * `businessUse` and `separateEntrance` are two facts (Rules PM-FEE-010, PM-ORG-009): the unit is used for
 * business or professional activity, and it has a separate street entrance. The registry reports both and
 * applies no rate — which of them pays the assembly's multiple is money's to decide.
 */
data class UnitForCharging(
    val unitId: UUID,
    val designation: String,
    val idealParts: String,        // exact decimal percent, e.g. "60.0000"
    val separateEntrance: Boolean,
    val occupants: Int = 0,
    val childrenUnder6: Int = 0,
    val animals: Int = 0,
    val absentDays: Int = 0,
    val businessUse: Boolean = false,
)

/** The registry module's API for reading units. Implemented in-module by [UnitsAdapter]. */
interface Units : UnitEntrance {
    /**
     * The entrance's units with occupancy **as of [on]** — the billing period's legal date,
     * not today. A charge for a past period must use that period's headcount, or the bill is
     * both wrong and irreproducible (PM-FEE-014).
     */
    fun forEntrance(entranceId: UUID, on: LocalDate): List<UnitForCharging>

    /** Whether the entrance is registered: one with no units yet is, one nobody registered is not. */
    fun entranceExists(entranceId: UUID): Boolean

    /** The entrance the registry holds the unit in; null for a unit it does not hold. */
    override fun entranceOf(unitId: UUID): UUID?
}

@Component
class UnitsAdapter(
    private val units: PropertyUnitRepository,
    private val household: HouseholdMemberRepository,
    private val animals: AnimalRepository,
    private val absences: AbsenceDeclarationRepository,
    private val entrances: EntranceRepository,
) : Units {
    // Rule: PM-BOOK-012
    override fun entranceExists(entranceId: UUID): Boolean = entrances.existsById(entranceId)

    // Rule: PM-SEC-002
    override fun entranceOf(unitId: UUID): UUID? = units.findById(unitId).orElse(null)?.entranceId

    override fun forEntrance(entranceId: UUID, on: LocalDate): List<UnitForCharging> {
        // PM-FEE-006 counts absence "in a calendar year"; the run's legal date fixes the year.
        val yearStart = LocalDate.of(on.year, 1, 1)
        val yearEnd = yearStart.plusYears(1)   // exclusive
        val graceDays = numberOn("ABSENCE_DECLARATION_GRACE_DAYS", on.toString()).toInt()
        // PM-FEE-007 — "from 31.12.2023, 15 days from the change". The dated row that starts on that day is the
        // one-person regime's, so it says which anchor the period's legal date takes: the registry types no date.
        // TODO(legal): PM-FEE-007 — the anchor is the recommended answer of 2026-12-24, not confirmed by counsel.
        val fromChange = absenceRegimeOn(on.toString()) == AbsenceRegime.ONE_PERSON
        return units.findByEntranceId(entranceId).map { unit ->
            val residents = household.findByUnitId(unit.id).filter { current(it.validFrom, it.validTo, on) }
            val pets = animals.findByUnitId(unit.id).filter { current(it.validFrom, it.validTo, on) }
            val absentDays = absences.findByUnitId(unit.id)
                .filter { timely(it, graceDays, fromChange, on) }
                .sumOf { daysInYear(it, yearStart, yearEnd) }
            UnitForCharging(
                unitId = unit.id,
                designation = unit.designation,
                idealParts = unit.idealPartsPct.toPlainString(),
                separateEntrance = unit.separateEntrance,
                occupants = residents.size,
                childrenUnder6 = residents.count { it.isChildUnder6 },
                animals = pets.size,
                absentDays = absentDays.toInt(),
                businessUse = unit.businessUse,
            )
        }
    }

    /** In residence on [on]: the half-open interval [validFrom, validTo) contains it. */
    private fun current(from: LocalDate, to: LocalDate?, on: LocalDate) = from <= on && (to == null || on < to)

    /**
     * PM-FEE-007 — the declaration is "MUST NOT [be applied] retroactively beyond the configured window". For a period
     * from 31.12.2023 the window of [graceDays] runs from the change, the first day of the absence ([fromChange]);
     * for an earlier period from `absentTo`, as before. Its last day is the shared utility's, rolled off a non-working
     * day (PM-SYS-005). A declaration handed in after it is not applied. Timeliness turns on `handedInOn`, not on
     * the day it was entered.
     */
    // Rule: PM-FEE-007, PM-SYS-005
    private fun timely(d: AbsenceDeclaration, graceDays: Int, fromChange: Boolean, on: LocalDate): Boolean {
        val anchor = if (fromChange) d.absentFrom else d.absentTo
        return !d.handedInOn.isAfter(LocalDate.parse(statutoryDeadline(anchor.toString(), graceDays, on.toString())))
    }

    /** The declared days that fall in the run's calendar year, clipped to it (PM-FEE-006). */
    private fun daysInYear(d: AbsenceDeclaration, yearStart: LocalDate, yearEnd: LocalDate): Long {
        val from = maxOf(d.absentFrom, yearStart)
        val to = minOf(d.absentTo, yearEnd)
        return if (to.isAfter(from)) calendarDaysBetween(from, to) else 0
    }
}
