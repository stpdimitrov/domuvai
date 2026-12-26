package zues.app.money

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.jdbc.core.JdbcTemplate
import zues.app.assembly.GaDecisions
import zues.app.assembly.StandingAuthorisation
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * The board's urgent spend under a GA decision's standing authorisation (PM-VOTE-009), with the repositories mocked:
 * the cap unlocks the path with no spending mark, and an expired, not-yet-taken or over-cap authorisation is refused.
 * FundDecisionIT runs it through the real port; FundServiceTest has the mark and emergency paths.
 */
class FundStandingAuthorisationTest {

    private val aggregates: JdbcAggregateTemplate = mock()
    private val accounts: FundAccountRepository = mock()
    private val disbursements: FundDisbursementRepository = mock()
    private val postings: PostingRepository = mock()
    private val keyRows: FundRequestKeyRepository = mock()
    private val decisions: GaDecisions = mock()
    private val lateNight = Clock.fixed(Instant.parse("2026-09-28T21:30:00Z"), ZoneOffset.UTC)   // 00:30 on 29 September in Sofia
    private val service = FundService(aggregates, accounts, disbursements, postings, FundRequestKeys(keyRows, aggregates), decisions, mock<JdbcTemplate>(), lateNight, mock<FundHandoverBlock>())

    private val entranceId = UUID.randomUUID()
    private val chair = UUID.randomUUID()
    private val fund = FundAccountRow(UUID.randomUUID(), entranceId, "BG80BNBG96611020345678", "REPAIR_RENEWAL", "Иван Петров", "MANAGER", chair)
    private val sitting = "11111111-1111-1111-1111-111111111111"
    private val merge = "22222222-2222-2222-2222-222222222222"
    private val inserted = mutableListOf<FundDisbursementRow>()

    private fun authorised(cap: Long = 30_000, takenOn: String = "2026-09-01", validUntil: String? = null) {
        val mark = StandingAuthorisation(cap, validUntil?.let(LocalDate::parse), decisionId = sitting, takenOn = LocalDate.parse(takenOn))
        whenever(decisions.standingAuthorisation(eq(entranceId), any())).thenReturn(mark)
    }

    private fun earlier(amount: Long, cited: String, status: String = "COMMITTED", urgent: String? = "a burst riser") = FundDisbursementRow(
        UUID.randomUUID(), entranceId, fund.id, amount, "EUR", "WORKS", cited, null, null, chair, status, LocalDate.parse("2026-09-10"),
        urgentReason = urgent,
    )

    private fun urgent(amount: Long = 20_000, decision: String? = sitting, reason: String? = "a burst riser floods the stairwell", purpose: String = "WORKS") =
        service.commit(entranceId, UUID.randomUUID().toString(), CommitDisbursement(amount, purpose, chair, decision, null, null, reason))

    @BeforeEach
    fun fundWithMoney() {
        whenever(accounts.findByEntranceId(entranceId)).thenReturn(listOf(fund))
        whenever(disbursements.findByEntranceId(entranceId)).thenReturn(emptyList())
        whenever(decisions.spending(any(), any())).thenReturn(null)                                // no spending mark anywhere
        authorised()
        whenever(aggregates.insert(any<FundDisbursementRow>())).thenAnswer { (it.arguments[0] as FundDisbursementRow).also { row -> inserted += row } }
    }

    @Test
    fun `PM-VOTE-009 a standing authorisation with a cap unlocks the board's urgent spend without a spending mark`() {
        val signed = urgent(20_000)
        assertThat(signed.basisRule).isEqualTo("PM-VOTE-009")
        assertThat(signed.urgentReason).isEqualTo("a burst riser floods the stairwell")
        assertThat(inserted.single().decisionId).isEqualTo(sitting)
        assertThat(inserted.single().urgentReason).isEqualTo("a burst riser floods the stairwell")
        verify(decisions, never()).spending(any(), any())
    }

    @Test
    fun `PM-VOTE-009 without the board's reason the decision path is unchanged and a decision with no spending mark is refused`() {
        whenever(decisions.passed(any(), any())).thenReturn(true)
        assertThatThrownBy { urgent(reason = null) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-FUND-006")
        assertThatThrownBy { urgent(reason = "  ") }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-FUND-006")
        assertThat(inserted).isEmpty()
    }

    @Test
    fun `PM-VOTE-009 an urgent spend cites the decision, and a decision with no standing authorisation is refused`() {
        assertThatThrownBy { urgent(decision = null) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-FUND-007")
        whenever(decisions.standingAuthorisation(any(), any())).thenReturn(null)
        assertThatThrownBy { urgent() }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining(sitting).hasMessageContaining("PM-VOTE-009")
        assertThat(inserted).isEmpty()
    }

    @Test
    fun `PM-VOTE-009 an urgent spend with an emergency's justification as well is refused`() {
        assertThatThrownBy {
            service.commit(entranceId, "k", CommitDisbursement(100, "WORKS", chair, null, "a flood", null, "a flood"))
        }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-VOTE-009")
        assertThat(inserted).isEmpty()
    }

    @Test
    fun `PM-VOTE-009 an expired authorisation is refused on the Sofia date, though the clock's UTC day is its last`() {
        authorised(validUntil = "2026-09-28")                                                      // UTC is still the 28th; Sofia is on the 29th
        assertThatThrownBy { urgent() }.isInstanceOf(AuthorisationNotInForce::class.java).hasMessageContaining("2026-09-29").hasMessageContaining("PM-VOTE-009")
        authorised(validUntil = "2026-09-29")
        assertThat(urgent().basisRule).isEqualTo("PM-VOTE-009")
    }

    @Test
    fun `PM-VOTE-009 an authorisation whose decision is not yet taken on the day authorises nothing`() {
        authorised(takenOn = "2026-09-30")
        assertThatThrownBy { urgent() }.isInstanceOf(AuthorisationNotInForce::class.java)
        assertThat(inserted).isEmpty()
    }

    @Test
    fun `PM-VOTE-009 urgent spends sum up to the cap and no further, across both ids of one decision, a cancelled one excluded`() {
        whenever(disbursements.findByEntranceId(entranceId)).thenReturn(
            listOf(earlier(10_000, sitting), earlier(5_000, merge, urgent = null), earlier(9_000, sitting, status = "CANCELLED"), earlier(7_000, "another")),
        )
        whenever(decisions.standingAuthorisation(eq(entranceId), eq("another"))).thenReturn(null)
        assertThat(urgent(15_000).amountMinor).isEqualTo(15_000)                                   // 10 000 + 5 000 + 15 000 = the cap
        assertThatThrownBy { urgent(15_001) }.isInstanceOf(OverCeiling::class.java)
            .hasMessageContaining("30000").hasMessageContaining("15000").hasMessageContaining("PM-VOTE-009")
    }

    @Test
    fun `PM-VOTE-009 over the cap at once is refused and nothing is stored`() {
        assertThatThrownBy { urgent(30_001) }.isInstanceOf(OverCeiling::class.java)
        assertThat(inserted).isEmpty()
        verify(aggregates, never()).insert(any<FundRequestKeyRow>())
    }

    @Test
    fun `PM-VOTE-009 a repeat with its key returns the urgent spend, and the reason is part of the request the key names`() {
        val command = CommitDisbursement(20_000, "WORKS", chair, sitting, null, null, "a burst riser")
        val first = service.commit(entranceId, "k-1", command)
        val kept = argumentCaptor<FundRequestKeyRow>().also { verify(aggregates).insert(it.capture()) }.firstValue
        whenever(keyRows.findByEntranceIdAndIdempotencyKey(entranceId, "k-1")).thenReturn(kept)
        whenever(disbursements.findById(first.id)).thenReturn(Optional.of(inserted.single()))
        assertThat(service.commit(entranceId, "k-1", command).id).isEqualTo(first.id)
        assertThatThrownBy { service.commit(entranceId, "k-1", command.copy(urgentReason = "another reason")) }.isInstanceOf(IdempotencyKeyReused::class.java)
        assertThat(inserted).hasSize(1)
    }

    @Test
    fun `PM-VOTE-009 the standing authorisation is asked after for this entrance and the id as cited`() {
        urgent(decision = merge)
        verify(decisions).standingAuthorisation(entranceId, merge)
        verify(decisions, never()).standingAuthorisation(any(), eq("another"))
        verify(decisions, never()).passed(any(), anyOrNull())
    }
}
