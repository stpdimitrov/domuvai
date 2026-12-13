package zues.app.money

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import zues.app.registry.HeldOn
import zues.app.registry.Holding
import zues.app.registry.Holdings
import zues.app.registry.OwnershipChanges
import zues.app.registry.TitleRole
import zues.app.registry.Units
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * A unit's arrears split at each change of its owners (PM-DEBT-012), with the registry's published answers mocked:
 * each debt stays with whoever owned the unit on its own date, and a credit stays with the debt it settled.
 */
class ArrearsByOwnerTest {

    private val entranceId = UUID.randomUUID()
    private val unitId = UUID.randomUUID()
    private val neighbour = UUID.randomUUID()
    private val seller = UUID.randomUUID()
    private val buyer = UUID.randomUUID()
    private val transfer = LocalDate.parse("2026-06-15")

    private val postings: PostingRepository = mock()
    private val units: Units = mock()
    private val holdings: Holdings = mock()
    private val changes: OwnershipChanges = mock()
    private val clock = Clock.fixed(Instant.parse("2026-07-31T22:30:00Z"), ZoneOffset.UTC)   // already 1 August in Sofia
    private val service = ArrearsByOwnerService(postings, units, holdings, changes, clock)

    private fun row(amount: Long, on: String, settles: String? = null) = PostingRow(
        UUID.randomUUID(), entranceId, UUID.randomUUID(), Ledger.RECEIVABLE, unitId, amount, "EUR", LocalDate.parse(on), settles?.let(LocalDate::parse),
    )

    private fun held(party: UUID, unit: UUID = unitId) = Holding(party, unit, "OWN", "1", "50", "50", "DECLARED")

    init {
        whenever(units.entranceOf(unitId)).thenReturn(entranceId)
        whenever(holdings.inForce(eq(entranceId), any(), eq(TitleRole.OWN))).thenAnswer { call ->
            val day = call.getArgument<LocalDate>(1)
            HeldOn(listOf(held(if (day < transfer) seller else buyer), held(UUID.randomUUID(), neighbour)), emptyList())
        }
        whenever(postings.findByUnitIdAndAccount(unitId, Ledger.RECEIVABLE)).thenReturn(
            listOf(
                row(5_000, "2026-05-01"), row(5_000, "2026-06-01"), row(5_000, "2026-07-01"),
                row(-5_000, "2026-07-05", settles = "2026-05-01"),     // paid after the transfer, against the seller's May debt
                row(-1_000, "2026-08-20", settles = "2026-06-01"),     // after the read day: not counted yet
            ),
        )
    }

    @Test
    fun `PM-DEBT-012 arrears accrued before a transfer stay with the seller, and the buyer's period shows only its own`() {
        whenever(changes.changedOn(entranceId, LocalDate.parse("2026-08-01"))).thenReturn(listOf(transfer))

        val split = service.forUnit(unitId, null)    // no day: the Sofia today, 2026-08-01

        assertThat(split.on).isEqualTo(LocalDate.parse("2026-08-01"))
        assertThat(split.periods).containsExactly(
            OwnerPeriodArrears(null, transfer, listOf(OwnerOfRecord(seller, "1")), 10_000, 5_000, 5_000),
            OwnerPeriodArrears(transfer, null, listOf(OwnerOfRecord(buyer, "1")), 5_000, 0, 5_000),
        )
        assertThat(split.totalMinor).isEqualTo(10_000)
    }

    @Test
    fun `PM-DEBT-012 a change of another unit's owners does not split this unit's arrears`() {
        val other = LocalDate.parse("2026-05-20")
        whenever(changes.changedOn(entranceId, LocalDate.parse("2026-05-31"))).thenReturn(listOf(other))

        val split = service.forUnit(unitId, LocalDate.parse("2026-05-31"))

        assertThat(split.periods).containsExactly(OwnerPeriodArrears(null, null, listOf(OwnerOfRecord(seller, "1")), 5_000, 0, 5_000))
    }

    @Test
    fun `PM-DEBT-012 a debt dated on the transfer day is the new owner's`() {
        val periods = listOf(OwnerSplit.Period(null, transfer, emptyList()), OwnerSplit.Period(transfer, null, emptyList()))

        val split = OwnerSplit.split(listOf(row(700, "2026-06-15"), row(300, "2026-06-14")), transfer, periods)

        assertThat(split.map { it.outstandingMinor }).containsExactly(300, 700)
    }
}
