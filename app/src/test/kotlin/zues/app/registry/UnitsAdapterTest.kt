package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import zues.law.numberOn
import zues.law.statutoryDeadline
import java.math.BigDecimal
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * The occupancy the port exposes, with the repositories mocked — no Spring, no database.
 * Proves the counts a per-person charge depends on, as of the billing period: the headcount
 * on that date (PM-FEE-008), children separated (PM-FEE-005), animals (PM-BOOK-005), and the
 * qualifying absence a filed declaration puts on record for the year (PM-FEE-006/007), whose window is counted from
 * the change from 31.12.2023 and from the end of the absence before it.
 */
class UnitsAdapterTest {

    private val units: PropertyUnitRepository = mock()
    private val household: HouseholdMemberRepository = mock()
    private val animals: AnimalRepository = mock()
    private val absences: AbsenceDeclarationRepository = mock()
    private val entrances: EntranceRepository = mock()
    private val adapter = UnitsAdapter(units, household, animals, absences, entrances)

    private val entranceId = UUID.randomUUID()
    private val unitId = UUID.randomUUID()
    private val period = LocalDate.of(2026, 5, 1)

    @BeforeEach
    fun stubUnit() {
        whenever(units.findByEntranceId(entranceId)).thenReturn(
            listOf(PropertyUnit(unitId, entranceId, "ап. 1", "FLAT", null, BigDecimal("100.0000"), false)),
        )
    }

    private fun member(child: Boolean, from: LocalDate = LocalDate.of(2026, 1, 1), to: LocalDate? = null) =
        HouseholdMember(UUID.randomUUID(), entranceId, unitId, null, child, from, to)

    private fun animal(from: LocalDate = LocalDate.of(2026, 1, 1), to: LocalDate? = null) =
        Animal(UUID.randomUUID(), entranceId, unitId, "cat", "VP-1", from, to)

    private fun absence(from: LocalDate, to: LocalDate, filedOn: LocalDate, handedInOn: LocalDate = filedOn) =
        AbsenceDeclaration(UUID.randomUUID(), entranceId, unitId, from, to, filedOn, handedInOn)

    private val exemptionDays = numberOn("ABSENCE_EXEMPTION_DAYS", period.toString()).toInt()

    @Test
    fun `PM-FEE-008 occupants are counted as of the billing period, not today`() {
        whenever(household.findByUnitId(unitId)).thenReturn(
            listOf(
                member(child = false),                                   // resident through the period
                member(child = false),
                member(child = false, to = LocalDate.of(2026, 3, 1)),    // left before the period
                member(child = false, from = LocalDate.of(2026, 8, 1)),  // arrived after the period
            ),
        )
        val unit = adapter.forEntrance(entranceId, period).single()
        assertThat(unit.occupants).isEqualTo(2)   // only those in residence on 2026-05-01
    }

    @Test
    fun `PM-BOOK-008 a short stay and a move-out change the headcount only inside their date ranges`() {
        whenever(household.findByUnitId(unitId)).thenReturn(
            listOf(
                member(child = false),                                                                  // resident throughout
                member(child = false, to = LocalDate.of(2026, 5, 20)),                                  // moves out on the 20th
                member(child = false, from = LocalDate.of(2026, 5, 10), to = LocalDate.of(2026, 5, 15)), // a short stay
            ),
        )
        fun headcountOn(day: Int) = adapter.forEntrance(entranceId, LocalDate.of(2026, 5, day)).single().occupants
        assertThat(headcountOn(1)).isEqualTo(2)     // before the stay
        assertThat(headcountOn(12)).isEqualTo(3)    // inside it
        assertThat(headcountOn(15)).isEqualTo(2)    // a range ends before its end date: [from, to)
        assertThat(headcountOn(25)).isEqualTo(1)    // after the move-out
    }

    @Test
    fun `PM-FEE-005 children under six are reported separately from the count`() {
        whenever(household.findByUnitId(unitId)).thenReturn(
            listOf(member(child = false), member(child = true), member(child = true)),
        )
        val unit = adapter.forEntrance(entranceId, period).single()
        assertThat(unit.occupants).isEqualTo(3)
        assertThat(unit.childrenUnder6).isEqualTo(2)
    }

    @Test
    fun `PM-BOOK-005 animals in residence for the period are counted`() {
        whenever(animals.findByUnitId(unitId)).thenReturn(
            listOf(animal(), animal(), animal(to = LocalDate.of(2026, 3, 1))),
        )
        val unit = adapter.forEntrance(entranceId, period).single()
        assertThat(unit.animals).isEqualTo(2)   // the departed animal is not counted for this period
    }

    @Test
    fun `PM-FEE-006 a filed absence is surfaced as its days, enough to exceed the statutory window`() {
        val from = LocalDate.of(2026, 2, 1)
        val to = LocalDate.of(2026, 4, 1)               // 59 days, all within 2026
        whenever(absences.findByUnitId(unitId)).thenReturn(listOf(absence(from, to, filedOn = from)))
        val unit = adapter.forEntrance(entranceId, period).single()
        assertThat(unit.absentDays).isEqualTo(ChronoUnit.DAYS.between(from, to).toInt())
        assertThat(unit.absentDays).isGreaterThan(exemptionDays)   // enough to exempt — the engine decides
    }

    @Test
    fun `PM-FEE-006 absence is clipped to the run's calendar year`() {
        // A span straddling New Year contributes only the days that fall in 2026.
        val from = LocalDate.of(2025, 12, 1)
        val to = LocalDate.of(2026, 1, 16)
        whenever(absences.findByUnitId(unitId)).thenReturn(listOf(absence(from, to, filedOn = from)))
        val unit = adapter.forEntrance(entranceId, period).single()
        val daysIn2026 = ChronoUnit.DAYS.between(LocalDate.of(2026, 1, 1), to).toInt()
        assertThat(unit.absentDays).isEqualTo(daysIn2026)   // the December 2025 days do not count for 2026
    }

    @Test
    fun `PM-FEE-007 an unfiled absence is not exempt — no declaration, no absent days`() {
        // No declaration on record: the guard is that the exemption requires a filed declaration.
        val unit = adapter.forEntrance(entranceId, period).single()
        assertThat(unit.absentDays).isEqualTo(0)
    }

    /** The last day a declaration counted from [anchor] is in time, for the period [on]. */
    private fun cutoffFrom(anchor: LocalDate, on: LocalDate = period) = LocalDate.parse(
        statutoryDeadline(anchor.toString(), numberOn("ABSENCE_DECLARATION_GRACE_DAYS", on.toString()).toInt(), on.toString()),
    )

    private fun absentDaysFor(declaration: AbsenceDeclaration, on: LocalDate = period): Int {
        whenever(absences.findByUnitId(unitId)).thenReturn(listOf(declaration))
        return adapter.forEntrance(entranceId, on).single().absentDays
    }

    private fun days(from: LocalDate, to: LocalDate) = ChronoUnit.DAYS.between(from, to).toInt()

    @Test
    fun `PM-FEE-007 from 2023-12-31 the window runs from the change, not from the end of the absence`() {
        val from = LocalDate.of(2026, 2, 2)
        val to = LocalDate.of(2026, 4, 1)
        val cutoff = cutoffFrom(from)

        assertThat(absentDaysFor(absence(from, to, filedOn = cutoff))).isEqualTo(days(from, to))
        assertThat(absentDaysFor(absence(from, to, filedOn = cutoff.plusDays(1)))).isEqualTo(0)
        assertThat(absentDaysFor(absence(from, to, filedOn = to))).isEqualTo(0)   // in time under the old anchor only
    }

    @Test
    fun `PM-FEE-007 the period's legal date picks the anchor on each side of 2023-12-31`() {
        val from = LocalDate.of(2023, 11, 1)
        val to = LocalDate.of(2023, 12, 1)
        val declared = absence(from, to, filedOn = LocalDate.of(2023, 12, 20))   // 19 days after the end, 49 after the change

        assertThat(absentDaysFor(declared, LocalDate.of(2023, 12, 30))).isEqualTo(days(from, to))
        assertThat(absentDaysFor(declared, LocalDate.of(2023, 12, 31))).isEqualTo(0)
    }

    @Test
    fun `PM-FEE-007 PM-SYS-005 a window ending on a weekend runs to the next working day`() {
        val from = LocalDate.of(2026, 2, 6)                       // 15 days on is Saturday 21 February
        val to = LocalDate.of(2026, 4, 1)
        val monday = LocalDate.of(2026, 2, 23)

        assertThat(absentDaysFor(absence(from, to, filedOn = monday))).isEqualTo(days(from, to))
        assertThat(absentDaysFor(absence(from, to, filedOn = monday.plusDays(1)))).isEqualTo(0)
    }

    @Test
    fun `PM-FEE-007 a declaration handed in on time and entered after the window earns the exemption`() {
        val from = LocalDate.of(2026, 1, 1)
        val to = LocalDate.of(2026, 3, 1)
        val cutoff = cutoffFrom(from)
        val enteredLate = cutoff.plusDays(10)

        assertThat(absentDaysFor(absence(from, to, filedOn = enteredLate, handedInOn = cutoff)))
            .isEqualTo(days(from, to))
            .isGreaterThan(exemptionDays)
    }

    @Test
    fun `PM-FEE-007 a declaration handed in after the window is not applied, however soon it was entered`() {
        val from = LocalDate.of(2026, 1, 1)
        val oneDayLate = cutoffFrom(from).plusDays(1)

        assertThat(absentDaysFor(absence(from, LocalDate.of(2026, 3, 1), filedOn = oneDayLate))).isEqualTo(0)
    }

    @Test
    fun `PM-ORG-009 the view for charging reports business use and a separate entrance as two facts`() {
        whenever(units.findByEntranceId(entranceId)).thenReturn(
            listOf(
                PropertyUnit(UUID.randomUUID(), entranceId, "магазин 1", "FLAT", null, BigDecimal("50.0000"), separateEntrance = false, businessUse = true),
                PropertyUnit(UUID.randomUUID(), entranceId, "магазин 2", "FLAT", null, BigDecimal("30.0000"), separateEntrance = true, businessUse = true),
                PropertyUnit(UUID.randomUUID(), entranceId, "ап. 1", "FLAT", null, BigDecimal("10.0000"), separateEntrance = true),
                PropertyUnit(UUID.randomUUID(), entranceId, "ап. 2", "FLAT", null, BigDecimal("10.0000"), separateEntrance = false),
            ),
        )
        val view = adapter.forEntrance(entranceId, period)
        assertThat(view.map { Triple(it.designation, it.businessUse, it.separateEntrance) }).containsExactly(
            Triple("магазин 1", true, false), Triple("магазин 2", true, true), Triple("ап. 1", false, true), Triple("ап. 2", false, false),
        )
    }

    @Test
    fun `PM-BOOK-012 an entrance is registered or it is not, whatever units it has`() {
        val registered = UUID.randomUUID()
        whenever(entrances.existsById(registered)).thenReturn(true)
        assertThat(adapter.entranceExists(registered)).isTrue()
        assertThat(adapter.entranceExists(UUID.randomUUID())).isFalse()
    }

    @Test
    fun `PM-SEC-002 a unit's entrance is the one the registry holds it in, and none for a unit it does not hold`() {
        whenever(units.findById(unitId)).thenReturn(java.util.Optional.of(PropertyUnit(unitId, entranceId, "ап. 1", "FLAT", null, BigDecimal("100.0000"), false)))
        whenever(units.findById(UUID.fromString("00000000-0000-0000-0000-000000000001"))).thenReturn(java.util.Optional.empty())
        assertThat(adapter.entranceOf(unitId)).isEqualTo(entranceId)
        assertThat(adapter.entranceOf(UUID.fromString("00000000-0000-0000-0000-000000000001"))).isNull()
    }
}
