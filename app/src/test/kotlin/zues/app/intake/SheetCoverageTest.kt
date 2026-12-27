package zues.app.intake

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SheetCoverageTest {

    private val units = listOf("ап. 1", "ап. 2")
    private fun row(designation: String, chargedMinor: Long = 100) = FeeRow(designation, "50.0000", 1, chargedMinor)

    @Test
    fun `PM-FEE-014 a sheet of exactly the registry's units is covered, in any order`() {
        assertThat(SheetCoverage.of(units, listOf(row("ап. 2"), row("ап. 1", 0))).covered).isTrue()
    }

    @Test
    fun `PM-FEE-014 a unit named twice leaves the sheet uncovered`() {
        val coverage = SheetCoverage.of(units, listOf(row("ап. 1"), row("ап. 2"), row("ап. 2")))
        assertThat(coverage.repeatedUnits).containsExactly("ап. 2")
        assertThat(coverage.covered).isFalse()
    }

    @Test
    fun `PM-FEE-014 missing, unknown and zero are each named`() {
        val coverage = SheetCoverage.of(units, listOf(row("ап. 1", 0), row("ап. 9", 0)))
        assertThat(coverage).isEqualTo(SheetCoverage(listOf("ап. 2"), listOf("ап. 9"), emptyList(), zeroTotal = true))
        assertThat(SheetCoverage.of(emptyList(), emptyList()).covered).`as`("no rows bill nothing").isFalse()
    }
}
