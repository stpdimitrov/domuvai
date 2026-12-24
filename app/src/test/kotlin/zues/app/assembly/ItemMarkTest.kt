package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.LocalDate

/** The item type a paper decision states, checked against the law's majorities on the protocol's date. */
class ItemMarkTest {

    private val day = LocalDate.parse("2026-11-14")

    @Test
    fun `PM-FEE-002 a paper decision changing the split key states RUNNING_COST_SPLIT, carried at 51 percent of all parts and not below`() {
        assertThat(ItemMark("RUNNING_COST_SPLIT", "51").met(day).majorityRuleId).isEqualTo("RUNNING_COST_SPLIT@2023-09-29")
        assertThatThrownBy { ItemMark("RUNNING_COST_SPLIT", "50.99").met(day) }.isInstanceOf(ItemNotCarried::class.java)
        assertThatThrownBy { ItemMark("RUNNING_COST_SPLIT").met(LocalDate.parse("2023-09-28")) }.isInstanceOf(ItemNotCarried::class.java)
    }

    @Test
    fun `PM-FEE-003 the item type is one of an agenda item's, kept with the parts stated or without - a delegation short of its own is not judged here`() {
        assertThat(ItemMark("RUNNING_COST_SPLIT").met(day).forParts).isNull()
        assertThat(ItemMark("GENERAL", "10").met(day).majorityRuleId).startsWith("GENERAL@")   // of those represented: parts of all cannot judge it
        assertThatThrownBy { ItemMark("SPLIT").met(day) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { ItemMark("EXPULSION", "90").met(day) }.isInstanceOf(IllegalArgumentException::class.java)
        for (bad in listOf("0", "100.5", "-1", "5e1", ""))
            assertThatThrownBy { ItemMark("GENERAL", bad) }.describedAs(bad).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `PM-VOTE-004 a paper right of use over common parts fails at 99-99 percent of all parts and passes at 100`() {
        assertThatThrownBy { ItemMark("COMMON_PART_USE_RIGHT", "99.99").met(day) }.isInstanceOf(ItemNotCarried::class.java)
        assertThat(ItemMark("COMMON_PART_USE_RIGHT", "100").met(day).majorityRuleId).startsWith("COMMON_PART_USE_RIGHT@")
    }
}
