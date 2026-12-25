package zues.charges

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import zues.kernel.IdealParts
import zues.law.AllocationKey
import zues.law.Constant
import zues.law.CostStream
import zues.law.LawReads
import zues.law.appendDated
import zues.law.constantInForce

/**
 * Rule: PM-LAW-002, PM-FEE-014 — a run's basis names every dated law row it read, taken from the reads themselves, and a
 * past run recomputes from that basis alone, whatever rows the law gained since.
 */
class ChargeBasisTest {

    private val on = "2026-09-13"

    /** A shop with nobody registered, paying the multiple, beside a flat of three. */
    private val units = listOf(
        PropertyUnit("shop", "магазин", IdealParts.of("40"), occupants = 0, businessUse = true),
        PropertyUnit("flat", "ап. 1", IdealParts.of("60"), occupants = 3),
    )

    private fun tariff(legalDate: String = on) = Tariff(
        "e1", legalDate.substring(0, 7), legalDate,
        listOf(TariffLine(CostStream.MANAGEMENT, AllocationKey.PER_PERSON, "GA-1", rateMinor = 500L)),
        businessMultiplier = 3, businessMultiplierDecisionId = "GA-2",
    )

    @Test
    fun `PM-LAW-002 a run's basis names every dated constant it read, as the law holds the row in force`() {
        val run = computeChargeRun("e1", units, tariff())
        val read = run.basis.constants.map { it.code }
        assertEquals(
            listOf(
                "ABSENCE_REGIME", "ANIMAL_OCCUPANT_EQUIVALENT", "BUSINESS_UNIT_MIN_PERSONS",
                "BUSINESS_USE_MULTIPLIER_MAX", "BUSINESS_USE_MULTIPLIER_MIN", "ONE_PERSON_USE_DAYS",
            ),
            read,
        )
        run.basis.constants.forEach { assertEquals(constantInForce(it.code, on), it) }   // value as text, in force from, source, verified
        val floor = run.basis.constants.single { it.code == "BUSINESS_UNIT_MIN_PERSONS" }
        assertFalse(floor.verified)                                                       // an unconfirmed row shows as one
    }

    @Test
    fun `PM-LAW-002 a run under another law version stores those rows, and none it did not read`() {
        val before = computeChargeRun("e1", units, tariff("2020-05-01")).basis.constants
        val after = computeChargeRun("e1", units, tariff()).basis.constants
        assertEquals(constantInForce("ABSENCE_EXEMPTION_DAYS", "2020-05-01"), before.single { it.code == "ABSENCE_EXEMPTION_DAYS" })
        assertFalse(before.any { it.code == "ONE_PERSON_USE_DAYS" || it.code == "BUSINESS_UNIT_MIN_PERSONS" })   // not in force, never read
        assertFalse(after.any { it.code == "ABSENCE_EXEMPTION_DAYS" })                   // the regime then does not read it
        assertNotEquals(
            before.single { it.code == "ABSENCE_REGIME" }.inForceFrom,
            after.single { it.code == "ABSENCE_REGIME" }.inForceFrom,
        )
    }

    @Test
    fun `PM-FEE-014 a later row does not change a stored run's figures`() {
        val stored = computeChargeRun("e1", units, tariff())
        val shop = { r: ChargeRun -> r.charges.single { it.unitId == "shop" } }
        assertEquals(1, shop(stored).chargeablePersons)                                  // the floor's row
        // counsel corrects the floor after the run: a new dated row, in force on the run's legal date
        val corrected = appendDated(
            stored.basis.constants,
            Constant("BUSINESS_UNIT_MIN_PERSONS", "0", "2025-01-01", "counsel's correction (test)", true),
        )
        val live = computeChargeRun("e1", units, tariff(), LawReads.live(corrected))
        assertEquals(0, shop(live).chargeablePersons)                                    // the row matters to a fresh run
        assertNotEquals(stored.charges, live.charges)

        val again = recomputeChargeRun("e1", stored.basis)
        assertEquals(stored.charges, again.charges)                                      // to the cent, line by line
        assertEquals(stored.total, again.total)
        assertEquals(stored.basis, again.basis)                                          // the same rows, so the same basis_hash
        // and it is the basis that is read: the same run with its frozen floor row at "0" bills the shop for nobody
        val zeroFloor = stored.basis.constants.map { if (it.code == "BUSINESS_UNIT_MIN_PERSONS") it.copy(value = "0") else it }
        assertEquals(0, shop(recomputeChargeRun("e1", stored.basis.copy(constants = zeroFloor))).chargeablePersons)
    }
}
