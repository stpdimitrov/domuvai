package zues.app.money

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.app.assembly.GaDecisions
import zues.app.registry.UnitForCharging
import zues.app.registry.Units
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * A remission rests on a GA decision (PM-DEBT-010): what it posts, what it refuses, and how the arrears show it. No
 * database — the journal end to end, and the statement, are in `RemissionIT`.
 */
class RemissionTest {

    private val entranceId = UUID.randomUUID()
    private val unitId = UUID.randomUUID()
    private val april = LocalDate.parse("2026-04-01")
    private val may = LocalDate.parse("2026-05-01")
    private val remittedOn = LocalDate.parse("2026-06-10")

    private val postings: PostingRepository = mock()
    private val remissions: RemissionRepository = mock()
    private val decisions: GaDecisions = mock()
    private val aggregates: JdbcAggregateTemplate = mock()
    private val units: Units = mock {
        on { forEntrance(any(), any()) } doReturn listOf(UnitForCharging(unitId, "ап. 1", "100.0000", false))
    }
    private val service = RemissionService(
        remissions, postings, units, decisions, aggregates, mock(), Clock.fixed(Instant.parse("2026-06-10T08:00:00Z"), ZoneOffset.UTC),
    )

    private fun receivable(date: LocalDate, amountMinor: Long, settles: LocalDate? = null) = PostingRow(
        UUID.randomUUID(), entranceId, UUID.randomUUID(), Ledger.RECEIVABLE, unitId, amountMinor, "EUR", date, settles,
    )

    private fun owing() = whenever(postings.findByUnitIdAndAccount(unitId, Ledger.RECEIVABLE))
        .thenReturn(listOf(receivable(april, 18_000), receivable(may, 18_000), receivable(may.plusDays(5), -3_000, settles = april)))

    private fun request(amountMinor: Long, decisionId: String = "GA-7") = RecordRemissionRequest(unitId, amountMinor, remittedOn.toString(), decisionId)

    @Test
    fun `PM-DEBT-010 a remission credits the oldest debts first and debits REMITTED — never a bank, and balanced`() {
        owing()
        whenever(decisions.passed(entranceId, "GA-7")).thenReturn(true)

        val view = service.record(entranceId, "k-1", request(20_000), recordedBy = null)

        // April's 15 000 still open goes first, then 5 000 of May — the order a payment follows (PM-DEBT-008)
        assertEquals(listOf(AllocatedPart("2026-04-01", 15_000), AllocatedPart("2026-05-01", 5_000)), view.allocation)
        assertEquals("GA-7", view.decisionId)
        val journal = Ledger.forRemission(
            RemissionRow(view.remissionId, entranceId, unitId, 20_000, "EUR", remittedOn, "GA-7", JsonbValue("{}"), "h", "1.3", "0", "k-1", null),
            PaymentAllocation.allocate(listOf(PaymentAllocation.OutstandingDebt(april, 15_000), PaymentAllocation.OutstandingDebt(may, 18_000)), 20_000),
        )
        assertEquals(0, journal.sumOf { it.amountMinor })
        assertEquals(20_000, journal.single { it.account == Ledger.REMITTED }.amountMinor)
        assertEquals(setOf(Ledger.REMITTED, Ledger.RECEIVABLE), journal.map { it.account }.toSet())  // no BANK:, no CASH
        assertEquals(setOf(remittedOn), journal.map { it.valueDate }.toSet())
    }

    @Test
    fun `PM-DEBT-010 a write-off requires a protocol reference — no passed decision of the entrance, nothing is written`() {
        owing()
        whenever(decisions.passed(entranceId, "GA-9")).thenReturn(false)
        assertThrows<IllegalArgumentException> { service.record(entranceId, "k-1", request(1_000, "GA-9"), recordedBy = null) }
        verify(aggregates, never()).insert(any<Any>())
    }

    @Test
    fun `PM-DEBT-010 a remission never exceeds the open debt — it is no manual balance edit`() {
        owing()
        whenever(decisions.passed(entranceId, "GA-7")).thenReturn(true)
        assertThrows<RemissionExceedsDebt> { service.record(entranceId, "k-1", request(33_001), recordedBy = null) }
        verify(aggregates, never()).insert(any<Any>())
        service.record(entranceId, "k-2", request(33_000), recordedBy = null)                      // the whole open debt is allowed
    }

    @Test
    fun `PM-DEBT-010 a retry with the same key is the same remission, another remission under it is refused`() {
        val prior = RemissionRow(UUID.randomUUID(), entranceId, unitId, 1_000, "EUR", remittedOn, "GA-7", JsonbValue("{}"), "h", "1.3", "0", "k-1", null)
        whenever(remissions.findByEntranceIdAndIdempotencyKey(entranceId, "k-1")).thenReturn(prior)
        assertEquals(prior.id, service.record(entranceId, "k-1", request(1_000), recordedBy = null).remissionId)
        assertThrows<IdempotencyKeyReused> { service.record(entranceId, "k-1", request(2_000), recordedBy = null) }
        verify(aggregates, never()).insert(any<Any>())
    }

    @Test
    fun `PM-DEBT-010 the arrears show what was remitted as a remission, out of what is owed`() {
        val journal = UUID.randomUUID()
        whenever(postings.findByUnitIdAndAccount(unitId, Ledger.RECEIVABLE)).thenReturn(
            listOf(receivable(april, 18_000), PostingRow(UUID.randomUUID(), entranceId, journal, Ledger.RECEIVABLE, unitId, -5_000, "EUR", remittedOn, april)),
        )
        whenever(postings.findByUnitIdAndAccount(unitId, Ledger.REMITTED)).thenReturn(
            listOf(PostingRow(UUID.randomUUID(), entranceId, journal, Ledger.REMITTED, unitId, 5_000, "EUR", remittedOn)),
        )
        val arrears = ArrearsService(postings)
        assertEquals(13_000, arrears.forUnit(unitId, remittedOn).totalMinor)
        assertEquals(5_000, arrears.forUnit(unitId, remittedOn).remittedMinor)
        assertEquals(0, arrears.forUnit(unitId, remittedOn.minusDays(1)).remittedMinor)     // not yet remitted on the day before
        assertEquals(0, arrears.forUnit(unitId, remittedOn).advanceMinor)                   // never counted as an overpayment
    }
}
