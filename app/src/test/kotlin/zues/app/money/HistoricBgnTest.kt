package zues.app.money

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import zues.law.BgnAfterChangeover
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/** Lev journals before the euro (PM-FEE-016), pure — no Spring, no database. */
class HistoricBgnTest {

    private val entrance = UUID.randomUUID()
    private val unit = UUID.randomUUID()
    private val dec2025 = LocalDate.of(2025, 12, 1)

    private fun opening(stotinki: Long) =
        listOf(BgnLeg(Ledger.RECEIVABLE, unit, stotinki), BgnLeg(Ledger.incomeAccount("MANAGEMENT"), null, -stotinki))

    @Test
    fun `PM-FEE-016 a lev journal keeps the original amount, the rate and the converted value`() {
        val journal = HistoricBgn.journal(entrance, UUID.randomUUID(), dec2025, opening(100_000), PostingActor.SYSTEM)

        val debit = journal.single { it.posting.account == Ledger.RECEIVABLE }
        assertThat(debit.posting.amountMinor).isEqualTo(51_129L)              // 1 000.00 лв → 511.29 €
        assertThat(debit.posting.currency).isEqualTo("EUR")
        assertThat(debit.origin.originalMinor).isEqualTo(100_000L)
        assertThat(debit.origin.originalCurrency).isEqualTo("BGN")
        assertThat(debit.origin.rate).isEqualByComparingTo(BigDecimal("1.95583"))
        assertThat(debit.origin.rate.scale()).isEqualTo(5)                    // exact, as the law's row holds it
        assertThat(debit.origin.convertedMinor).isEqualTo(debit.posting.amountMinor)
        assertThat(debit.origin.rateInForceFrom).isEqualTo(LocalDate.of(2026, 1, 1))
        assertThat(journal.single { it.posting.unitId == null }.posting.amountMinor).isEqualTo(-51_129L)
        assertThat(journal.map { it.origin.postingId }).isEqualTo(journal.map { it.posting.id })
    }

    @Test
    fun `PM-FEE-016 no floats - every amount and the rate are integers or exact decimals`() {
        val numeric = (BgnOriginRow::class.java.declaredFields + BgnOriginLine::class.java.declaredFields).map { it.type }
        assertThat(numeric).doesNotContain(Double::class.javaPrimitiveType, Float::class.javaPrimitiveType,
            java.lang.Double::class.java, java.lang.Float::class.java)
    }

    @Test
    fun `PM-FEE-016 a lev journal dated on or after the changeover is refused`() {
        assertThatThrownBy { HistoricBgn.journal(entrance, UUID.randomUUID(), LocalDate.of(2026, 1, 1), opening(100), PostingActor.SYSTEM) }
            .isInstanceOf(BgnAfterChangeover::class.java)
    }

    @Test
    fun `PM-FEE-016 a journal that no longer balances once converted is refused, no cent put anywhere`() {
        // 1.00 лв → 0.51 €; two 0.50 лв credits → 0.26 € each: one cent over.
        val legs = listOf(BgnLeg(Ledger.RECEIVABLE, unit, 100), BgnLeg("INCOME:MANAGEMENT", null, -50), BgnLeg("INCOME:MAINTENANCE", null, -50))
        assertThatThrownBy { HistoricBgn.journal(entrance, UUID.randomUUID(), dec2025, legs, PostingActor.SYSTEM) }
            .isInstanceOf(BgnJournalUnbalanced::class.java)
        assertThatThrownBy { HistoricBgn.journal(entrance, UUID.randomUUID(), dec2025, listOf(BgnLeg(Ledger.RECEIVABLE, unit, 100)), PostingActor.SYSTEM) }
            .isInstanceOf(BgnJournalUnbalanced::class.java)
    }

    @Test
    fun `PM-FEE-016 the statement shows both amounts of a lev record`() {
        val postings: PostingRepository = mock()
        val origins: BgnOriginRepository = mock()
        val journal = HistoricBgn.journal(entrance, UUID.randomUUID(), dec2025, opening(100_000), PostingActor.SYSTEM)
        val receivable = journal.single { it.posting.account == Ledger.RECEIVABLE }
        whenever(postings.findByUnitIdAndAccount(unit, Ledger.RECEIVABLE)).thenReturn(listOf(receivable.posting))
        whenever(origins.findAllById(any())).thenReturn(listOf(receivable.origin))

        val statement = StatementService(postings, mock(), mock(), mock(), origins, mock()).forUnit(unit)

        assertThat(statement.balanceMinor).isEqualTo(51_129L)
        assertThat(statement.bgnHistory).containsExactly(BgnOriginLine("2025-12-01", Ledger.RECEIVABLE, 100_000, "BGN", "1.95583", 51_129))
    }
}
