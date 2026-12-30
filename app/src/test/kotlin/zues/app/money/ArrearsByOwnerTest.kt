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
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.Optional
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
    private val runs: ChargeRunRepository = mock()
    private val notes: ChargeNoteRepository = mock()
    private val lines: ChargeLineRepository = mock()

    /** A term of no days: each debt falls due on its own date, or the next working day. */
    private fun service(split: SaleSplit = SaleSplit.BY_DUE_DAY, term: Long = 0) = ArrearsByOwnerService(
        postings, units, OwnerAttribution(holdings, changes, runs, notes, lines, TermStarts.OwnDate, split) { term }, clock,
    )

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

        val split = service().forUnit(unitId, null)    // no day: the Sofia today, 2026-08-01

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

        val split = service().forUnit(unitId, LocalDate.parse("2026-05-31"))

        assertThat(split.periods).containsExactly(OwnerPeriodArrears(null, null, listOf(OwnerOfRecord(seller, "1")), 5_000, 0, 5_000))
    }

    @Test
    fun `PM-DEBT-012 a debt dated on the transfer day is the new owner's`() {
        val periods = listOf(OwnerSplit.Period(null, transfer, emptyList()), OwnerSplit.Period(transfer, null, emptyList()))

        val split = OwnerSplit.totals(Attributed(periods, OwnerSplit.shares(listOf(row(700, "2026-06-15"), row(300, "2026-06-14"))) { charge ->
            OwnerSplit.portions(SaleSplit.BY_DUE_DAY, periods, charge.amountMinor, YearMonth.parse("2026-06"), charge.valueDate)
        }))

        assertThat(split.map { it.outstandingMinor }).containsExactly(300, 700)
    }

    @Test
    fun `PM-ORG-011 a sale on the 14th splits the month's charge at the configured convention`() {
        val sale = LocalDate.parse("2026-06-14")
        whenever(holdings.inForce(eq(entranceId), any(), eq(TitleRole.OWN))).thenAnswer { call ->
            HeldOn(listOf(held(if (call.getArgument<LocalDate>(1) < sale) seller else buyer)), emptyList())
        }
        whenever(changes.changedOn(eq(entranceId), any())).thenReturn(listOf(sale))
        whenever(postings.findByUnitIdAndAccount(unitId, Ledger.RECEIVABLE)).thenReturn(listOf(row(1_000, "2026-06-01")))
        fun owed(split: SaleSplit, term: Long = 0) =
            service(split, term).forUnit(unitId, LocalDate.parse("2026-07-31")).periods.map { it.outstandingMinor }

        // the default: whole, to the owner on the due day — the seller's before the 14th, the buyer's from it
        assertThat(owed(SaleSplit.BY_DUE_DAY)).containsExactly(1_000, 0)
        assertThat(owed(SaleSplit.BY_DUE_DAY, term = 14)).containsExactly(0, 1_000)
        // 13 of June's 30 days are the seller's: 433.33 cents rounds down, the remainder is the buyer's
        assertThat(owed(SaleSplit.BY_DAYS)).containsExactly(433, 567)
        assertThat(owed(SaleSplit.TO_SELLER, term = 14)).containsExactly(1_000, 0)
    }

    @Test
    fun `PM-ORG-011 a charge follows the convention its run recorded, and a credit goes to the seller's part first`() {
        val june = LocalDate.parse("2026-06-01")
        val charge = row(3_000, "2026-06-01")
        whenever(runs.findById(charge.journalId)).thenReturn(
            Optional.of(ChargeRunRow(charge.journalId, entranceId, "2026-06", june, JsonbValue("""{"saleSplit":"BY_DAYS"}"""), "h", "l", "e", RUN_ISSUED)),
        )
        whenever(changes.changedOn(eq(entranceId), any())).thenReturn(listOf(transfer))
        whenever(postings.findByUnitIdAndAccount(unitId, Ledger.RECEIVABLE)).thenReturn(listOf(charge, row(-1_500, "2026-07-02", settles = "2026-06-01")))

        // the deployment now says TO_SELLER; the issued run still splits 14 days to 16
        val periods = service(SaleSplit.TO_SELLER).forUnit(unitId, LocalDate.parse("2026-07-31")).periods

        assertThat(periods.map { it.chargedMinor }).containsExactly(1_400, 1_600)
        assertThat(periods.map { it.settledMinor }).containsExactly(1_400, 100)
    }

    @Test
    fun `PM-ORG-011 a month that ended before the sale stays with the seller, whatever its term and whenever it is read`() {
        val sale = LocalDate.parse("2026-06-14")
        whenever(holdings.inForce(eq(entranceId), any(), eq(TitleRole.OWN))).thenAnswer { call ->
            HeldOn(listOf(held(if (call.getArgument<LocalDate>(1) < sale) seller else buyer)), emptyList())
        }
        whenever(changes.changedOn(eq(entranceId), any())).thenReturn(listOf(sale))
        whenever(postings.findByUnitIdAndAccount(unitId, Ledger.RECEIVABLE)).thenReturn(listOf(row(1_000, "2026-05-01")))

        // May's charge falls due 60 days on, in June after the sale
        for (on in listOf("2026-06-20", "2026-12-31")) {
            val periods = service(term = 60).forUnit(unitId, LocalDate.parse(on)).periods
            assertThat(periods.map { it.outstandingMinor }).containsExactly(1_000, 0)
        }
    }

    @Test
    fun `PM-ORG-011 a debit note follows the month of the charge it corrects, not its own date`() {
        val charge = row(1_000, "2026-05-01")
        val note = row(200, "2026-07-02")
        val line = UUID.randomUUID()
        val run = ChargeRunRow(charge.journalId, entranceId, "2026-05", charge.valueDate, JsonbValue("""{}"""), "h", "l", "e", RUN_ISSUED)
        whenever(runs.findById(charge.journalId)).thenReturn(Optional.of(run))
        whenever(notes.findAllById(listOf(note.journalId))).thenReturn(
            listOf(
                ChargeNoteRow(
                    note.journalId, entranceId, line, unitId, "DEBIT", 200, "EUR", note.valueDate, "r", JsonbValue("""{}"""), "h", "l", "e", "k", null,
                ),
            ),
        )
        whenever(lines.findById(line)).thenReturn(
            Optional.of(ChargeLineRow(line, entranceId, charge.journalId, unitId, "MAINTENANCE", "PER_UNIT", BigDecimal.ONE, 1_000, "EUR", "d")),
        )
        whenever(changes.changedOn(eq(entranceId), any())).thenReturn(listOf(transfer))
        whenever(postings.findByUnitIdAndAccount(unitId, Ledger.RECEIVABLE)).thenReturn(listOf(charge, note))

        val periods = service().forUnit(unitId, LocalDate.parse("2026-07-31")).periods

        assertThat(periods.map { it.chargedMinor }).containsExactly(1_200, 0)
    }
}
