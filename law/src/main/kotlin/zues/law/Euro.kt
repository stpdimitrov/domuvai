package zues.law

import java.math.BigDecimal
import java.math.RoundingMode

/** The lev-to-euro conversion rate, a dated row of the law (PM-FEE-016). */
const val EUR_BGN_RATE: String = "EUR_BGN_RATE"

/**
 * A historic lev amount carried into euro (Rule: PM-FEE-016): the original amount in stotinki, the rate row it was
 * converted at — its value as text, never a float — and the euro cents it became. Kept whole beside the posting, so a
 * pre-2026 record is read back as it was, never re-derived (ADR-006).
 */
data class BgnConversion(val originalMinor: Long, val rate: Constant, val convertedMinor: Long) {
    /** The first day of the euro: the rate row's own in-force-from. A lev record is dated before it. */
    val changeover: LegalDate get() = rate.inForceFrom
}

/** A lev amount dated on or after the changeover: from that day every amount is euro (PM-FEE-016). */
class BgnAfterChangeover(val valueDate: LegalDate, val changeover: LegalDate) : IllegalArgumentException(
    "a BGN record dated $valueDate is refused: from $changeover every amount is in euro (PM-FEE-016)",
)

/**
 * The fixed conversion rate: the first `EUR_BGN_RATE` row, in force from the changeover. The rate is irrevocable, so a
 * lev record of any earlier day converts at this one row — there is no rate "in force" on a day before the euro.
 */
// Rule: PM-FEE-016, PM-SYS-002
fun euroChangeoverRate(table: List<Constant> = CONSTANTS): Constant =
    table.filter { it.code == EUR_BGN_RATE }.minByOrNull { it.inForceFrom }
        ?: throw NoSuchElementException("no constant $EUR_BGN_RATE — stop and ask (PM-SYS-001)")

/**
 * The one conversion of a lev amount into euro (Rule: PM-FEE-016). Stotinki are divided by the full six-figure rate —
 * never multiplied by its inverse — and the result is rounded half up to the cent (away from zero, so a credit
 * converts as its debit does), as the euro changeover law prescribes. Integer in, integer out: no float is ever
 * formed, so an amount past a double's 2^53 still converts exactly. A record dated on or after the changeover is
 * refused ([BgnAfterChangeover]).
 */
// Rule: PM-FEE-016
fun bgnToEur(originalMinor: Long, valueDate: LegalDate, table: List<Constant> = CONSTANTS): BgnConversion {
    val rate = euroChangeoverRate(table)
    if (valueDate >= rate.inForceFrom) throw BgnAfterChangeover(valueDate, rate.inForceFrom)
    val converted = BigDecimal.valueOf(originalMinor).divide(BigDecimal(rate.value), 0, RoundingMode.HALF_UP)
    return BgnConversion(originalMinor, rate, converted.longValueExact())
}
