package zues.app.money

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import zues.app.assembly.GaDecisions
import zues.law.Constant
import zues.law.DEFAULT_INTEREST_DAY_BASIS
import zues.law.DEFAULT_INTEREST_RATE_ANNUAL_PCT
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * When a debt falls due (PM-DEBT-002): the law's term, counted from the later of the charge's date and its decision's
 * announcement, through the one deadline utility (PM-SYS-004, PM-SYS-005) — and the interest that starts the day after
 * (PM-DEBT-006). The 2027-01-02 debt: plus 14 days is Saturday 2027-01-16, so it falls due Monday 2027-01-18.
 */
class PaymentTermTest {

    private val postings: PostingRepository = mock()
    private val lines: ChargeLineRepository = mock()
    private val decisions: GaDecisions = mock()
    private val entranceId = UUID.randomUUID()
    private val unitId = UUID.randomUUID()
    private val run = UUID.randomUUID()
    private val debtDate = LocalDate.parse("2027-01-02")

    private fun charge(amount: Long, on: LocalDate, journal: UUID = run) =
        PostingRow(UUID.randomUUID(), entranceId, journal, "RECEIVABLE", unitId, amount, "EUR", on)

    @Test
    fun `PM-SYS-005 a debt dated 2027-01-02 falls due Monday 2027-01-18, never Saturday 2027-01-16`() {
        assertThat(dueOn(debtDate, ::paymentTermOn)).isEqualTo(LocalDate.parse("2027-01-18"))
        assertThat(dueOn(LocalDate.parse("2027-01-04"), ::paymentTermOn)).isEqualTo(LocalDate.parse("2027-01-18"))   // a weekday stays
        assertThat(dueOn(null, ::paymentTermOn)).isNull()                                                             // not begun: no due day
    }

    @Test
    fun `PM-SYS-005 the arrears read has the 2027-01-02 debt CURRENT on Sunday 2027-01-17 and overdue one day on the 19th`() {
        whenever(postings.findByUnitIdAndAccount(unitId, "RECEIVABLE")).thenReturn(listOf(charge(5_000, debtDate)))
        val arrears = ArrearsService(postings)
        assertThat(arrears.forUnit(unitId, LocalDate.parse("2027-01-17")).buckets.first()).isEqualTo(AgeingBucket("CURRENT", 5_000))   // plusDays had it overdue
        assertThat(arrears.forUnit(unitId, LocalDate.parse("2027-01-19")).oldestDebt).isEqualTo(OldestDebt(LocalDate.parse("2027-01-18"), 1))
        assertThat(arrears.openDebts(unitId, LocalDate.parse("2027-01-19")).single().dueOn).isEqualTo(LocalDate.parse("2027-01-18"))
    }

    @Test
    fun `PM-SYS-004 interest is asked of the Sofia day - at 00h30 Sofia on 19 January, still the 18th in UTC, the first day of delay has begun`() {
        whenever(postings.findByUnitIdAndAccount(unitId, "RECEIVABLE")).thenReturn(listOf(charge(100_000, debtDate)))
        val sofiaNineteenth = Clock.fixed(Instant.parse("2027-01-18T22:30:00Z"), ZoneOffset.UTC)
        val read = DefaultInterestService(postings, sofiaNineteenth, ::paymentTermOn, table).forUnit(unitId, null)
        assertThat(read.on).isEqualTo(LocalDate.parse("2027-01-19"))
        assertThat(read.charges.single().segments.single().from).isEqualTo(LocalDate.parse("2027-01-19"))
    }

    // 36.5% over a 365-day basis: 1000.00 bears 1.00 a day — test figures, never the law's (TODO(legal): PM-DEBT-006).
    private val table = listOf(
        Constant(DEFAULT_INTEREST_RATE_ANNUAL_PCT, "36.5", "2025-01-01", "a test figure", false, rule = "PM-DEBT-006"),
        Constant(DEFAULT_INTEREST_DAY_BASIS, "365", "2025-01-01", "a test figure", false, rule = "PM-DEBT-006"),
    )

    @Test
    fun `PM-DEBT-006 interest on the 2027-01-02 debt starts on 2027-01-19, the day after the moved due day`() {
        whenever(postings.findByUnitIdAndAccount(unitId, "RECEIVABLE")).thenReturn(listOf(charge(100_000, debtDate)))
        val service = DefaultInterestService(postings, Clock.systemUTC(), ::paymentTermOn, table)
        val charge = service.forUnit(unitId, LocalDate.parse("2027-01-21")).charges.single()
        assertThat(charge.dueOn).isEqualTo(LocalDate.parse("2027-01-18"))
        assertThat(charge.segments).containsExactly(InterestSegment(LocalDate.parse("2027-01-19"), LocalDate.parse("2027-01-21"), 100_000, 300))
        assertThat(service.forUnit(unitId, LocalDate.parse("2027-01-18")).totalMinor).isEqualTo(0)   // none on the moved due day itself
    }

    @Test
    fun `PM-DEBT-006 a charge whose decision is not yet announced bears no interest`() {
        whenever(postings.findByUnitIdAndAccount(unitId, "RECEIVABLE")).thenReturn(listOf(charge(100_000, debtDate)))
        whenever(lines.decisionsOf(run)).thenReturn(listOf("GA-1"))
        val service = DefaultInterestService(postings, Clock.systemUTC(), ::paymentTermOn, table).also { it.starts = AnnouncedTermStarts(lines, decisions) }
        val read = service.forUnit(unitId, LocalDate.parse("2027-03-31"))
        assertThat(read.charges).isEmpty()
        assertThat(read.totalMinor).isEqualTo(0)
    }

    @Test
    fun `PM-DEBT-002 the term counts from the decision's announcement when it comes after the charge's date`() {
        whenever(lines.decisionsOf(run)).thenReturn(listOf("GA-1", "GA-2"))
        whenever(decisions.announcement(eq(entranceId), eq("GA-1"))).thenReturn(announcedOn("GA-1", LocalDate.parse("2026-12-01")))
        whenever(decisions.announcement(eq(entranceId), eq("GA-2"))).thenReturn(announcedOn("GA-2", LocalDate.parse("2027-01-08")))
        whenever(postings.findByUnitIdAndAccount(unitId, "RECEIVABLE")).thenReturn(listOf(charge(5_000, debtDate)))
        val arrears = ArrearsService(postings).also { it.starts = AnnouncedTermStarts(lines, decisions) }

        // the later announcement (08.01) + 14 days = Friday 22.01; the charge's own date would give 18.01
        assertThat(arrears.openDebts(unitId, LocalDate.parse("2027-02-01")).single().dueOn).isEqualTo(LocalDate.parse("2027-01-22"))
        assertThat(arrears.forUnit(unitId, LocalDate.parse("2027-01-21")).buckets.first().amountMinor).isEqualTo(5_000)   // not yet due
    }

    @Test
    fun `PM-DEBT-002 an announcement before the charge's date leaves the term on the charge's date, and a run citing no decision begins on its own date`() {
        val legacy = UUID.randomUUID()
        whenever(lines.decisionsOf(run)).thenReturn(listOf("GA-1"))
        whenever(lines.decisionsOf(legacy)).thenReturn(emptyList())
        whenever(decisions.announcement(any(), eq("GA-1"))).thenReturn(announcedOn("GA-1", LocalDate.parse("2026-12-01")))
        val starts = AnnouncedTermStarts(lines, decisions)
            .of(listOf(charge(5_000, debtDate), charge(1_000, LocalDate.parse("2026-11-01"), journal = legacy)))
        assertThat(starts).containsEntry(debtDate, DebtTerm(debtDate)).containsEntry(LocalDate.parse("2026-11-01"), DebtTerm(LocalDate.parse("2026-11-01")))
    }

    @Test
    fun `PM-DEBT-002 a charge whose decision has no recorded announcement has not fallen due`() {
        whenever(lines.decisionsOf(run)).thenReturn(listOf("GA-1"))
        whenever(decisions.announcement(any(), eq("GA-1"))).thenReturn(announcedOn("GA-1", null))   // a paper decision, no posting act
        whenever(postings.findByUnitIdAndAccount(unitId, "RECEIVABLE")).thenReturn(listOf(charge(5_000, debtDate)))
        val arrears = ArrearsService(postings).also { it.starts = AnnouncedTermStarts(lines, decisions) }

        val read = arrears.forUnit(unitId, LocalDate.parse("2027-06-01"))
        assertThat(read.buckets.first()).isEqualTo(AgeingBucket("CURRENT", 5_000))
        assertThat(read.oldestDebt).isNull()
        assertThat(arrears.openDebts(unitId, LocalDate.parse("2027-06-01")).single().dueOn).isNull()
    }

    /** The run cites GA-1, announced 2026-12-01 — before the 2027-01-02 debt, so its term begins on the debt's own date. */
    private fun citing(statedTerm: String?) {
        whenever(lines.decisionsOf(run)).thenReturn(listOf("GA-1"))
        whenever(decisions.announcement(any(), eq("GA-1")))
            .thenReturn(announcedOn("GA-1", LocalDate.parse("2026-12-01")).copy(statedTerm = statedTerm?.let(LocalDate::parse)))
        whenever(postings.findByUnitIdAndAccount(unitId, "RECEIVABLE")).thenReturn(listOf(charge(5_000, debtDate)))
    }

    private fun arrears() = ArrearsService(postings).also { it.starts = AnnouncedTermStarts(lines, decisions) }

    @Test
    fun `PM-DEBT-001 a charge whose decision states a term falls due on that day, not the law's 14 days, and the arrear names it`() {
        citing("2027-01-08")   // a Friday, ten days before the law's term would end (Monday 18.01)
        val arrears = arrears()
        assertThat(arrears.openDebts(unitId, LocalDate.parse("2027-01-11")).single())
            .isEqualTo(OpenDebt(debtDate, LocalDate.parse("2027-01-08"), 5_000))
        assertThat(arrears.forUnit(unitId, LocalDate.parse("2027-01-07")).buckets.first().amountMinor).isEqualTo(5_000)   // the day before: CURRENT
        val aged = arrears.forUnit(unitId, LocalDate.parse("2027-01-11"))
        assertThat(aged.oldestDebt).isEqualTo(OldestDebt(LocalDate.parse("2027-01-08"), 3, DueBy.STATED_TERM))
        assertThat(aged.buckets.single { it.band == "0-30" }.amountMinor).isEqualTo(5_000)
    }

    @Test
    fun `PM-DEBT-001 a stated term on a statutory holiday moves to the next working day - 3 March 2027 to Thursday the 4th`() {
        citing("2027-03-03")   // Ден на Освобождението, a Wednesday
        val arrears = arrears()
        assertThat(arrears.openDebts(unitId, LocalDate.parse("2027-03-05")).single().dueOn).isEqualTo(LocalDate.parse("2027-03-04"))
        assertThat(arrears.forUnit(unitId, LocalDate.parse("2027-03-04")).oldestDebt).isEqualTo(OldestDebt(LocalDate.parse("2027-03-04"), 0, DueBy.STATED_TERM))
        assertThat(dueOf(DebtTerm(debtDate, LocalDate.parse("2027-01-09")), ::paymentTermOn)).isEqualTo(Due(LocalDate.parse("2027-01-11"), DueBy.STATED_TERM))   // a Saturday, too
    }

    @Test
    fun `PM-DEBT-001 a decision stating no term leaves the law's term - PM-DEBT-002 14 days, the arrear naming PAYMENT_TERM_DAYS`() {
        citing(null)
        val arrears = arrears()
        assertThat(arrears.openDebts(unitId, LocalDate.parse("2027-01-19")).single())
            .isEqualTo(OpenDebt(debtDate, LocalDate.parse("2027-01-18"), 5_000))
        assertThat(arrears.forUnit(unitId, LocalDate.parse("2027-01-19")).oldestDebt).isEqualTo(OldestDebt(LocalDate.parse("2027-01-18"), 1, DueBy.PAYMENT_TERM_DAYS))
    }

    @Test
    fun `PM-DEBT-001 a term stated before the term begins sets no due day, and a decision stating none beside one that does keeps the later law's term`() {
        citing("2026-12-20")   // passed before the 2027-01-02 charge was raised
        assertThat(arrears().forUnit(unitId, LocalDate.parse("2027-01-19")).oldestDebt).isEqualTo(OldestDebt(LocalDate.parse("2027-01-18"), 1, DueBy.PAYMENT_TERM_DAYS))

        whenever(lines.decisionsOf(run)).thenReturn(listOf("GA-1", "GA-2"))
        whenever(decisions.announcement(any(), eq("GA-1")))
            .thenReturn(announcedOn("GA-1", LocalDate.parse("2026-12-01")).copy(statedTerm = LocalDate.parse("2027-01-08")))
        whenever(decisions.announcement(any(), eq("GA-2"))).thenReturn(announcedOn("GA-2", LocalDate.parse("2026-12-01")))
        assertThat(AnnouncedTermStarts(lines, decisions).of(listOf(charge(5_000, debtDate))))
            .containsEntry(debtDate, DebtTerm(debtDate, LocalDate.parse("2027-01-08"), unstated = true))
        assertThat(arrears().openDebts(unitId, LocalDate.parse("2027-01-19")).single())
            .isEqualTo(OpenDebt(debtDate, LocalDate.parse("2027-01-18"), 5_000))
        // a stated term later than the law's wins, and the law's term is then not the one named
        assertThat(dueOf(DebtTerm(debtDate, LocalDate.parse("2027-02-01"), unstated = true), ::paymentTermOn)).isEqualTo(Due(LocalDate.parse("2027-02-01"), DueBy.STATED_TERM))
    }

    @Test
    fun `PM-DEBT-001 default interest runs from the day after the stated term and its basis names the source`() {
        citing("2027-01-08")
        whenever(postings.findByUnitIdAndAccount(unitId, "RECEIVABLE")).thenReturn(listOf(charge(100_000, debtDate)))
        val read = DefaultInterestService(postings, Clock.systemUTC(), ::paymentTermOn, table).also { it.starts = AnnouncedTermStarts(lines, decisions) }
            .forUnit(unitId, LocalDate.parse("2027-01-11"))
        assertThat(read.charges.single().segments).containsExactly(InterestSegment(LocalDate.parse("2027-01-09"), LocalDate.parse("2027-01-11"), 100_000, 300))
        assertThat(read.basis).contains("\"dueBy\":\"STATED_TERM\"")
    }
}
