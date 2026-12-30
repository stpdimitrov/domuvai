package zues.app.money

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import zues.app.identity_org.Deployment
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.mockito.kotlin.doReturn
import zues.app.registry.ChildrenCounted
import zues.app.registry.CountingBasis
import zues.app.registry.HouseholdCounting
import zues.app.registry.HouseholdMember
import zues.app.registry.UnitForCharging
import zues.app.registry.Units
import zues.law.constantOn
import zues.law.fundFloorOn
import zues.law.numberOn
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/**
 * The registry-sourced service with the `registry` port mocked — no Spring, no database.
 * Proves the cross-module read path and the occupancy guard run in the gate pack locally.
 */
class ChargeRunServiceTest {

    private val entranceId = UUID.randomUUID()
    private val u1 = UUID.randomUUID()
    private val u2 = UUID.randomUUID()
    private val units: Units = mock()
    private var rows: List<TariffVersionRow> = emptyList()
    /** Residents of the entrance and the month of birth on record for each, null with none. */
    private var residents: List<Pair<HouseholdMember, YearMonth?>> = emptyList()
    // registry's own reading of PM-FEE-005 over these residents, the age the law's on the legal date
    private val household = object : HouseholdCounting {
        override fun forPeriod(entranceId: UUID, period: YearMonth, on: LocalDate) = residents.map { (m, born) ->
            ChildrenCounted.of(m, born, period, constantOn("CHILD_AGE_NOT_COUNTED", on.toString()).value.toInt())
        }
    }
    private val service = ChargeRunService(units, tariffVersionsOver { rows }, household, FundFloors())   // the law's own floor

    private fun resident(unitId: UUID, flaggedChild: Boolean, bornIn: String? = null) =
        HouseholdMember(UUID.randomUUID(), entranceId, unitId, null, flaggedChild, LocalDate.of(2020, 1, 1), null) to bornIn?.let(YearMonth::parse)

    /** A run of [period] after the assembly adopted [lines] and [consumption] in a version in force since January. */
    private fun adopted(
        period: String,
        legalDate: String,
        businessMultiples: List<UnitMultiple> = emptyList(),
        lines: List<AdoptedLine>,
        consumption: List<MeteredPrice> = emptyList(),
        readings: List<ReadingRequest>? = null,
        since: String = "2026-01",
        absentShare: String? = null,
    ): StoredChargeRunRequest {
        rows = listOf(versionRow(entranceId, since, decisionId = "GA-2026-7", lines = lines, consumption = consumption, businessMultiples = businessMultiples, absentShare = absentShare))
        return StoredChargeRunRequest(period, legalDate, readings = readings)
    }

    @BeforeEach
    fun stubUnits() {
        whenever(units.forEntrance(eq(entranceId), any())).thenReturn(
            listOf(
                UnitForCharging(u1, "ап. 1", "60.0000", false),
                UnitForCharging(u2, "ап. 2", "40.0000", false),
            ),
        )
    }

    @Test
    fun `PM-FEE-011 a concierge line reaches the engine named, so its key is checked against maintenance's`() {
        val request = adopted(
            period = "2026-05", legalDate = "2026-05-01",
            lines = listOf(
                AdoptedLine("MAINTENANCE", "BY_IDEAL_PARTS", totalMinor = 10_000),
                AdoptedLine("MAINTENANCE", "PER_UNIT", rateMinor = 500, item = "CONCIERGE"),
            ),
        )
        assertThatThrownBy { service.preview(entranceId, request) }.hasMessageContaining("PM-FEE-011")
    }

    @Test
    fun `a by-ideal-parts run allocates the pot across the stored units`() {
        val response = service.preview(
            entranceId,
            adopted(
                period = "2026-05", legalDate = "2026-05-01",
                lines = listOf(AdoptedLine("MAINTENANCE", "BY_IDEAL_PARTS", totalMinor = 10_000)),
            ),
        )
        assertThat(response.totalMinor).isEqualTo(10_000)
        val byUnit = response.charges.associate { it.unitId to it.totalMinor }
        assertThat(byUnit[u1.toString()]).isEqualTo(6_000)
        assertThat(byUnit[u2.toString()]).isEqualTo(4_000)
    }

    @Test
    fun `PM-FEE-008 a per-person run bills each unit by its chargeable occupants`() {
        whenever(units.forEntrance(eq(entranceId), any())).thenReturn(
            listOf(
                UnitForCharging(u1, "ап. 1", "60.0000", false, occupants = 3),
                UnitForCharging(u2, "ап. 2", "40.0000", false, occupants = 1),
            ),
        )
        val response = service.preview(
            entranceId,
            adopted(
                period = "2026-05", legalDate = "2026-05-01",
                lines = listOf(AdoptedLine("MANAGEMENT", "PER_PERSON", rateMinor = 500)),
            ),
        )
        assertThat(response.totalMinor).isEqualTo(2_000)   // 500 × (3 + 1) persons
        val byUnit = response.charges.associate { it.unitId to it.totalMinor }
        assertThat(byUnit[u1.toString()]).isEqualTo(1_500)
        assertThat(byUnit[u2.toString()]).isEqualTo(500)
    }

    private fun perPerson(period: String) = adopted(
        period = period, legalDate = "$period-01",
        lines = listOf(AdoptedLine("MANAGEMENT", "PER_PERSON", rateMinor = 500)),
    )

    @Test
    fun `PM-FEE-005 a household member whose sixth birthday falls mid-period starts being counted from the following period`() {
        whenever(units.forEntrance(eq(entranceId), any())).thenReturn(
            listOf(UnitForCharging(u1, "ап. 1", "60.0000", false, occupants = 2), UnitForCharging(u2, "ап. 2", "40.0000", false, occupants = 1)),
        )
        // the hand-set flag still says a child: the month of birth on record wins over it
        val child = resident(u1, flaggedChild = true, bornIn = "2020-03")
        residents = listOf(resident(u1, flaggedChild = false), child, resident(u2, flaggedChild = false))

        val march = service.compute(entranceId, perPerson("2026-03"))            // the sixth birthday's period: not yet
        assertThat(march.run.charges.associate { it.unitId to it.total.amountMinor }[u1.toString()]).isEqualTo(500)
        val april = service.compute(entranceId, perPerson("2026-04"))            // the following period: counted
        assertThat(april.run.charges.associate { it.unitId to it.total.amountMinor }[u1.toString()]).isEqualTo(1_000)
        assertThat(april.run.basis.units.first { it.unitId == u1.toString() }.childrenUnder6).isEqualTo(0)

        // the basis says, per person, what the count came from, and the law row the age was read from
        val counting = requireNotNull(april.counting)
        assertThat(counting.members.single { it.memberId == child.first.id }.basis).isEqualTo(CountingBasis.BIRTH_MONTH)
        assertThat(counting.childAge.code).isEqualTo("CHILD_AGE_NOT_COUNTED")
        val stored = com.fasterxml.jackson.databind.ObjectMapper().readTree(BasisJson.of(april.run, april.version.id, counting))
        val childRow = stored.path("householdCounting").path("members").single { it.path("memberId").asText() == child.first.id.toString() }
        assertThat(childRow.path("counted").asBoolean()).isTrue()
        assertThat(childRow.path("basis").asText()).isEqualTo("BIRTH_MONTH")
        assertThat(stored.path("householdCounting").path("childAgeNotCounted").path("value").asText()).isEqualTo("6")
    }

    @Test
    fun `PM-FEE-005 a member with no month of birth recorded is counted by the hand-set flag, and the basis says so`() {
        whenever(units.forEntrance(eq(entranceId), any())).thenReturn(listOf(UnitForCharging(u1, "ап. 1", "100.0000", false, occupants = 3)))
        val flagged = resident(u1, flaggedChild = true)
        residents = listOf(resident(u1, flaggedChild = false), resident(u1, flaggedChild = false), flagged)

        val run = service.compute(entranceId, perPerson("2026-04"))
        assertThat(run.run.total.amountMinor).isEqualTo(1_000)                       // 500 × (3 − 1 child)
        assertThat(run.run.basis.units.single().childrenUnder6).isEqualTo(1)
        val counted = requireNotNull(run.counting).members.single { it.memberId == flagged.first.id }
        assertThat(counted.counted).isFalse()
        assertThat(counted.basis).isEqualTo(CountingBasis.HAND_SET_FLAG)
    }

    @Test
    fun `PM-FEE-005 a period that is not a month is refused before anything is counted`() {
        val request = perPerson("2026-04").copy(period = "2026-4")
        assertThatThrownBy { service.compute(entranceId, request) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("period")
    }

    @Test
    fun `a per-person run with no chargeable occupants is refused`() {
        // the default stub registers no occupants
        assertThatThrownBy {
            service.preview(
                entranceId,
                adopted(
                    period = "2026-05", legalDate = "2026-05-01",
                    lines = listOf(AdoptedLine("MANAGEMENT", "PER_PERSON", rateMinor = 500)),
                ),
            )
        }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("occupant")
    }

    @Test
    fun `an entrance with no registered units is rejected`() {
        assertThatThrownBy {
            service.preview(
                UUID.randomUUID(),
                adopted("2026-05", "2026-05-01", lines = emptyList()),
            )
        }.isInstanceOf(NoSuchElementException::class.java)
    }

    @Test
    fun `PM-FEE-006 a 2023-05 run exempts a unit absent beyond the window, a 2026-05 run charges one used up to 30 days as one person`() {
        fun run(legalDate: String, absentDays: Int): Map<String, Long> {
            whenever(units.forEntrance(eq(entranceId), any())).thenReturn(
                listOf(
                    UnitForCharging(u1, "ап. 1", "60.0000", false, occupants = 2, absentDays = absentDays),
                    UnitForCharging(u2, "ап. 2", "40.0000", false, occupants = 1),
                ),
            )
            val lines = listOf(AdoptedLine("MANAGEMENT", "PER_PERSON", rateMinor = 500))
            return service.preview(entranceId, adopted(period = legalDate.take(7), legalDate = legalDate, lines = lines, since = legalDate.take(4) + "-01"))
                .charges.associate { it.unitId to it.totalMinor }
        }
        val old = run("2023-05-01", numberOn("ABSENCE_EXEMPTION_DAYS", "2023-05-01").toInt() + 1)
        assertThat(old[u1.toString()]).isEqualTo(0)         // the repealed exemption still governs the old period
        assertThat(old[u2.toString()]).isEqualTo(500)
        val now = run("2026-05-01", 365 - numberOn("ONE_PERSON_USE_DAYS", "2026-05-01").toInt())
        assertThat(now[u1.toString()]).isEqualTo(500)       // two registered, used up to 30 days: as one person
        assertThat(now[u2.toString()]).isEqualTo(500)
    }

    @Test
    fun `PM-FEE-006 a 2023-06 stored run charges an absent unit the share its tariff version adopted, and a 2023-10 one refuses it`() {
        whenever(units.forEntrance(eq(entranceId), any())).thenReturn(
            listOf(UnitForCharging(u1, "ап. 1", "100.0000", false, occupants = 1, absentDays = 200)),
        )
        fun request(legalDate: String) = adopted(
            period = legalDate.take(7), legalDate = legalDate,
            lines = listOf(AdoptedLine("MANAGEMENT", "PER_PERSON", rateMinor = 500)), since = "2023-01", absentShare = "0.5",
        )
        val june = request("2023-06-01")
        assertThat(service.preview(entranceId, june).totalMinor).isEqualTo(250)          // the only unit, half a person: still billed
        assertThatThrownBy { service.preview(entranceId, june.copy(period = "2023-10", legalDate = "2023-10-01")) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-FEE-006")
    }

    @Test
    fun `PM-FEE-009 an animal adds an occupant-equivalent to a per-person charge`() {
        whenever(units.forEntrance(eq(entranceId), any())).thenReturn(
            listOf(UnitForCharging(u1, "ап. 1", "100.0000", false, occupants = 1, animals = 1)),
        )
        val response = service.preview(
            entranceId,
            adopted(
                period = "2026-05", legalDate = "2026-05-01",
                lines = listOf(AdoptedLine("MANAGEMENT", "PER_PERSON", rateMinor = 500)),
            ),
        )
        // one resident plus one animal-equivalent — the animal lifts the chargeable count
        assertThat(response.charges.single().chargeablePersons).isGreaterThan(1)
    }

    @Test
    fun `PM-FEE-017 a stored run bills a registered unit's reading, and refuses one for a unit it does not hold`() {
        val request = adopted(
            period = "2026-05", legalDate = "2026-05-01",
            lines = listOf(AdoptedLine("MAINTENANCE", "BY_IDEAL_PARTS", totalMinor = 10_000)),
            consumption = listOf(MeteredPrice("HEATING", 25)),
            readings = listOf(ReadingRequest(u2.toString(), "HEATING", "2")),
        )
        val response = service.preview(entranceId, request)
        assertThat(response.charges.single { it.unitId == u2.toString() }.lines.single { it.item == "HEATING" }.amountMinor).isEqualTo(50)
        assertThat(response.missingReadings).containsExactly(MissingReadingResponse(u1.toString(), "HEATING"))
        assertThatThrownBy { service.preview(entranceId, request.copy(readings = listOf(ReadingRequest(UUID.randomUUID().toString(), "HEATING", "2")))) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    // --- PM-FEE-010: who pays the assembly's multiple ---

    private val multiple = numberOn("BUSINESS_USE_MULTIPLIER_MAX", "2026-05-01").toInt()   // read, never typed
    private val shop = UUID.randomUUID()      // business, reached through the common parts
    private val corner = UUID.randomUUID()    // business, with its own street entrance
    private val door = UUID.randomUUID()      // its own street entrance, no business

    private fun business(vararg units: UnitForCharging) {
        whenever(this.units.forEntrance(eq(entranceId), any())).thenReturn(units.toList())
    }
    private fun shopUnit() = UnitForCharging(shop, "магазин 1", "40.0000", separateEntrance = false, businessUse = true)
    private fun cornerUnit() = UnitForCharging(corner, "магазин 2", "30.0000", separateEntrance = true, businessUse = true)
    private fun doorUnit() = UnitForCharging(door, "ап. 1", "20.0000", separateEntrance = true, businessUse = false)
    private fun flatUnit() = UnitForCharging(u2, "ап. 2", "10.0000", separateEntrance = false, businessUse = false)

    private fun perUnit(multiplier: Int?, stream: String = "MAINTENANCE") = adopted(
        period = "2026-05", legalDate = "2026-05-01", businessMultiples = listOfNotNull(multiplier?.let { UnitMultiple(shop.toString(), it) }),
        lines = listOf(AdoptedLine(stream, "PER_UNIT", rateMinor = 1_000)),
    )

    @Test
    fun `PM-FEE-010 a run takes no multiple of its own — a x3 decision cannot bill x5`() {
        val low = numberOn("BUSINESS_USE_MULTIPLIER_MIN", "2026-05-01").toInt()                       // the decision's figure
        business(shopUnit(), flatUnit().copy(idealParts = "60.0000"))
        val request = perUnit(low)
        assertThatThrownBy { service.preview(entranceId, request.copy(businessMultiplier = multiple)) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("takes no multiple").hasMessageContaining("PM-FEE-010")
        assertThatThrownBy { service.preview(entranceId, request.copy(businessMultiplierDecisionId = "GA-2026-8")) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("takes no multiple")
        val shopCharge = service.preview(entranceId, request).charges.single { it.unitId == shop.toString() }
        assertThat(shopCharge.totalMinor).isEqualTo(1_000L * low)                                    // the version's figure, under its decision
        assertThat(shopCharge.lines.single().derivation).endsWith("business ×$low (GA-2026-7)")
    }

    @Test
    fun `PM-FEE-014 a run's basis keeps each unit's multiple, so the bill is reproduced from it alone`() {
        business(shopUnit(), flatUnit().copy(idealParts = "60.0000"))
        val run = service.compute(entranceId, perUnit(multiple)).run
        val basis = com.fasterxml.jackson.databind.ObjectMapper().readTree(BasisJson.of(run))
        assertThat(basis.get("units").single { it.get("unitId").asText() == shop.toString() }.get("businessMultiple").asInt()).isEqualTo(multiple)
        assertThat(basis.get("tariff").get("businessMultiplierDecisionId").asText()).isEqualTo("GA-2026-7")
        val again = zues.charges.computeChargeRun(run.entranceId, run.basis.units, run.basis.tariff)
        assertThat(again.charges).isEqualTo(run.charges)
    }

    @Test
    fun `PM-FEE-010 business through the common parts pays the assembly's multiple — with its own street entrance, or with no business, a unit pays the standard rate`() {
        business(shopUnit(), cornerUnit(), doorUnit(), flatUnit())
        val byUnit = service.preview(entranceId, perUnit(multiple)).charges.associate { it.unitId to it.totalMinor }
        assertThat(byUnit).isEqualTo(
            mapOf(shop.toString() to 1_000L * multiple, corner.toString() to 1_000L, door.toString() to 1_000L, u2.toString() to 1_000L),
        )
    }

    @Test
    fun `PM-FEE-010 the decision that chose the multiple is carried to the line, and an empty shop pays one person times it`() {
        business(shopUnit().copy(idealParts = "50.0000"), flatUnit().copy(idealParts = "50.0000", occupants = 1))
        val request = adopted(
            period = "2026-05", legalDate = "2026-05-01", businessMultiples = listOf(UnitMultiple(shop.toString(), multiple)),
            lines = listOf(AdoptedLine("MANAGEMENT", "PER_PERSON", rateMinor = 500)),
        )
        val shopCharge = service.preview(entranceId, request).charges.single { it.unitId == shop.toString() }
        assertThat(shopCharge.totalMinor).isEqualTo(500L * multiple)                      // nobody registered: one person (PM-FEE-010)
        assertThat(shopCharge.lines.single().derivation).endsWith("business ×$multiple (GA-2026-7)")
    }

    @Test
    fun `PM-FEE-010 a run that would charge the multiple with none set on the version is refused, naming the units it would reach`() {
        business(shopUnit(), cornerUnit(), doorUnit(), flatUnit())
        assertThatThrownBy { service.preview(entranceId, perUnit(null)) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("PM-FEE-010").hasMessageContaining("магазин 1")
            .satisfies({ assertThat(it.message).doesNotContain("магазин 2", "ап. 1", "ап. 2") })
    }

    @Test
    fun `PM-FEE-010 a run that charges the multiple to no one needs none`() {
        business(cornerUnit(), doorUnit(), flatUnit().copy(idealParts = "50.0000"))        // no unit pays it
        assertThat(service.preview(entranceId, perUnit(null)).charges.map { it.totalMinor }).containsOnly(1_000L)

        business(shopUnit().copy(idealParts = "100.0000"))                                 // the repair fund is never multiplied
        val fund = adopted(
            period = "2026-05", legalDate = "2026-05-01",
            lines = listOf(AdoptedLine("REPAIR_FUND", "BY_IDEAL_PARTS", totalMinor = 5_000)),
        )
        assertThat(service.preview(entranceId, fund).totalMinor).isEqualTo(5_000)

        val water = adopted(                                                // nor is a metered cost
            period = "2026-05", legalDate = "2026-05-01", lines = emptyList(),
            consumption = listOf(MeteredPrice("WATER", 230)),
            readings = listOf(ReadingRequest(shop.toString(), "WATER", "10.000")),
        )
        assertThat(service.preview(entranceId, water).totalMinor).isEqualTo(2_300)
    }

    // --- PM-FEE-012: the amounts are the version in force's ---

    private fun maintenance(totalMinor: Long) = AdoptedLine("MAINTENANCE", "BY_IDEAL_PARTS", totalMinor = totalMinor)
    private fun previewIn(period: String) = service.preview(entranceId, StoredChargeRunRequest(period, "$period-01"))

    @Test
    fun `PM-FEE-012 a run bills the amounts of the version in force, every line under its decision`() {
        rows = listOf(versionRow(entranceId, "2026-01", decisionId = "GA-2026-7", lines = listOf(maintenance(10_000)), consumption = listOf(MeteredPrice("WATER", 230))))
        val response = service.preview(entranceId, StoredChargeRunRequest("2026-05", "2026-05-01", readings = listOf(ReadingRequest(u1.toString(), "WATER", "1"), ReadingRequest(u2.toString(), "WATER", "2"))))
        assertThat(response.totalMinor).isEqualTo(10_000 + 230 * 3)
        assertThat(response.charges.flatMap { it.lines }.map { it.decisionId }).containsOnly("GA-2026-7")
    }

    @Test
    fun `PM-FEE-012 a period with no version in force is refused`() {
        assertThatThrownBy { previewIn("2026-05") }.isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("2026-05").hasMessageContaining("PM-FEE-012")
        rows = listOf(versionRow(entranceId, "2026-06", lines = listOf(maintenance(10_000))))   // adopted, but not yet in force
        assertThatThrownBy { previewIn("2026-05") }.hasMessageContaining("PM-FEE-012")
    }

    @Test
    fun `PM-FEE-012 a run in a month after a newer version begins bills the newer one`() {
        rows = listOf(
            versionRow(entranceId, "2026-01", lines = listOf(maintenance(10_000))),
            versionRow(entranceId, "2026-04", lines = listOf(maintenance(12_000))),
        )
        assertThat(previewIn("2026-03").totalMinor).isEqualTo(10_000)
        assertThat(previewIn("2026-04").totalMinor).isEqualTo(12_000)
        assertThat(previewIn("2026-09").totalMinor).isEqualTo(12_000)
    }

    @Test
    fun `PM-FEE-012 a version whose validTo has passed is not used`() {
        rows = listOf(versionRow(entranceId, "2026-01", to = "2026-03", lines = listOf(maintenance(10_000))))
        assertThat(previewIn("2026-03").totalMinor).isEqualTo(10_000)                             // its last month
        assertThatThrownBy { previewIn("2026-04") }.hasMessageContaining("PM-FEE-012")
    }

    /** A run of [period] on a fund contribution of [aUnit] for each of two equal shares, in a version in force since May 2026. */
    private fun fundRun(period: String, aUnit: Long, legalDate: String = "$period-01"): ComputedRun =
        twoEqualShares(period, legalDate, AdoptedLine("REPAIR_FUND", "BY_IDEAL_PARTS", totalMinor = 2 * aUnit))

    private fun twoEqualShares(period: String, legalDate: String, vararg lines: AdoptedLine): ComputedRun {
        whenever(units.forEntrance(eq(entranceId), any())).thenReturn(
            listOf(UnitForCharging(u1, "ап. 1", "50.0000", false), UnitForCharging(u2, "ап. 2", "50.0000", false)),
        )
        return service.compute(entranceId, adopted(period, legalDate, lines = lines.toList(), since = "2026-05"))
    }

    @Test
    fun `PM-FUND-002 a version that met the floor when recorded is refused once the floor passes it, and a preview warns`() {
        assertThat(fundRun("2026-12", 630).belowFloor).isNull()

        val refused = fundRun("2027-01", 630)
        val floor = fundFloorOn("2027-01-01")!!.floorMinor
        assertThat(refused.belowFloor!!.shown).containsEntry("rule", "PM-FUND-002").containsEntry("floorMinor", floor)
        assertThat(refused.belowFloor!!.message).contains("$floor minor units").contains("unit ап. 1 would pay 630").contains("unit ап. 2 would pay 630")

        val preview = service.preview(entranceId, StoredChargeRunRequest("2027-01", "2027-01-01"))
        assertThat(preview.totalMinor).isEqualTo(1_260)                                     // still computed
        assertThat(preview.warnings).containsExactly(refused.belowFloor!!.message)
        assertThat(preview.fundFloor).isEqualTo(
            FundFloorWarningResponse(
                checked = true, floorMinor = floor, readOn = "2027-01-01", lawVersion = preview.lawVersion,
                units = listOf(UnitBelowFloorResponse(u1.toString(), "ап. 1", 630), UnitBelowFloorResponse(u2.toString(), "ап. 2", 630)),
            ),
        )
        // the same input issued is refused: the store answers the service's own finding, a 409 at the controller
        val store = ChargeRunStore(service, mock(), mock(), mock(), mock(), Deployment.SELF_MANAGED)
        assertThatThrownBy { store.issue(entranceId, StoredChargeRunRequest("2027-01", "2027-01-01"), aKeeper) }
            .isInstanceOf(FundBelowFloor::class.java).hasMessage(refused.belowFloor!!.message)
    }

    @Test
    fun `PM-FUND-002 a preview reads the higher floor, of the month billed or of the legal date`() {
        val higher = fundFloorOn("2027-01-01")!!.floorMinor
        assertThat(higher).isGreaterThan(fundFloorOn("2026-12-01")!!.floorMinor)
        fundRun("2027-01", 630)                                                              // the version and the units
        listOf("2027-01" to "2026-12-01", "2026-12" to "2027-01-01").forEach { (period, legalDate) ->
            val warning = service.preview(entranceId, StoredChargeRunRequest(period, legalDate)).fundFloor!!
            assertThat(warning.readOn).isEqualTo("2027-01-01")
            assertThat(warning.floorMinor).isEqualTo(higher)
        }
    }

    @Test
    fun `PM-FUND-002 a preview lists only the unit below the floor`() {
        val floor = fundFloorOn("2027-01-01")!!.floorMinor
        rows = listOf(versionRow(entranceId, "2026-05", lines = listOf(AdoptedLine("REPAIR_FUND", "BY_IDEAL_PARTS", totalMinor = 2 * floor))))
        whenever(units.forEntrance(eq(entranceId), any())).thenReturn(
            listOf(UnitForCharging(u1, "ап. 1", "40.0000", false), UnitForCharging(u2, "ап. 2", "60.0000", false)),
        )
        assertThat(previewIn("2027-01").fundFloor!!.units.map { it.unitId }).containsExactly(u1.toString())
    }

    @Test
    fun `PM-FUND-002 a preview that meets the floor carries no warning`() {
        fundRun("2027-01", 660)
        val preview = service.preview(entranceId, StoredChargeRunRequest("2027-01", "2027-01-01"))
        assertThat(preview.fundFloor).isNull()
        assertThat(preview.warnings).isEmpty()
    }

    @Test
    fun `PM-FUND-002 a preview with no floor in force says it was not checked`() {
        rows = listOf(versionRow(entranceId, "2025-01", lines = listOf(maintenance(10_000))))
        assertThat(previewIn("2025-05").fundFloor).isEqualTo(FundFloorWarningResponse(checked = false, note = FLOOR_NOT_CHECKED_SHOWN))
    }

    @Test
    fun `PM-FUND-002 a contribution that reaches both floors is billed in either year`() {
        assertThat(fundRun("2026-12", 660).belowFloor).isNull()
        assertThat(fundRun("2027-01", 660).belowFloor).isNull()
    }

    @Test
    fun `PM-FUND-002 a month of 2027 is judged by its own floor though the legal date sent is in 2026`() {
        val refused = fundRun("2027-01", 630, legalDate = "2026-12-01")
        assertThat(refused.belowFloor!!.shown).containsEntry("floorMinor", fundFloorOn("2027-01-01")!!.floorMinor)
            .containsEntry("legalDate", "2027-01-01")
    }

    @Test
    fun `PM-FUND-002 a large management line does not make up a low fund contribution`() {
        val run = twoEqualShares(
            "2027-01", "2027-01-01",
            AdoptedLine("MANAGEMENT", "BY_IDEAL_PARTS", totalMinor = 100_000),
            AdoptedLine("REPAIR_FUND", "BY_IDEAL_PARTS", totalMinor = 1_260),
        )
        assertThat(run.belowFloor!!.message).contains("would pay 630")
    }

    @Test
    fun `PM-FUND-002 two fund lines that together reach the floor are billed`() {
        val half = AdoptedLine("REPAIR_FUND", "BY_IDEAL_PARTS", totalMinor = 660)              // 330 a unit
        assertThat(twoEqualShares("2027-01", "2027-01-01", half, half).belowFloor).isNull()
    }
}
