package zues.law

import zues.kernel.addCalendarDays
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Statutory default interest on an unpaid amount over a run of days (PM-DEBT-006).
 *
 * [unpaidMinor] is in EUR minor units (PM-FEE-016). Days are Europe/Sofia calendar days, [from] and [through] both
 * counted; the caller names the first day of delay from the due date — this function does not decide it. Each day bears
 * the rate in force on that day ([defaultInterestRateOn]: from 2026-01-01 the half-year's ECB reference plus the margin)
 * divided by the day basis in force on that day, so a new dated row or a new half-year mid-period splits the sum at its
 * first day (PM-SYS-002, PM-LAW-003).
 *
 * Rounding: the exact sum is rounded once, to the minor unit, half-up. Each day's term is carried at [SCALE] decimal
 * places of a minor unit before that, so no day is rounded on its own.
 *
 * None when any day of the run has no rate or no day basis in force — never a plausible number standing in for it.
 * A partial payment is the caller's: interest on the balance before it, then on the balance after it, from its day.
 * [table] is the law's own; a test passes another.
 */
// Rule: PM-DEBT-006, PM-SYS-002
// TODO(legal): PM-DEBT-006 — the rate and day basis from 2026 are a recommended answer, unverified; none before 2026.
fun defaultInterestOn(unpaidMinor: Long, from: LegalDate, through: LegalDate, table: List<Constant>? = null): Long? {
    require(unpaidMinor >= 0) { "an unpaid amount is never negative" }
    if (through < from) return 0L
    var sum = BigDecimal.ZERO
    var day = from
    while (day <= through) {
        val rate = defaultInterestRateOn(day, table ?: CONSTANTS) ?: return null
        val basis = inForce(DEFAULT_INTEREST_DAY_BASIS, day, table) ?: return null
        sum += BigDecimal(unpaidMinor).multiply(rate.annualPct)
            .divide(BigDecimal(basis.value).movePointRight(2), SCALE, RoundingMode.HALF_UP)   // percent → share; a year → a day
        day = addCalendarDays(day, 1)
    }
    return sum.setScale(0, RoundingMode.HALF_UP).longValueExact()
}

/** Decimal places of a minor unit each day's term is carried at before the one rounding of the sum. */
private const val SCALE = 12

private fun inForce(code: String, on: LegalDate, table: List<Constant>?): Constant? =
    if (table == null) constantInForce(code, on) else constantInForce(code, on, table)

/**
 * Rule: PM-LAW-003 — a scheduled value changes only by a new dated row: [row] must come into force after every row
 * already held for its code, so it closes the latest one from its in-force day and no earlier day's figure moves. A
 * row dated on or before the latest one is an edit of history and is refused.
 */
// Rule: PM-LAW-003, PM-SYS-001
fun appendDated(table: List<Constant>, row: Constant): List<Constant> {
    val latest = table.filter { it.code == row.code }.maxOfOrNull { it.inForceFrom }
    require(latest == null || row.inForceFrom > latest) {
        "${row.code} from ${row.inForceFrom} is not after its latest row ($latest) — a new dated row, never an edit (PM-LAW-003)"
    }
    return table + row
}
