package zues.app.money

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import zues.law.Constant
import zues.law.DEFAULT_INTEREST_DAY_BASIS
import zues.law.DEFAULT_INTEREST_RATE_ANNUAL_PCT
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * Default interest on a unit's arrears (PM-DEBT-006), the posting repository mocked. The rate, the day basis and the
 * term are test figures, never the law's: the law holds no rate yet (TODO(legal): PM-DEBT-006).
 */
class DefaultInterestTest {

    private val postings: PostingRepository = mock()
    private val unitId = UUID.randomUUID()
    private val utc = Clock.fixed(Instant.parse("2026-01-31T12:00:00Z"), ZoneOffset.UTC)

    // 36.5% over a 365-day basis: 1000.00 bears 1.00 a day, so the figures below can be counted by hand.
    private val table = listOf(
        Constant(DEFAULT_INTEREST_RATE_ANNUAL_PCT, "36.5", "2025-01-01", "a test figure", false, rule = "PM-DEBT-006"),
        Constant(DEFAULT_INTEREST_DAY_BASIS, "365", "2025-01-01", "a test figure", false, rule = "PM-DEBT-006"),
    )
    private fun service(clock: Clock = utc, table: List<Constant>? = this.table) = DefaultInterestService(postings, clock, { 14L }, table)

    private val charged = LocalDate.parse("2026-01-01")   // falls due 2026-01-15; the first day of delay is 2026-01-16
    private fun row(amount: Long, on: LocalDate, settles: LocalDate? = null) =
        PostingRow(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "RECEIVABLE", unitId, amount, "EUR", on, settlesValueDate = settles)
    private fun paid(amount: Long, on: String) = row(-amount, LocalDate.parse(on), settles = charged)

    @Test
    fun `PM-DEBT-006 a partial payment recalculates the interest from its value date`() {
        whenever(postings.findByUnitIdAndAccount(unitId, "RECEIVABLE")).thenReturn(
            listOf(row(100_000, charged), paid(40_000, "2026-01-26"), paid(10_000, "2026-02-05")),   // the last is after the day asked
        )
        val read = service().forUnit(unitId, LocalDate.parse("2026-01-31"))
        val charge = read.charges.single()
        assertThat(charge.dueOn).isEqualTo(LocalDate.parse("2026-01-15"))
        assertThat(charge.segments).containsExactly(
            InterestSegment(LocalDate.parse("2026-01-16"), LocalDate.parse("2026-01-25"), 100_000, 1_000),   // 10 days at 1.00
            InterestSegment(LocalDate.parse("2026-01-26"), LocalDate.parse("2026-01-31"), 60_000, 360),      // 6 days at 0.60, the payment's day included
        )
        assertThat(charge.unpaidMinor).isEqualTo(60_000)
        assertThat(read.totalMinor).isEqualTo(1_360)
        assertThat(read.basisHash).isEqualTo(BasisJson.hash(read.basis))
        assertThat(read.basis).contains("\"legalDate\":\"2026-01-31\"").contains("PM-DEBT-006")
        assertThat(read.engineVersion).isNotBlank()
        assertThat(read.lawVersion).isNotBlank()
    }

    @Test
    fun `PM-DEBT-006 a payment by the first day of delay lowers the base before any interest, and none accrues before the due date`() {
        whenever(postings.findByUnitIdAndAccount(unitId, "RECEIVABLE")).thenReturn(listOf(row(100_000, charged), paid(40_000, "2026-01-16")))
        assertThat(service().forUnit(unitId, LocalDate.parse("2026-01-31")).charges.single().segments)
            .containsExactly(InterestSegment(LocalDate.parse("2026-01-16"), LocalDate.parse("2026-01-31"), 60_000, 960))
        val beforeDue = service().forUnit(unitId, LocalDate.parse("2026-01-15"))
        assertThat(beforeDue.totalMinor).isEqualTo(0)
        assertThat(beforeDue.charges.single().segments).isEmpty()
    }

    @Test
    fun `PM-DEBT-006 while the law holds no rate the answer is awaiting value, never zero`() {
        // the law's own table holds no rate before 2026, and none for a half-year whose ECB reference is not held
        whenever(postings.findByUnitIdAndAccount(unitId, "RECEIVABLE")).thenReturn(listOf(row(100_000, LocalDate.parse("2025-11-01"))))
        assertThatThrownBy { service(table = null).forUnit(unitId, LocalDate.parse("2025-12-31")) }
            .isInstanceOf(DefaultInterestAwaitingValue::class.java).hasMessageContaining("PM-DEBT-006")
        // a 2025 charge asked of in 2026 still covers days of 2025 without a rate: no figure either
        assertThatThrownBy { service(table = null).forUnit(unitId, LocalDate.parse("2026-01-31")) }
            .isInstanceOf(DefaultInterestAwaitingValue::class.java)
        // nothing overdue still answers no figure: a zero never stands in for the missing rate
        whenever(postings.findByUnitIdAndAccount(unitId, "RECEIVABLE")).thenReturn(emptyList())
        assertThatThrownBy { service(table = null).forUnit(unitId, LocalDate.parse("2025-12-31")) }
            .isInstanceOf(DefaultInterestAwaitingValue::class.java)
        assertThatThrownBy { service(table = null).forUnit(unitId, LocalDate.parse("2027-07-01")) }
            .isInstanceOf(DefaultInterestAwaitingValue::class.java)
        // a rate that comes into force mid-delay leaves the days before it without one: no figure either
        val late = table.map { if (it.code == DEFAULT_INTEREST_RATE_ANNUAL_PCT) it.copy(inForceFrom = "2026-01-20") else it }
        whenever(postings.findByUnitIdAndAccount(unitId, "RECEIVABLE")).thenReturn(listOf(row(100_000, charged)))
        assertThatThrownBy { service(table = late).forUnit(unitId, LocalDate.parse("2026-01-31")) }
            .isInstanceOf(DefaultInterestAwaitingValue::class.java)
    }

    @Test
    fun `PM-DEBT-006 from 2026-01-01 the law's rate is the half-year's ECB reference plus 8 points, 1 in 360 a day`() {
        whenever(postings.findByUnitIdAndAccount(unitId, "RECEIVABLE")).thenReturn(listOf(row(100_000, charged)))
        // 16 days, 16.01–31.01, at 10.15% / 360: 451.11… → 451
        assertThat(service(table = null).forUnit(unitId, LocalDate.parse("2026-01-31")).totalMinor).isEqualTo(451)
        // through 01.07: 166 days at 10.15% (4680.27…) and 01.07 at 10.40% (28.88…), rounded once per segment → 4709
        assertThat(service(table = null).forUnit(unitId, LocalDate.parse("2026-07-01")).totalMinor).isEqualTo(4_709)
    }

    @Test
    fun `PM-DEBT-006 no day asked is the Sofia day, not the UTC one`() {
        whenever(postings.findByUnitIdAndAccount(unitId, "RECEIVABLE")).thenReturn(listOf(row(100_000, charged), paid(40_000, "2026-01-26")))
        // 22:30 UTC on 31 January is already 1 February in Sofia: one more day at 0.60
        val lateEvening = Clock.fixed(Instant.parse("2026-01-31T22:30:00Z"), ZoneOffset.UTC)
        val read = service(clock = lateEvening).forUnit(unitId, null)
        assertThat(read.on).isEqualTo(LocalDate.parse("2026-02-01"))
        assertThat(read.totalMinor).isEqualTo(1_420)
    }
}
