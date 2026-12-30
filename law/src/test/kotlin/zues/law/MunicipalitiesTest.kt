package zues.law

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MunicipalitiesTest {

    // fixtures, not any municipality's ordinance: never shipped
    private val row = ZmdtStatementRow("TEST-A", "02-01", "a test ordinance", "2027-01-01", "2027-12-31")
    private val next = row.copy(dueMonthDay = "03-01", validFrom = "2028-01-01", validTo = null)

    @Test
    fun `PM-REG-006 the shipped table is empty, so no municipality has a due day`() {
        assertTrue(ZMDT_USERS_STATEMENTS.rows.isEmpty())
        assertNull(ZMDT_USERS_STATEMENTS.inForce("TEST-A", "2027-06-01"))
    }

    @Test
    fun `PM-REG-006 a row is returned on its first and last day and not outside them, nor to another municipality`() {
        val table = ZmdtStatementTable(listOf(row))
        assertNull(table.inForce("TEST-A", "2026-12-31"))
        assertEquals(row, table.inForce("TEST-A", "2027-01-01"))
        assertEquals(row, table.inForce("TEST-A", "2027-12-31"))
        assertNull(table.inForce("TEST-A", "2028-01-01"))
        assertNull(table.inForce("TEST-B", "2027-06-01"))
    }

    @Test
    fun `PM-REG-006 successive rows each answer for their own dates, and two municipalities may share dates`() {
        val table = ZmdtStatementTable(listOf(next, row, row.copy(municipality = "TEST-B")))
        assertEquals(row, table.inForce("TEST-A", "2027-12-31"))
        assertEquals(next, table.inForce("TEST-A", "2030-01-01"))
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

    @Test
    fun `PM-REG-006 a row added to the table without its own sign-off entry is refused`() {
        val added = lawRows(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), listOf(row))
        assertEquals("PM-REG-006", added.single().rule)
        assertEquals(1, lawRowRefusals(added, emptySet(), emptyList()).size)
    }
}
