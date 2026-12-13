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
import zues.app.assembly.RemissionMark
import zues.app.assembly.RemittedUnit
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

    /** GA-7 passed and remits the unit's debt, up to [ceilingMinor] where one was voted; [alsoUnder] are other ids of the same decision. */
    private fun remitting(ceilingMinor: Long? = null, vararg alsoUnder: String) {
        val mark = RemissionMark(listOf(RemittedUnit(unitId, ceilingMinor)), decisionId = "GA-7")
        (listOf("GA-7") + alsoUnder).forEach {
            whenever(decisions.passed(entranceId, it)).thenReturn(true)
            whenever(decisions.remission(entranceId, it)).thenReturn(mark)
        }
    }

    private fun request(amountMinor: Long, decisionId: String = "GA-7") = RecordRemissionRequest(unitId, amountMinor, remittedOn.toString(), decisionId)

    @Test
    fun `PM-DEBT-010 a remission credits the oldest debts first and debits REMITTED — never a bank, and balanced`() {
        owing()
        remitting()

        val view = service.record(entranceId, "k-1", request(20_000), recordedBy = null, by = aKeeper)

        // April's 15 000 still open goes first, then 5 000 of May — the order a payment follows (PM-DEBT-008)
        assertEquals(listOf(AllocatedPart("2026-04-01", 15_000), AllocatedPart("2026-05-01", 5_000)), view.allocation)
        assertEquals("GA-7", view.decisionId)
        val journal = Ledger.forRemission(
            RemissionRow(view.remissionId, entranceId, unitId, 20_000, "EUR", remittedOn, "GA-7", JsonbValue("{}"), "h", "1.3", "0", "k-1", null),
            PaymentAllocation.allocate(listOf(PaymentAllocation.OutstandingDebt(april, 15_000), PaymentAllocation.OutstandingDebt(may, 18_000)), 20_000),
            aKeeper,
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
        assertThrows<IllegalArgumentException> { service.record(entranceId, "k-1", request(1_000, "GA-9"), recordedBy = null, by = aKeeper) }
        verify(aggregates, never()).insert(any<Any>())
    }

    @Test
    fun `PM-DEBT-010 a remission never exceeds the open debt — it is no manual balance edit`() {
        owing()
        remitting()
        assertThrows<RemissionExceedsDebt> { service.record(entranceId, "k-1", request(33_001), recordedBy = null, by = aKeeper) }
        verify(aggregates, never()).insert(any<Any>())
        service.record(entranceId, "k-2", request(33_000), recordedBy = null, by = aKeeper)                      // the whole open debt is allowed
    }

    @Test
    fun `PM-DEBT-010 a passed decision with no remission mark, or one that does not name the unit, remits nothing`() {
        owing()
        whenever(decisions.passed(entranceId, "GA-8")).thenReturn(true)                         // passed, but remits no unit
        assertThrows<IllegalArgumentException> { service.record(entranceId, "k-1", request(1_000, "GA-8"), recordedBy = null, by = aKeeper) }
        whenever(decisions.passed(entranceId, "GA-7")).thenReturn(true)
        whenever(decisions.remission(entranceId, "GA-7")).thenReturn(RemissionMark(listOf(RemittedUnit(UUID.randomUUID())), "GA-7"))   // another unit's
        assertThrows<IllegalArgumentException> { service.record(entranceId, "k-2", request(1_000), recordedBy = null, by = aKeeper) }
        verify(aggregates, never()).insert(any<Any>())
    }

    @Test
    fun `PM-DEBT-010 a unit's remissions under one decision stay within the ceiling it voted, summed whichever of its ids each cited`() {
        owing()
        remitting(ceilingMinor = 10_000, "GA-7-merged")
        fun earlier(amountMinor: Long, decisionId: String) =
            RemissionRow(UUID.randomUUID(), entranceId, unitId, amountMinor, "EUR", april, decisionId, JsonbValue("{}"), "h", "1.3", "0", "e-$decisionId", null)
        // 4 000 under the sitting decision's id, 5 000 under its absentee merge's, and 2 000 under another decision that remits nothing here
        whenever(remissions.findByUnitId(unitId)).thenReturn(listOf(earlier(4_000, "GA-7"), earlier(5_000, "GA-7-merged"), earlier(2_000, "GA-3")))
        assertThrows<RemissionOverCeiling> { service.record(entranceId, "k-1", request(1_001, "GA-7-merged"), recordedBy = null, by = aKeeper) }
        verify(aggregates, never()).insert(any<Any>())
        service.record(entranceId, "k-2", request(1_000), recordedBy = null, by = aKeeper)                     // up to the ceiling is allowed
    }

    @Test
    fun `PM-DEBT-010 with no ceiling voted only the mark is checked, never a sum`() {
        owing()
        remitting()
        service.record(entranceId, "k-1", request(33_000), recordedBy = null, by = aKeeper)
        verify(remissions, never()).findByUnitId(any())
    }

    @Test
    fun `PM-DEBT-010 a retry with the same key is the same remission, another remission under it is refused`() {
        val prior = RemissionRow(UUID.randomUUID(), entranceId, unitId, 1_000, "EUR", remittedOn, "GA-7", JsonbValue("{}"), "h", "1.3", "0", "k-1", null)
        whenever(remissions.findByEntranceIdAndIdempotencyKey(entranceId, "k-1")).thenReturn(prior)
        assertEquals(prior.id, service.record(entranceId, "k-1", request(1_000), recordedBy = null, by = aKeeper).remissionId)
        assertThrows<IdempotencyKeyReused> { service.record(entranceId, "k-1", request(2_000), recordedBy = null, by = aKeeper) }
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
