package zues.app.intake

import com.fasterxml.jackson.annotation.JsonIgnore
import java.util.UUID

/**
 * The designations of the units an entrance is made of, as the registry holds them. Intake asks, `registry` answers: the
 * registry already listens to intake's events, so a dependency the other way would close a cycle (ADR-003).
 */
interface EntranceDesignations {
    fun of(entranceId: UUID): List<String>
}

/**
 * Whether a fee sheet is the entrance's whole sheet (ADR-012 §7): its rows are the registry's units one for one, and it
 * bills something. A sheet of some of the units, or of zeros, can match to the cent and prove nothing about the bill.
 */
data class SheetCoverage(
    val missingUnits: List<String>,    // registry units with no row
    val unknownUnits: List<String>,    // rows naming no registry unit
    val repeatedUnits: List<String>,   // named by more than one row
    val zeroTotal: Boolean,            // the firm's fees do not add up to more than nothing
) {
    @get:JsonIgnore   // the record states it once
    val covered: Boolean get() = missingUnits.isEmpty() && unknownUnits.isEmpty() && repeatedUnits.isEmpty() && !zeroTotal

    companion object {
        // Rule: PM-FEE-014
        fun of(units: List<String>, rows: List<FeeRow>): SheetCoverage {
            val held = units.map { it.trim() }.toSet()
            val named = rows.groupingBy { it.designation }.eachCount()
            return SheetCoverage(
                missingUnits = (held - named.keys).sorted(),
                unknownUnits = (named.keys - held).sorted(),
                repeatedUnits = named.filterValues { it > 1 }.keys.sorted(),
                zeroTotal = rows.sumOf { it.theirFeeMinor } <= 0,
            )
        }
    }
}
