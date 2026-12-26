package zues.app.money

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import zues.kernel.ReportNotReproduced
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/** The pure half of a report's correction path (PM-SYS-012). `MonthlyReportCorrectionIT` proves it over the tables. */
class MonthlyReportCorrectionTest {

    private val entrance = UUID.randomUUID()
    private val november = YearMonth.of(2027, 11)
    private val exportedAt = Instant.parse("2027-12-01T08:00:00Z")
    private val later = exportedAt.plusSeconds(3_600)

    private fun leg(account: String, amountMinor: Long, on: String) =
        PostingRow(UUID.randomUUID(), entrance, UUID.randomUUID(), account, null, amountMinor, "EUR", LocalDate.parse(on))

    private val ledger = listOf(leg("BANK:OPERATING", 4_000, "2027-11-01"), leg("INCOME:MAINTENANCE", -4_000, "2027-11-01"))
    private val asExported = monthlyFigures(november, ledger)

    @Test
    fun `PM-SYS-012 the same figures give the same snapshot lines whatever order the journal returns them in`() {
        assertThat(snapshotLines(monthlyFigures(november, ledger.reversed()))).isEqualTo(snapshotLines(asExported))
        assertThat(snapshotLines(asExported).map { it.key }).containsExactly("INCOME:MAINTENANCE", "BANK:OPERATING/opening", "BANK:OPERATING/closing")
        assertThatThrownBy { correctionCites(november, asExported, exportedAt, asExported, emptyList(), "no change", "keeper", later) }
            .isInstanceOf(ReportConflict::class.java).hasMessageContaining("nothing to correct")
    }

    @Test
    fun `PM-SYS-012 a correction cites the journals posted since that moved the figures, and refuses a change none explains`() {
        val note = UUID.randomUUID()
        val now = monthlyFigures(november, ledger + listOf(leg("BANK:OPERATING", -300, "2027-11-20"), leg("INCOME:MAINTENANCE", 300, "2027-11-20")))
        val late = listOf(
            LatePosting(note, "BANK:OPERATING", LocalDate.parse("2027-11-20")), LatePosting(note, "INCOME:MAINTENANCE", LocalDate.parse("2027-11-20")),
            LatePosting(UUID.randomUUID(), "RECEIVABLE", LocalDate.parse("2027-11-20")),            // moves no report line: not cited
        )
        assertThat(correctionCites(november, asExported, exportedAt, now, late, "credit note on ап. 1", "keeper", later)).containsExactly(note)

        val unexplained = assertThatThrownBy { correctionCites(november, asExported, exportedAt, now, late.take(1), "only the bank", "keeper", later) }
        unexplained.isInstanceOf(ReportNotReproduced::class.java).hasMessageContaining("INCOME:MAINTENANCE")
        assertThatThrownBy { correctionCites(november, asExported, exportedAt, now, emptyList(), "nothing posted", "keeper", later) }
            .isInstanceOf(ReportNotReproduced::class.java)
    }

    @Test
    fun `PM-SYS-012 a late posting moves the lines of its month only - a money account's opening too when dated before it`() {
        fun moved(account: String, on: String) = linesMoved(november, LatePosting(UUID.randomUUID(), account, LocalDate.parse(on)))
        assertThat(moved("INCOME:MANAGEMENT", "2027-11-30")).containsExactly("INCOME:MANAGEMENT")
        assertThat(moved("INCOME:MANAGEMENT", "2027-10-31")).isEmpty()
        assertThat(moved("CASH", "2027-10-31")).containsExactlyInAnyOrder("CASH/opening", "CASH/closing")
        assertThat(moved("BANK:OPERATING", "2027-11-01")).containsExactly("BANK:OPERATING/closing")
        assertThat(moved("BANK:OPERATING", "2027-12-01")).isEmpty()
        assertThat(moved("RECEIVABLE", "2027-11-05")).isEmpty()
    }
}
