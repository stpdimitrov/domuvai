package zues.law

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.format.DateTimeParseException

class MunicipalitiesTest {

    // fixtures, not any municipality's ordinance: never shipped
    private val row = ZmdtStatementRow("ZZZ98", "02-01", "a test ordinance", "2027-01-01", "2027-12-31")
    private val next = row.copy(dueMonthDay = "03-01", validFrom = "2028-01-01", validTo = null)

    @Test
    fun `PM-REG-006 the shipped table is empty, so no municipality has a due day`() {
        assertTrue(ZMDT_USERS_STATEMENTS.rows.isEmpty())
        assertNull(ZMDT_USERS_STATEMENTS.inForce("ZZZ98", "2027-06-01"))
    }

    @Test
    fun `PM-REG-006 a row is returned on its first and last day and not outside them, nor to another municipality`() {
        val table = ZmdtStatementTable(listOf(row))
        assertNull(table.inForce("ZZZ98", "2026-12-31"))
        assertEquals(row, table.inForce("ZZZ98", "2027-01-01"))
        assertEquals(row, table.inForce("ZZZ98", "2027-12-31"))
        assertNull(table.inForce("ZZZ98", "2028-01-01"))
        assertNull(table.inForce("ZZZ99", "2027-06-01"))
    }

    @Test
    fun `PM-REG-006 successive rows each answer for their own dates, and two municipalities may share dates`() {
        val table = ZmdtStatementTable(listOf(next, row, row.copy(municipality = "ZZZ99")))
        assertEquals(row, table.inForce("ZZZ98", "2027-12-31"))
        assertEquals(next, table.inForce("ZZZ98", "2030-01-01"))
    }

    @Test
    fun `PM-REG-006 overlapping rows for one municipality are refused at load`() {
        listOf(
            row,
            next.copy(validFrom = "2027-12-31"),
            row.copy(validFrom = "2026-01-01", validTo = null),
        ).forEach { other ->
            assertThrows(IllegalArgumentException::class.java) { ZmdtStatementTable(listOf(row, other)) }
        }
    }

    private fun refused(bad: ZmdtStatementRow) = assertThrows(IllegalArgumentException::class.java) { ZmdtStatementTable(listOf(bad)) }

    private fun unreadable(bad: ZmdtStatementRow) = assertThrows(DateTimeParseException::class.java) { ZmdtStatementTable(listOf(bad)) }

    @Test
    fun `PM-REG-006 a municipality not in the EKATTE municipality form is refused`() {
        listOf("", " ", "68134", "zzz98", "ZZ98", "ZZZ9", "ZZZ980", "ЗЗЗ98", " ZZZ98", "ZZZ98 ").forEach { refused(row.copy(municipality = it)) }
    }

    @Test
    fun `PM-REG-006 a row naming no ordinance is refused`() {
        refused(row.copy(ordinanceReference = " "))
    }

    @Test
    fun `PM-REG-006 a due day that is no month and day, or 29 February, is refused`() {
        listOf("13-01", "02-30", "2-1", "").forEach { unreadable(row.copy(dueMonthDay = it)) }
        refused(row.copy(dueMonthDay = "02-29"))
    }

    @Test
    fun `PM-REG-006 a start that is no date is refused`() {
        unreadable(row.copy(validFrom = "2027-13-01"))
    }

    @Test
    fun `PM-REG-006 an end that is no date is refused`() {
        unreadable(row.copy(validTo = "2027-02-30"))
    }

    @Test
    fun `PM-REG-006 a row ending before it starts is refused, and a row of one day is kept`() {
        refused(row.copy(validTo = "2026-12-31"))
        val oneDay = row.copy(validTo = row.validFrom)
        assertEquals(oneDay, ZmdtStatementTable(listOf(oneDay)).inForce("ZZZ98", "2027-01-01"))
    }

    @Test
    fun `PM-REG-006 a row added to the table without its own sign-off entry is refused`() {
        val added = zmdtLawRows(row)
        assertEquals("ZZZ98|02-01|a test ordinance|2027-01-01|verified=false", added.single().key)
        assertEquals("PM-REG-006", added.single().rule)
        assertEquals(1, lawRowRefusals(added, emptySet(), emptyList()).size)
    }

    @Test
    fun `PM-REG-006 a signed open row, closed for a successor, keeps its sign-off valid`() {
        fun signed(r: LawRow) = LawRowSignOff(
            r.table, r.key, "A. Counsel", "a test bar registration", "2027-01-15",
            listOf(GazetteSource("a test act", "ДВ бр. 1/2027", "чл. 1")), "a test approval",
        )
        val open = row.copy(validTo = null)
        val first = signed(zmdtLawRows(open).single())
        val after = zmdtLawRows(open.copy(validTo = "2027-12-31"), next)
        ZmdtStatementTable(listOf(open.copy(validTo = "2027-12-31"), next))
        assertEquals(emptyList<String>(), lawRowRefusals(after, emptySet(), listOf(first, signed(after.last()))))
    }

    private fun zmdtLawRows(vararg rows: ZmdtStatementRow) =
        lawRows(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), rows.toList())
}
