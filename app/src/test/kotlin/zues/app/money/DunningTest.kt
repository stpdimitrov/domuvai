package zues.app.money

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.app.assembly.GaDecisions
import zues.app.evidence.Documents
import zues.app.evidence.StoredDocument
import zues.app.registry.UnitForCharging
import zues.app.registry.Units
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * Staged dunning (PM-DEBT-009): reminder → formal notice → decision → чл. 410, each evidenced and dated, none skipped.
 * No database — the table, its append-only rules and the history read are in `DunningIT`.
 */
class DunningTest {

    private val entranceId = UUID.randomUUID()
    private val unitId = UUID.randomUUID()
    private val notice = UUID.randomUUID()
    private val april = LocalDate.parse("2026-04-01")

    private val postings: PostingRepository = mock()
    private val recorded = mutableListOf<DunningStepRow>()
    private val steps: DunningStepRepository = mock {
        on { findByUnitId(any()) } doReturn recorded
        on { findById(any()) } doReturn Optional.empty()
    }
    private val decisions: GaDecisions = mock()
    private val documents: Documents = mock {
        on { find(entranceId, notice) } doReturn mock<StoredDocument>()
    }
    private val aggregates: JdbcAggregateTemplate = mock()
    private val units: Units = mock {
        on { forEntrance(any(), any()) } doReturn listOf(UnitForCharging(unitId, "ап. 1", "100.0000", false))
    }
    private val service = DunningService(
        steps, postings, units, decisions, documents, aggregates, mock(), Clock.fixed(Instant.parse("2026-09-10T08:00:00Z"), ZoneOffset.UTC),
    )

    private fun receivable(date: LocalDate, amountMinor: Long) =
        PostingRow(UUID.randomUUID(), entranceId, UUID.randomUUID(), Ledger.RECEIVABLE, unitId, amountMinor, "EUR", date, null)

    private fun owing(vararg rows: PostingRow) = whenever(postings.findByUnitIdAndAccount(unitId, Ledger.RECEIVABLE)).thenReturn(rows.toList())

    /** Records [step] on [day] and keeps the row, as the table would. */
    private fun step(step: DunningStage, day: String, decisionId: String? = null, documentId: UUID? = notice): DunningStepView {
        val view = service.record(entranceId, "k-${recorded.size}-$step-$day", RecordDunningStepRequest(unitId, step, day, decisionId, documentId), null)
        argumentCaptor<DunningStepRow>().apply { verify(aggregates, atLeastOnce()).insert(capture()); recorded += lastValue }
        return view
    }

    private fun arrears() = ArrearsService(postings) { 30L }.also { it.dunning = steps }

    @Test
    fun `PM-DEBT-009 the court packet shows a complete escalation history — reminder, formal notice, decision, чл 410, each evidenced and dated`() {
        owing(receivable(april, 18_000))
        whenever(decisions.passed(entranceId, "GA-3")).thenReturn(true)
        step(DunningStage.REMINDER, "2026-05-10")
        step(DunningStage.FORMAL_NOTICE, "2026-06-10")
        step(DunningStage.DECISION, "2026-07-10", decisionId = "GA-3", documentId = null)
        step(DunningStage.ART_410, "2026-08-10")
        whenever(steps.findByUnitId(unitId)).thenReturn(recorded)
        val history = service.history(entranceId, unitId)
        assertEquals(listOf(DunningStage.REMINDER, DunningStage.FORMAL_NOTICE, DunningStage.DECISION, DunningStage.ART_410), history.map { it.step })
        assertEquals(listOf("2026-05-10", "2026-06-10", "2026-07-10", "2026-08-10"), history.map { it.stepDate })
        assertEquals(listOf(notice, notice, null, notice), history.map { it.documentId })
        assertEquals("GA-3", history[2].decisionId)
        assertEquals(DunningStage.ART_410, arrears().forUnit(unitId, LocalDate.parse("2026-09-10")).dunningStep)
        assertEquals(DunningStage.FORMAL_NOTICE, arrears().forUnit(unitId, LocalDate.parse("2026-06-30")).dunningStep)
    }

    @Test
    fun `PM-DEBT-009 no stage is skipped — a formal notice needs a reminder, чл 410 needs the decision`() {
        owing(receivable(april, 18_000))
        assertThrows<DunningOutOfOrder> { step(DunningStage.FORMAL_NOTICE, "2026-05-10") }
        step(DunningStage.REMINDER, "2026-05-10")
        assertThrows<DunningOutOfOrder> { step(DunningStage.FORMAL_NOTICE, "2026-05-01") }       // the reminder was not yet on record
        step(DunningStage.FORMAL_NOTICE, "2026-06-10")
        assertThrows<DunningOutOfOrder> { step(DunningStage.ART_410, "2026-07-10") }
    }

    @Test
    fun `PM-DEBT-009 each step is evidenced — a decision passed in this entrance, a stored document otherwise`() {
        owing(receivable(april, 18_000))
        assertThrows<IllegalArgumentException> { step(DunningStage.REMINDER, "2026-05-10", documentId = null) }
        assertThrows<IllegalArgumentException> { step(DunningStage.REMINDER, "2026-05-10", documentId = UUID.randomUUID()) }
        step(DunningStage.REMINDER, "2026-05-10")
        step(DunningStage.FORMAL_NOTICE, "2026-06-10")
        assertThrows<IllegalArgumentException> { step(DunningStage.DECISION, "2026-07-10", decisionId = "GA-9", documentId = null) }
    }

    @Test
    fun `PM-DEBT-009 a debt paid off ends its escalation — nothing owed is not dunned, and a new debt starts at the reminder`() {
        owing(receivable(april, 18_000), receivable(LocalDate.parse("2026-05-20"), -18_000), receivable(LocalDate.parse("2026-06-01"), 9_000))
        assertThrows<DunningOutOfOrder> { step(DunningStage.REMINDER, "2026-05-25") }
        verify(aggregates, never()).insert(any<DunningStepRow>())
        step(DunningStage.REMINDER, "2026-05-10")
        assertThrows<DunningOutOfOrder> { step(DunningStage.FORMAL_NOTICE, "2026-06-10") }       // the May reminder chased a paid debt
        assertNull(arrears().forUnit(unitId, LocalDate.parse("2026-06-10")).dunningStep)
    }
}
