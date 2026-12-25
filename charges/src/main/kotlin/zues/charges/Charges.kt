package zues.charges

import zues.kernel.IdealParts
import zues.kernel.Money
import zues.kernel.allocateByWeight
import zues.kernel.assertPartsSumTo100
import zues.kernel.eur
import zues.kernel.sumMoney
import zues.law.AllocationKey
import zues.law.CATALOGUE_VERSION
import zues.law.CostItem
import zues.law.CostStream
import zues.law.ENGINE_VERSION
import zues.law.AbsenceRegime
import zues.law.Constant
import zues.law.LawReads
import zues.law.LegalDate
import zues.law.absenceRegimeOn
import zues.law.defaultKey
import zues.law.keyIsChangeableByAssembly
import java.time.LocalDate

/**
 * Charge computation. Pure: no clock, no I/O, no database, no model. ADR-001.
 * Every number it uses comes from @zues/law resolved at the legal date, and every
 * result carries the basis that produced it, so it can be reproduced. PM-FEE-014.
 */

/**
 * A самостоятелен обект — the independent property unit that carries ideal parts
 * and occupancy, and to which a charge is raised. Named `PropertyUnit` (not `Unit`)
 * to keep it clear of `kotlin.Unit`.
 */
data class PropertyUnit(
    val unitId: String,
    val designation: String,
    val idealParts: IdealParts,
    /** persons resident more than the statutory threshold. Rule: PM-FEE-008 */
    val occupants: Int,
    /** Rule: PM-FEE-005 — not counted for management and maintenance */
    val childrenUnder6: Int = 0,
    /** Rule: PM-FEE-009 — each adds one occupant equivalent */
    val animals: Int = 0,
    /** days of the legal date's calendar year the unit is declared not used, with a filed declaration. Rule: PM-FEE-006/007 */
    val absentDays: Int = 0,
    /** pays the assembly's multiple: business or professional use reached through the common parts — not through a separate street entrance. Rule: PM-FEE-010 */
    val businessUse: Boolean = false,
    /**
     * the multiple the assembly set for this unit, as the tariff version in force adopted it under its decision; none
     * where the tariff's own [Tariff.businessMultiplier] is the figure (a calculator's request). Rule: PM-FEE-010
     */
    val businessMultiple: Int? = null,
    /** what the unit's own meters read for the period, in thousandths of the unit of measure, by metered item. Rule: PM-FEE-017 */
    val readings: Map<CostItem, Long> = emptyMap(),
)

/** A tariff exists only because the general assembly adopted it. Rule: PM-FEE-012 */
data class TariffLine(
    val stream: CostStream,
    val key: AllocationKey,
    /** the GA decision that adopted it — without one, nothing can be billed */
    val decisionId: String,
    /** per unit of the key (per person, per unit) */
    val rateMinor: Long? = null,
    /** or a pot to allocate across the entrance */
    val totalMinor: Long? = null,
    /** a named cost within the stream — a concierge line is a maintenance line (PM-FEE-011) */
    val item: CostItem? = null,
)

/**
 * A metered cost billed from each unit's own reading (Rule: PM-FEE-017): one price per unit of measure,
 * adopted by GA decision (PM-FEE-012). Never allocated by a statutory key; it changes no other line.
 */
data class ConsumptionLine(
    val item: CostItem,
    /** per unit of measure (m³, kWh), in minor units */
    val priceMinor: Long,
    val decisionId: String,
)

data class Tariff(
    val entranceId: String,
    val period: String,          // YYYY-MM
    val legalDate: LegalDate,    // the date the law is read at (PM-SYS-002)
    val lines: List<TariffLine>,
    /** chosen within the statutory range by GA decision. Rule: PM-FEE-010 */
    val businessMultiplier: Int? = null,
    /** metered costs, billed per unit from its reading. Rule: PM-FEE-017 */
    val consumption: List<ConsumptionLine> = emptyList(),
    /** the reasoned GA decision that chose [businessMultiplier] (чл. 51 ал. 5). Rule: PM-FEE-010 */
    val businessMultiplierDecisionId: String? = null,
)

/** A unit a consumption line could not bill: no reading for it. Nothing is estimated. Rule: PM-FEE-017 */
data class MissingReading(val unitId: String, val item: CostItem)

data class ChargeLine(
    val stream: CostStream,
    val key: AllocationKey,
    val amount: Money,
    /** how the number was derived, in words. Rule: PM-FEE-018 */
    val derivation: String,
    /** the GA decision behind this line — its rate or pot, and its key where the assembly chooses one. Rule: PM-FEE-003 */
    val decisionId: String,
    val item: CostItem? = null,
)

data class UnitCharge(
    val unitId: String,
    val designation: String,
    val lines: List<ChargeLine>,
    val total: Money,
    val chargeablePersons: Int,
)

/**
 * The frozen snapshot the run computed from. Rule: PM-FEE-014, PM-LAW-002 — [constants] is every dated law row the run
 * read, as the law holds it (value as text, in-force-from, source, verified), so [recomputeChargeRun] needs nothing else.
 */
data class Basis(
    val legalDate: LegalDate,
    val units: List<PropertyUnit>,
    val tariff: Tariff,
    val constants: List<Constant>,
)

data class ChargeRun(
    val entranceId: String,
    val period: String,
    val legalDate: LegalDate,
    val lawVersion: String,
    val engineVersion: String,
    val charges: List<UnitCharge>,
    val total: Money,
    val basis: Basis,
    /** units a consumption line did not bill, for want of a reading (PM-FEE-017) */
    val missingReadings: List<MissingReading> = emptyList(),
)

/**
 * Rule: PM-FEE-005, PM-FEE-006, PM-FEE-008, PM-FEE-009, PM-FEE-010 — the persons a unit is charged for on [on]. What a
 * declared absence does is the regime in force then (PM-FEE-006): an exemption before 2023-09-29, nothing between, and
 * from 2023-12-31 one person for a unit used up to the law's days in the calendar year. A unit paying the multiple is
 * charged for at least the law's minimum of persons, once that row is in force (PM-FEE-010): never zero.
 */
fun chargeablePersons(u: PropertyUnit, on: LegalDate, law: LawReads = LawReads.live()): Int {
    val animalEquiv = law.intOn("ANIMAL_OCCUPANT_EQUIVALENT", on)
    // TODO(legal): PM-FEE-006 — the regimes and their days are the recommended answer of 2026-12-24, not confirmed by
    // counsel; before 2023-09-29 the exemption is full, the GA's reduced share not built.
    val regime = absenceRegimeOn(on, law)
    val persons = if (regime == AbsenceRegime.ONE_PERSON &&
        LocalDate.parse(on).lengthOfYear() - u.absentDays <= law.intOn("ONE_PERSON_USE_DAYS", on)
    ) {
        1
    } else {
        val exempt = regime == AbsenceRegime.EXEMPTION && u.absentDays > law.intOn("ABSENCE_EXEMPTION_DAYS", on)
        val present = if (exempt) 0 else u.occupants
        maxOf(0, present - (if (present > 0) u.childrenUnder6 else 0)) + u.animals * animalEquiv
    }
    // TODO(legal): PM-FEE-010 — the floor is a recommended answer by analogy, not confirmed by counsel.
    val floor = if (u.businessUse) law.inForce("BUSINESS_UNIT_MIN_PERSONS", on) else null
    return if (floor != null) maxOf(persons, floor.value.toBigDecimal().intValueExact()) else persons
}

private fun weightFor(u: PropertyUnit, key: AllocationKey, on: LegalDate, law: LawReads): Long = when (key) {
    AllocationKey.PER_PERSON -> chargeablePersons(u, on, law).toLong()
    AllocationKey.BY_IDEAL_PARTS -> u.idealParts.ppmPct.toLong()
    AllocationKey.PER_UNIT -> 1L
    AllocationKey.METERED -> throw IllegalStateException("METERED is not a statutory key (PM-FEE-017)")
}

/** Rule: PM-FEE-010 — business use pays a multiple, on management and maintenance only: the unit's own figure, else the tariff's — never a default */
private fun multiplierFor(u: PropertyUnit, t: Tariff, stream: CostStream, law: LawReads): Int {
    if (!u.businessUse || stream == CostStream.REPAIR_FUND) return 1
    val chosen = u.businessMultiple ?: t.businessMultiplier
        ?: throw IllegalArgumentException("the assembly sets the multiple for business use, and unit ${u.designation} has none (PM-FEE-010)")
    requireBusinessMultiple(chosen, t.legalDate, law)
    return chosen
}

/**
 * Rule: PM-FEE-010 — the one check that a business multiple sits inside the statutory range in force on [on]; the range
 * is the law's dated rows, never a literal. Every edge that takes a figure asks this, whether or not a unit pays it.
 */
// TODO(legal): PM-FEE-010 — the range is unconfirmed by counsel.
// Rule: PM-FEE-010
fun requireBusinessMultiple(multiple: Int, on: LegalDate, law: LawReads = LawReads.live()) {
    val min = law.intOn("BUSINESS_USE_MULTIPLIER_MIN", on)
    val max = law.intOn("BUSINESS_USE_MULTIPLIER_MAX", on)
    require(multiple in min..max) { "business multiplier $multiple is outside the statutory range $min–$max (PM-FEE-010)" }
}

private fun fmtWeight(key: AllocationKey, u: PropertyUnit, on: LegalDate, law: LawReads): String = when (key) {
    AllocationKey.BY_IDEAL_PARTS -> "${u.idealParts.format()}%"
    AllocationKey.PER_PERSON -> "${chargeablePersons(u, on, law)} person(s)"
    AllocationKey.PER_UNIT -> "1 unit"
    AllocationKey.METERED -> throw IllegalStateException("METERED is not a statutory key (PM-FEE-017)")
}

/** A reading kept in thousandths, written with its three decimals: 12345 → "12.345", 5 → "0.005". */
private fun thousandths(q: Long): String {
    val a = Math.abs(q)
    return "${if (q < 0) "-" else ""}${a / 1_000}.${(a % 1_000).toString().padStart(3, '0')}"
}

private fun roundDiv(a: Long, b: Long): Long = (a + b / 2) / b

/**
 * Rule: PM-FEE-014, PM-LAW-002 — [law] is read for every legal number, and the rows it handed out become the basis's
 * constants; the live law by default.
 */
// Rule: PM-FEE-014, PM-LAW-002
fun computeChargeRun(entranceId: String, units: List<PropertyUnit>, tariff: Tariff, law: LawReads = LawReads.live()): ChargeRun {
    assertPartsSumTo100(units.map { it.idealParts })                 // PM-ORG-002
    for (line in tariff.lines) {
        if (line.decisionId.isBlank()) {
            throw IllegalStateException("tariff line ${line.stream} has no GA decision — cannot bill (PM-FEE-012)")
        }
        if (line.key == AllocationKey.METERED || line.item?.metered == true) {           // Rule: PM-FEE-017
            throw IllegalStateException("a metered cost is billed from each unit's reading, in the tariff's consumption lines — not by a key (PM-FEE-017)")
        }
        if (!keyIsChangeableByAssembly(line.stream) && line.key != defaultKey(line.stream)) {
            throw IllegalStateException("${line.stream} must be allocated ${defaultKey(line.stream)} (PM-FEE-004, PM-FUND-003)")
        }
        line.item?.let { item ->                                          // Rule: PM-FEE-011
            if (line.stream != item.stream) {
                throw IllegalStateException("$item is a ${item.stream} cost, not ${line.stream} (PM-FEE-011)")
            }
            if (tariff.lines.count { it.item == item } > 1) {
                throw IllegalStateException("$item is on more than one line — a tariff names it once (PM-FEE-011)")
            }
            // every one of the stream's own lines, so the answer does not depend on their order
            val streamKeys = tariff.lines.filter { it.stream == item.stream && it.item == null }.map { it.key }.toSet()
                .ifEmpty { setOf(defaultKey(item.stream)) }
            if (streamKeys != setOf(line.key)) {
                throw IllegalStateException("$item must be allocated as ${item.stream} is (${streamKeys.joinToString()}) (PM-FEE-011)")
            }
        }
    }

    for (line in tariff.consumption) {                                                    // Rule: PM-FEE-017
        if (line.decisionId.isBlank()) {
            throw IllegalStateException("consumption line ${line.item} has no GA decision — cannot bill (PM-FEE-012)")
        }
        if (!line.item.metered) throw IllegalStateException("${line.item} is not a metered cost (PM-FEE-017)")
        if (line.priceMinor <= 0) throw IllegalStateException("consumption line ${line.item} needs a positive price (PM-FEE-017)")
        if (tariff.consumption.count { it.item == line.item } > 1) {
            throw IllegalStateException("${line.item} is on more than one consumption line — a tariff prices it once (PM-FEE-017)")
        }
    }
    for (u in units) {
        for ((item, reading) in u.readings) {
            if (!item.metered || reading < 0) {
                throw IllegalStateException("unit ${u.designation}: a $item reading of ${thousandths(reading)} is not a meter reading (PM-FEE-017)")
            }
            if (tariff.consumption.none { it.item == item }) {                          // a reading nothing prices is not dropped silently
                throw IllegalStateException("unit ${u.designation} has a $item reading, but the tariff prices no $item (PM-FEE-017)")
            }
        }
    }

    val on = tariff.legalDate
    val perUnit: Map<String, MutableList<ChargeLine>> = units.associate { it.unitId to mutableListOf<ChargeLine>() }

    for (line in tariff.lines) {
        val weights = units.map { weightFor(it, line.key, on, law) * multiplierFor(it, tariff, line.stream, law) }
        val total = line.totalMinor
        val rate = line.rateMinor
        val amounts: List<Money>
        val how: (PropertyUnit) -> String
        if (total != null) {
            amounts = allocateByWeight(eur(total), weights)
            how = { u -> "${eur(total).format()} split by ${line.key.name.lowercase()} · ${fmtWeight(line.key, u, on, law)}" }
        } else if (rate != null) {
            amounts = weights.map { w ->
                if (line.key == AllocationKey.BY_IDEAL_PARTS) {
                    eur(roundDiv(rate * w, IdealParts.WHOLE.ppmPct.toLong()))
                } else {
                    eur(rate * w)
                }
            }
            how = { u -> "${eur(rate).format()} × ${fmtWeight(line.key, u, on, law)}" }
        } else {
            throw IllegalStateException("tariff line ${line.stream} has neither a rate nor a total")
        }

        val label = line.item?.let { "${it.name.lowercase()} · " } ?: ""
        units.forEachIndexed { i, u ->
            val note = if (u.businessUse && line.stream != CostStream.REPAIR_FUND) {
                " · business ×${multiplierFor(u, tariff, line.stream, law)}" +
                    (tariff.businessMultiplierDecisionId?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "")
            } else {
                ""
            }
            perUnit.getValue(u.unitId).add(ChargeLine(line.stream, line.key, amounts[i], label + how(u) + note, line.decisionId, line.item))
        }
    }

    // Rule: PM-FEE-017 — what each unit's own meter read, times the adopted price, half-up to the cent. It is not a
    // share of a common cost, so no key touches it; an unread meter bills nothing and is listed, never estimated.
    // PM-FEE-010's multiple is of "the standard rate" — a share of the common costs — so the business multiplier is
    // not applied to a metered line: read in S-G1-02e, confirmed by the owner on 2026-09-30 (#65).
    val missing = mutableListOf<MissingReading>()
    for (line in tariff.consumption) {
        val uom = line.item.unitOfMeasure ?: ""
        for (u in units) {
            val reading = u.readings[line.item]
            if (reading == null) {
                missing += MissingReading(u.unitId, line.item)
                continue
            }
            val product = try {
                Math.multiplyExact(reading, line.priceMinor)
            } catch (e: ArithmeticException) {
                throw IllegalStateException("unit ${u.designation}: ${thousandths(reading)} $uom × ${eur(line.priceMinor).format()} is out of range (PM-FEE-017)")
            }
            val amount = eur(roundDiv(product, 1_000))
            val how = "${line.item.name.lowercase()} · ${thousandths(reading)} $uom × ${eur(line.priceMinor).format()}/$uom (metered)"
            perUnit.getValue(u.unitId).add(ChargeLine(line.item.stream, AllocationKey.METERED, amount, how, line.decisionId, line.item))
        }
    }

    val charges = units.map { u ->
        val lines = perUnit.getValue(u.unitId).toList()
        UnitCharge(u.unitId, u.designation, lines, sumMoney(lines.map { it.amount }), chargeablePersons(u, on, law))
    }

    return ChargeRun(
        entranceId = entranceId,
        period = tariff.period,
        legalDate = on,
        lawVersion = CATALOGUE_VERSION,
        engineVersion = ENGINE_VERSION,
        charges = charges,
        total = sumMoney(charges.map { it.total }),
        basis = Basis(
            legalDate = on,
            units = units,
            tariff = tariff,
            constants = law.rows,                                       // what the run read, not a list kept beside it
        ),
        missingReadings = missing,
    )
}

/**
 * Rule: PM-FEE-014, PM-LAW-002 — a past run recomputed from its stored basis alone: its units, its tariff and the law
 * rows it froze. A row the law gained since cannot reach it, so the figures come back to the cent.
 */
// Rule: PM-FEE-014, PM-LAW-002
fun recomputeChargeRun(entranceId: String, basis: Basis): ChargeRun =
    computeChargeRun(entranceId, basis.units, basis.tariff, LawReads.replaying(basis.constants))
