package zues.app.money

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import zues.app.identity_org.EndedKeeping
import zues.app.identity_org.EndedMandates
import zues.app.policy.Role
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import zues.app.assembly.GaDecisions
import zues.app.assembly.SpendingMark
import zues.app.assembly.SpendingPurpose
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * The repair fund's disbursements and balance with the repositories mocked — no Spring, no database.
 * Proves the purpose, the signatory and the decision-or-emergency gate (PM-FUND-006…008), and that the
 * fund shows its balance and what is available net of committed disbursements (PM-FUND-009) — and that a
 * disbursement is paid out, or cancelled, once, by the fund account's holder (PM-FUND-007).
 * FundPersistenceIT tries each of the table's own checks against a violation.
 */
class FundServiceTest {

    private val aggregates: JdbcAggregateTemplate = mock()
    private val accounts: FundAccountRepository = mock()
    private val disbursements: FundDisbursementRepository = mock()
    private val postings: PostingRepository = mock()
    private val jdbc: JdbcTemplate = mock()
    private val keyRows: FundRequestKeyRepository = mock()
    private val lateNight = Clock.fixed(Instant.parse("2026-09-28T21:30:00Z"), ZoneOffset.UTC)   // 00:30 on 29 September in Sofia
    private val decisions: GaDecisions = mock()
    private val ended: EndedMandates = mock()
    private val statements: FundHandoverRepository = mock()
    private val signatures: HandoverSignatureRepository = mock()
    private val service = FundService(
        aggregates, accounts, disbursements, postings, FundRequestKeys(keyRows, aggregates), decisions, jdbc, lateNight,
        FundHandoverBlock(ended, statements, signatures, mock(), LocalDate.parse("2026-09-01")),
    )

    private val entranceId = UUID.randomUUID()
    private val chair = UUID.randomUUID()
    private val operating = FundAccountRow(UUID.randomUUID(), entranceId, "BG18RZBB91550123456789", "OPERATING", "Иван Петров", "MANAGER", chair)
    private val fund = FundAccountRow(UUID.randomUUID(), entranceId, "BG80BNBG96611020345678", "REPAIR_RENEWAL", "Иван Петров", "MANAGER", chair)
    private val inserted = mutableListOf<FundDisbursementRow>()
    private val updated = mutableListOf<FundDisbursementRow>()
    private val journal = mutableListOf<PostingRow>()
    private val lock = "SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?, 0))"

    private fun disbursement(amount: Long, status: String = "COMMITTED", on: String = "2026-09-01") = FundDisbursementRow(
        UUID.randomUUID(), entranceId, fund.id, amount, "EUR", "WORKS", "GA-2026-7", null, null, chair, status, LocalDate.parse(on),
    )

    private fun income(amount: Long) =
        PostingRow(UUID.randomUUID(), entranceId, UUID.randomUUID(), "BANK:REPAIR_RENEWAL", null, amount, "EUR", LocalDate.parse("2026-09-01"))

    private fun holding(inAccount: Long, rows: List<FundDisbursementRow> = emptyList(), out: List<PostingRow> = emptyList()) {
        whenever(postings.findByEntranceIdAndAccount(entranceId, "BANK:REPAIR_RENEWAL")).thenReturn(listOf(income(inAccount)) + out)
        whenever(disbursements.findByEntranceId(entranceId)).thenReturn(rows)
    }

    /** A disbursement already on record, found by its id. */
    private fun signedOff(amount: Long = 20_000, status: String = "COMMITTED") =
        disbursement(amount, status).also { whenever(disbursements.findById(it.id)).thenReturn(Optional.of(it)) }

    private fun newKey() = UUID.randomUUID().toString()

    private fun pay(row: FundDisbursementRow, on: String = "2026-09-29", by: UUID? = chair, key: String = newKey()) =
        service.pay(entranceId, row.id, key, PayDisbursement(LocalDate.parse(on), by), aKeeper)

    private fun cancel(row: FundDisbursementRow, reason: String = "the GA revoked decision GA-2026-7", by: UUID? = chair, key: String = newKey()) =
        service.cancel(entranceId, row.id, key, CancelDisbursement(by, reason))

    private fun commit(
        amount: Long = 20_000, purpose: String = "WORKS", by: UUID? = chair,
        decision: String? = "GA-2026-7", emergency: String? = null, measure: String? = null, key: String = newKey(),
    ) = service.commit(entranceId, key, CommitDisbursement(amount, purpose, by, decision, emergency, measure))

    /** The decision GA-2026-7 lets the fund be spent on [purpose], up to [ceiling] where one was voted. */
    private fun marked(purpose: SpendingPurpose, ceiling: Long? = null) {
        whenever(decisions.spending(any(), any())).thenReturn(SpendingMark(purpose, ceiling))
    }

    @BeforeEach
    fun fundWithMoney() {
        whenever(accounts.findByEntranceId(entranceId)).thenReturn(listOf(operating, fund))     // the operating account comes first
        holding(inAccount = 50_000)
        whenever(decisions.passed(any(), any())).thenReturn(true)
        marked(SpendingPurpose.WORKS)
        whenever(aggregates.insert(any<FundDisbursementRow>())).thenAnswer { (it.arguments[0] as FundDisbursementRow).also { row -> inserted += row } }
        whenever(aggregates.update(any<FundDisbursementRow>())).thenAnswer { (it.arguments[0] as FundDisbursementRow).also { row -> updated += row } }
        whenever(aggregates.insert(any<PostingRow>())).thenAnswer { (it.arguments[0] as PostingRow).also { row -> journal += row } }
    }

    @Test
    fun `PM-FUND-006 a disbursement names a lawful purpose, and a passport measure names the measure`() {
        assertThat(commit(purpose = "WORKS").purpose).isEqualTo("WORKS")
        assertThat(inserted.last().fundAccountId).isEqualTo(fund.id)                            // the repair fund's account, not the operating one
        marked(SpendingPurpose.GA_PURPOSE)
        assertThat(commit(purpose = "GA_PURPOSE").purpose).isEqualTo("GA_PURPOSE")
        marked(SpendingPurpose.PASSPORT_MEASURE)
        assertThat(commit(purpose = "PASSPORT_MEASURE", measure = "ТП-2024 т. 3.2").passportMeasure).isEqualTo("ТП-2024 т. 3.2")
        assertThatThrownBy { commit(purpose = "PASSPORT_MEASURE") }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { commit(purpose = "PASSPORT_MEASURE", measure = "  ") }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { commit(purpose = "NEW_YEAR_PARTY") }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `PM-FUND-007 only the party holding the fund's account signs off, and on a GA decision`() {
        val signed = commit()
        assertThat(signed.decisionId).isEqualTo("GA-2026-7")
        assertThat(signed.authorisedBy).isEqualTo(chair)
        assertThat(signed.status).isEqualTo("COMMITTED")
        assertThat(signed.committedOn).isEqualTo(LocalDate.parse("2026-09-29"))             // the Sofia day, not the UTC one
        assertThatThrownBy { commit(by = UUID.randomUUID()) }.isInstanceOf(NotTheHolder::class.java)
        assertThatThrownBy { commit(decision = null) }.isInstanceOf(IllegalArgumentException::class.java)   // no decision, no emergency
        whenever(accounts.findByEntranceId(entranceId)).thenReturn(listOf(fund.copy(holderParty = null)))
        assertThatThrownBy { commit() }.isInstanceOf(FundUnsignable::class.java)                          // nobody registered can sign
    }

    @Test
    fun `PM-FUND-007 a decision that is no passed one of this entrance is refused by name, and nothing is stored or kept`() {
        whenever(decisions.passed(entranceId, "GA-2026-7")).thenReturn(false)
        assertThatThrownBy { commit() }.isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("GA-2026-7").hasMessageContaining("PM-FUND-007")
        assertThat(inserted).isEmpty()
        verify(aggregates, never()).insert(any<FundRequestKeyRow>())
    }

    @Test
    fun `PM-FUND-007 the decision is asked after for this entrance and the id as cited`() {
        commit(decision = "6b1f0c1e-a1d2-4a57-9d6e-0c7a1f6e2b11")
        verify(decisions).passed(entranceId, "6b1f0c1e-a1d2-4a57-9d6e-0c7a1f6e2b11")
    }

    @Test
    fun `PM-FUND-007 a decision is checked after the signatory, so a stranger is refused as a stranger`() {
        whenever(decisions.passed(entranceId, "GA-2026-7")).thenReturn(false)
        assertThatThrownBy { commit(by = UUID.randomUUID()) }.isInstanceOf(NotTheHolder::class.java)
        verifyNoInteractions(decisions)
    }

    @Test
    fun `PM-FUND-007 a repeat with its key returns the first disbursement without asking again`() {
        remembering()
        val first = commit(key = "k-1")
        whenever(decisions.passed(entranceId, "GA-2026-7")).thenReturn(false)                   // it has since fallen
        assertThat(commit(key = "k-1")).isEqualTo(first)
        verify(decisions, times(1)).passed(entranceId, "GA-2026-7")
    }

    @Test
    fun `PM-FUND-006 a passport measure still rests on a decision that passed`() {
        whenever(decisions.passed(entranceId, "GA-2026-7")).thenReturn(false)
        assertThatThrownBy { commit(purpose = "PASSPORT_MEASURE", measure = "ТП-2024 т. 3.2") }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-FUND-007")
        assertThat(inserted).isEmpty()
    }

    @Test
    fun `PM-FUND-006 a decision that carries no spending mark lets nothing be spent, and nothing is stored or kept`() {
        whenever(decisions.spending(entranceId, "GA-2026-7")).thenReturn(null)
        assertThatThrownBy { commit() }.isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("GA-2026-7").hasMessageContaining("PM-FUND-006")
        assertThat(inserted).isEmpty()
        verify(aggregates, never()).insert(any<FundRequestKeyRow>())
    }

    @Test
    fun `PM-FUND-006 a disbursement spends on the purpose its decision names, never another`() {
        for (voted in SpendingPurpose.entries) {
            marked(voted)
            for (asked in DisbursementPurpose.entries.filter { it.name != voted.name }) {
                assertThatThrownBy { commit(purpose = asked.name, measure = "ТП-2024 т. 3.2") }.isInstanceOf(IllegalArgumentException::class.java)
                    .hasMessageContaining(voted.name).hasMessageContaining(asked.name).hasMessageContaining("PM-FUND-006")
            }
            assertThat(commit(purpose = voted.name, measure = "ТП-2024 т. 3.2").purpose).isEqualTo(voted.name)
        }
        assertThat(inserted).hasSize(SpendingPurpose.entries.size)
    }

    @Test
    fun `PM-FUND-006 with no ceiling voted only the mark and its purpose are checked, whatever the decision has spent`() {
        holding(inAccount = 50_000, rows = listOf(disbursement(9_000_000), disbursement(9_000_000, "PAID")))
        assertThat(commit(amount = 9_000_000).status).isEqualTo("COMMITTED")
    }

    @Test
    fun `PM-FUND-007 one decision behind several disbursements spends, committed and paid together, up to its ceiling and no further`() {
        marked(SpendingPurpose.WORKS, ceiling = 50_000)
        val other = disbursement(40_000).copy(decisionId = "GA-2026-8")                           // another decision's, not counted
        holding(inAccount = 50_000, rows = listOf(disbursement(20_000), disbursement(15_000, "PAID"), disbursement(30_000, "CANCELLED"), other))
        assertThatThrownBy { commit(amount = 15_001) }.isInstanceOf(OverCeiling::class.java)
            .hasMessageContaining("GA-2026-7").hasMessageContaining("50000").hasMessageContaining("35000").hasMessageContaining("PM-FUND-006")
        assertThat(inserted).isEmpty()
        verify(aggregates, never()).insert(any<FundRequestKeyRow>())
        assertThat(commit(amount = 15_000).amountMinor).isEqualTo(15_000)                          // exactly the ceiling
    }

    @Test
    fun `PM-FUND-007 a split across a sitting decision's id and its absentee merge's is summed as one decision and refused past its ceiling`() {
        val sitting = "6b1f0c1e-a1d2-4a57-9d6e-0c7a1f6e2b11"
        val merge = "0d4c2a7e-5b3f-4e61-8a90-3f2b1c6d7e88"
        for (id in listOf(sitting, merge)) whenever(decisions.spending(entranceId, id)).thenReturn(SpendingMark(SpendingPurpose.WORKS, 50_000, sitting))
        whenever(decisions.spending(entranceId, "GA-2026-8")).thenReturn(SpendingMark(SpendingPurpose.WORKS, 50_000, "GA-2026-8"))
        val other = disbursement(40_000).copy(decisionId = "GA-2026-8")                           // another decision's, not counted
        holding(inAccount = 90_000, rows = listOf(disbursement(30_000).copy(decisionId = merge), other))
        assertThatThrownBy { commit(amount = 20_001, decision = sitting) }.isInstanceOf(OverCeiling::class.java)
            .hasMessageContaining("30000").hasMessageContaining("PM-FUND-006")
        assertThat(commit(amount = 20_000, decision = sitting).decisionId).isEqualTo(sitting)      // each keeps the id it cited
        holding(inAccount = 90_000, rows = listOf(disbursement(30_000).copy(decisionId = sitting), other))
        assertThatThrownBy { commit(amount = 20_001, decision = merge) }.isInstanceOf(OverCeiling::class.java)
        assertThat(commit(amount = 20_000, decision = merge).decisionId).isEqualTo(merge)
    }

    @Test
    fun `PM-FUND-007 the ceiling is read under the entrance's lock, so two sign-offs cannot both pass it`() {
        marked(SpendingPurpose.WORKS, ceiling = 50_000)
        commit()
        inOrder(jdbc, disbursements) {
            verify(jdbc).queryForObject(lock, Int::class.java, "fund:$entranceId")
            verify(disbursements).findByEntranceId(entranceId)
        }
    }

    @Test
    fun `PM-FUND-008 an emergency is signed off without asking after a decision`() {
        commit(decision = null, emergency = "a burst riser floods the stairwell")
        verifyNoInteractions(decisions)
    }

    @Test
    fun `PM-FUND-008 an emergency repair needs no decision, but its justification and the available balance to cover it`() {
        holding(inAccount = 50_000, rows = listOf(disbursement(20_000)))                        // 30 000 available
        val urgent = commit(amount = 30_000, decision = null, emergency = "a burst riser floods the stairwell")
        assertThat(urgent.emergencyJustification).isEqualTo("a burst riser floods the stairwell")
        assertThat(urgent.decisionId).isNull()
        assertThatThrownBy { commit(amount = 30_001, decision = null, emergency = "the roof leaks") }.isInstanceOf(FundShortfall::class.java)
        assertThatThrownBy { commit(emergency = "both at once") }.isInstanceOf(IllegalArgumentException::class.java)
        for (purpose in listOf("GA_PURPOSE", "PASSPORT_MEASURE")) {                             // an emergency is repair works only
            assertThatThrownBy { commit(amount = 100, purpose = purpose, decision = null, emergency = "urgent", measure = "ТП-2024 т. 3.2") }
                .isInstanceOf(IllegalArgumentException::class.java)
        }
    }

    @Test
    fun `PM-FUND-008 the entrance is locked before the available balance is read, so two emergencies cannot both pass`() {
        commit(amount = 30_000, decision = null, emergency = "a burst riser floods the stairwell")
        inOrder(jdbc, postings) {
            verify(jdbc).queryForObject(lock, Int::class.java, "fund:$entranceId")
            verify(postings).findByEntranceIdAndAccount(entranceId, "BANK:REPAIR_RENEWAL")
        }
    }

    @Test
    fun `PM-FUND-009 a payout lowers the balance and what is committed alike, so what is available does not move`() {
        val works = signedOff(20_000)
        holding(inAccount = 50_000, rows = listOf(works))
        assertThat(service.view(entranceId).availableMinor).isEqualTo(30_000)
        val paid = pay(works, on = "2026-09-15")
        assertThat(paid.status).isEqualTo("PAID")
        assertThat(updated.single()).isEqualTo(works.copy(status = "PAID", paidOn = LocalDate.parse("2026-09-15"), paidBy = chair))
        assertThat(journal.map { it.journalId to it.valueDate }.toSet()).containsExactly(works.id to LocalDate.parse("2026-09-15"))
        holding(inAccount = 50_000, rows = updated.toList(), out = journal.filter { it.account == "BANK:REPAIR_RENEWAL" })
        val after = service.view(entranceId)
        assertThat(after.balanceMinor).isEqualTo(30_000)
        assertThat(after.committedMinor).isEqualTo(0)
        assertThat(after.availableMinor).isEqualTo(30_000)
    }

    @Test
    fun `PM-FUND-007 only a signed-off disbursement is paid out, once, by the fund account's holder, on the bank's date`() {
        val works = signedOff(20_000)
        assertThatThrownBy { pay(works, by = UUID.randomUUID()) }.isInstanceOf(NotTheHolder::class.java)   // not the holder
        assertThatThrownBy { pay(works, on = "2026-09-30") }.isInstanceOf(IllegalArgumentException::class.java)         // after today
        assertThatThrownBy { pay(works, on = "2026-08-31") }.isInstanceOf(IllegalArgumentException::class.java)         // before the sign-off
        assertThat(journal).isEmpty()                                                                                // a refused payout posts nothing
        assertThat(pay(works, on = "2026-09-01").amountMinor).isEqualTo(20_000)                // the sign-off day itself
        assertThat(pay(signedOff(1_000), on = "2026-09-29").paidOn).isEqualTo(LocalDate.parse("2026-09-29"))   // today in Sofia, still the 28th in UTC
        for (closed in listOf(signedOff(status = "PAID"), signedOff(status = "CANCELLED"))) {
            assertThatThrownBy { pay(closed) }.isInstanceOf(DisbursementClosed::class.java)
        }
        val elsewhere = disbursement(1_000).copy(entranceId = UUID.randomUUID())
        whenever(disbursements.findById(elsewhere.id)).thenReturn(Optional.of(elsewhere))
        assertThatThrownBy { pay(elsewhere) }.isInstanceOf(NoSuchElementException::class.java)                     // another entrance's
        assertThatThrownBy { pay(disbursement(1_000)) }.isInstanceOf(NoSuchElementException::class.java)           // none on record
        assertThat(journal).hasSize(4)
    }

    @Test
    fun `PM-FUND-009 a cancelled disbursement is no longer committed, so what is available rises`() {
        val works = signedOff(20_000)
        val cancelled = cancel(works)
        assertThat(cancelled.status).isEqualTo("CANCELLED")
        assertThat(updated.single()).isEqualTo(
            works.copy(status = "CANCELLED", cancelledOn = LocalDate.parse("2026-09-29"), cancelledBy = chair, cancelReason = "the GA revoked decision GA-2026-7"),
        )                                                                                          // stamped with the Sofia day
        assertThat(journal).isEmpty()                                                              // no money moved
        holding(inAccount = 50_000, rows = updated.toList())
        assertThat(service.view(entranceId).availableMinor).isEqualTo(50_000)
    }

    @Test
    fun `PM-FUND-007 with sign-in off nobody acts by name, so the record names the holder — the only party who could have`() {
        assertThat(commit(by = null).authorisedBy).isEqualTo(chair)
        assertThat(pay(signedOff(20_000), by = null).paidBy).isEqualTo(chair)
        assertThat(cancel(signedOff(20_000), by = null).cancelledBy).isEqualTo(chair)
        whenever(accounts.findByEntranceId(entranceId)).thenReturn(listOf(fund.copy(holderParty = null)))
        assertThatThrownBy { commit(by = null) }.isInstanceOf(FundUnsignable::class.java)                  // no holder, nobody to name
    }

    @Test
    fun `PM-FUND-007 only the fund account's holder cancels, with a reason, and never a closed disbursement`() {
        val works = signedOff(20_000)
        assertThatThrownBy { cancel(works, by = UUID.randomUUID()) }.isInstanceOf(NotTheHolder::class.java)
        assertThatThrownBy { cancel(works, reason = "  ") }.isInstanceOf(IllegalArgumentException::class.java)
        for (closed in listOf(signedOff(status = "PAID"), signedOff(status = "CANCELLED"))) {
            assertThatThrownBy { cancel(closed) }.isInstanceOf(DisbursementClosed::class.java)
        }
        val elsewhere = disbursement(1_000).copy(entranceId = UUID.randomUUID())
        whenever(disbursements.findById(elsewhere.id)).thenReturn(Optional.of(elsewhere))
        assertThatThrownBy { cancel(elsewhere) }.isInstanceOf(NoSuchElementException::class.java)                  // another entrance's
        assertThatThrownBy { cancel(disbursement(1_000)) }.isInstanceOf(NoSuchElementException::class.java)        // none on record
        whenever(accounts.findByEntranceId(entranceId)).thenReturn(listOf(fund.copy(holderParty = null)))
        assertThatThrownBy { cancel(works) }.isInstanceOf(FundUnsignable::class.java)
        assertThatThrownBy { pay(works) }.isInstanceOf(FundUnsignable::class.java)
        assertThat(updated).isEmpty()
    }

    @Test
    fun `PM-FUND-007 the entrance is locked before a disbursement is read, so two payouts cannot close it twice`() {
        val first = signedOff()
        val second = signedOff()
        pay(first)
        cancel(second)
        inOrder(jdbc, disbursements) {
            verify(jdbc).queryForObject(lock, Int::class.java, "fund:$entranceId")
            verify(disbursements).findById(first.id)
            verify(jdbc).queryForObject(lock, Int::class.java, "fund:$entranceId")
            verify(disbursements).findById(second.id)
        }
    }

    @Test
    fun `PM-FUND-009 the fund shows its balance and, net of committed disbursements, what is available`() {
        holding(
            inAccount = 50_000,
            rows = listOf(disbursement(5_000, on = "2026-09-20"), disbursement(20_000), disbursement(7_000, status = "PAID", on = "2026-09-10")),
        )
        val view = service.view(entranceId)
        assertThat(view.iban).isEqualTo(fund.iban)                                              // the repair fund's account, not the operating one
        assertThat(view.balanceMinor).isEqualTo(50_000)
        assertThat(view.committedMinor).isEqualTo(25_000)                                     // a paid one is no longer committed
        assertThat(view.availableMinor).isEqualTo(25_000)
        assertThat(view.disbursements.map { it.committedOn.toString() }).containsExactly("2026-09-01", "2026-09-10", "2026-09-20")
    }

    @Test
    fun `PM-FUND-009 a payout may take the recorded balance below zero, since the bank is the truth`() {
        val works = signedOff(20_000)
        holding(inAccount = 10_000, rows = listOf(works))                                      // receipts not yet all recorded
        assertThat(pay(works).status).isEqualTo("PAID")
        holding(inAccount = 10_000, rows = updated.toList(), out = journal.filter { it.account == "BANK:REPAIR_RENEWAL" })
        assertThat(service.view(entranceId).balanceMinor).isEqualTo(-10_000)                  // shown, not hidden
    }

    @Test
    fun `PM-FUND-009 the fund is read from one snapshot, so a payout cannot fall between the balance and what is committed`() {
        // Two statements at READ COMMITTED paired the old balance with the new committed, overstating what is available
        // (seen by the S-G1-02c review against Postgres: 28 of 42 reads during 150 payouts).
        val view = FundService::class.java.getMethod("view", UUID::class.java).getAnnotation(Transactional::class.java)
        assertThat(view.isolation).isEqualTo(Isolation.REPEATABLE_READ)
        assertThat(view.readOnly).isTrue()
    }

    @Test
    fun `a disbursement is for a positive amount, and a blank reference counts as none`() {
        assertThatThrownBy { commit(amount = 0) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThat(commit(amount = 1_000, decision = "  ", emergency = "a burst riser floods the stairwell").decisionId).isNull()
        val decided = commit(emergency = " ", measure = " ")
        assertThat(decided.decisionId).isEqualTo("GA-2026-7")
        assertThat(decided.emergencyJustification).isNull()
        assertThat(decided.passportMeasure).isNull()
        assertThatThrownBy { commit(decision = " ", emergency = "\t") }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `a decided disbursement is not capped by the available balance, so available can go below zero`() {
        holding(inAccount = 10_000)
        commit(amount = 40_000)
        whenever(disbursements.findByEntranceId(entranceId)).thenReturn(inserted.toList())
        assertThat(service.view(entranceId).availableMinor).isEqualTo(-30_000)
    }

    @Test
    fun `an entrance without a repair fund account is not found, even with an operating account`() {
        assertThatThrownBy { service.view(UUID.randomUUID()) }.isInstanceOf(NoSuchElementException::class.java)
        whenever(accounts.findByEntranceId(entranceId)).thenReturn(listOf(operating))
        assertThatThrownBy { service.view(entranceId) }.isInstanceOf(NoSuchElementException::class.java)
    }

    // DEVBRIEF §8 — every write takes an Idempotency-Key (#58).

    /** What is written is found again, as in the tables: a kept key, and the disbursement it names. */
    private fun remembering() {
        whenever(aggregates.insert(any<FundRequestKeyRow>())).thenAnswer {
            (it.arguments[0] as FundRequestKeyRow).also { row -> whenever(keyRows.findByEntranceIdAndIdempotencyKey(row.entranceId, row.idempotencyKey)).thenReturn(row) }
        }
        whenever(aggregates.insert(any<FundDisbursementRow>())).thenAnswer {
            (it.arguments[0] as FundDisbursementRow).also { row -> inserted += row; whenever(disbursements.findById(row.id)).thenReturn(Optional.of(row)) }
        }
        whenever(aggregates.update(any<FundDisbursementRow>())).thenAnswer {
            (it.arguments[0] as FundDisbursementRow).also { row -> updated += row; whenever(disbursements.findById(row.id)).thenReturn(Optional.of(row)) }
        }
    }

    @Test
    fun `a sign-off repeated with its key returns the disbursement first signed off, and signs off no second one`() {
        remembering()
        val first = commit(key = "k-1")
        assertThat(commit(key = "k-1")).isEqualTo(first)
        assertThat(inserted).hasSize(1)
        assertThat(commit(key = "k-2").id).isNotEqualTo(first.id)                               // another key is another disbursement
        assertThat(inserted).hasSize(2)
    }

    @Test
    fun `a payout or a cancellation repeated with its key returns the closed disbursement, not a refusal, and posts nothing twice`() {
        remembering()
        val works = signedOff()
        val paid = pay(works, key = "k-pay")
        assertThat(pay(works, key = "k-pay")).isEqualTo(paid)
        assertThat(paid.status).isEqualTo("PAID")
        assertThat(journal).hasSize(2)                                                          // one payout journal, two legs
        assertThat(updated).hasSize(1)
        assertThatThrownBy { pay(works, key = "k-other") }.isInstanceOf(DisbursementClosed::class.java)   // a new request is still refused

        val roof = signedOff()
        val cancelled = cancel(roof, key = "k-cancel")
        assertThat(cancel(roof, key = "k-cancel")).isEqualTo(cancelled)
        assertThat(cancelled.status).isEqualTo("CANCELLED")
        assertThat(updated).hasSize(2)
    }

    @Test
    fun `a key reused for a different request, disbursement or operation is refused, and a blank key is no key`() {
        remembering()
        commit(key = "k-1")
        assertThatThrownBy { commit(amount = 20_001, key = "k-1") }.isInstanceOf(IdempotencyKeyReused::class.java)
        val works = signedOff()
        val other = signedOff()
        assertThatThrownBy { pay(works, key = "k-1") }.isInstanceOf(IdempotencyKeyReused::class.java)        // a sign-off's key
        pay(works, key = "k-pay")
        assertThatThrownBy { pay(works, on = "2026-09-28", key = "k-pay") }.isInstanceOf(IdempotencyKeyReused::class.java)
        assertThatThrownBy { pay(other, key = "k-pay") }.isInstanceOf(IdempotencyKeyReused::class.java)
        assertThatThrownBy { cancel(other, key = "k-pay") }.isInstanceOf(IdempotencyKeyReused::class.java)
        assertThat(inserted).hasSize(1)
        assertThat(updated).hasSize(1)
        // Text is compared as text: a missing reference is not the word "null", and one field's text cannot pass for two.
        commit(decision = null, emergency = "roof leak", key = "k-text")
        assertThatThrownBy { commit(decision = "null", emergency = "roof leak", key = "k-text") }.isInstanceOf(IdempotencyKeyReused::class.java)
        commit(decision = "X, emergencyJustification=Y", key = "k-split")
        assertThatThrownBy { commit(decision = "X", emergency = "Y, emergencyJustification=null", key = "k-split") }
            .isInstanceOf(IdempotencyKeyReused::class.java)
        assertThat(inserted).hasSize(3)
        // A key taken by a request racing this one is refused like any reused key.
        whenever(aggregates.insert(any<FundRequestKeyRow>())).thenThrow(org.springframework.dao.DuplicateKeyException("uq"))
        assertThatThrownBy { commit(key = "k-race") }.isInstanceOf(IdempotencyKeyReused::class.java)
        assertThatThrownBy { commit(key = " ") }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { pay(other, key = "") }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { cancel(other, key = "\t") }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `PM-SYS-014 a key reused on a fund write is refused through the kernel decision, and the same request replays the first record`() {
        remembering()
        val first = commit(key = "k-1")
        val works = signedOff()
        assertThat(commit(key = "k-1")).isEqualTo(first)                                         // Replay answers from the first record
        assertThatThrownBy { commit(amount = 20_001, key = "k-1") }.isInstanceOf(IdempotencyKeyReused::class.java)   // another request
        assertThatThrownBy { pay(works, key = "k-1") }.isInstanceOf(IdempotencyKeyReused::class.java)                // another operation, same key
        assertThatThrownBy { cancel(works, key = "k-1") }.isInstanceOf(IdempotencyKeyReused::class.java)
        pay(works, key = "k-pay")
        assertThatThrownBy { cancel(works, key = "k-pay") }.isInstanceOf(IdempotencyKeyReused::class.java)          // same record, other operation
        assertThat(inserted).hasSize(1)                                                          // the first sign-off only
        assertThat(updated).hasSize(1)                                                           // only the one payout
    }

    @Test
    fun `PM-GOV-018 while the outgoing manager has not signed the handover act no disbursement is signed off or paid out - once signed, both go through`() {
        val outgoing = UUID.randomUUID()
        val mandate = UUID.randomUUID()
        whenever(ended.endedBy(entranceId, LocalDate.parse("2026-09-29")))
            .thenReturn(listOf(EndedKeeping(mandate, outgoing, Role.BM, LocalDate.parse("2023-05-01"), LocalDate.parse("2026-09-15"))))
        val statement = FundHandoverRow(
            UUID.randomUUID(), entranceId, fund.id, null, LocalDate.parse("2026-09-15"), outgoing, chair,
            0, 50_000, 0, 50_000, 50_000, 0, "EUR", JsonbValue("{}"), "hash-of-the-act", "v", "e", LocalDate.parse("2026-09-16"), Instant.parse("2026-09-16T08:00:00Z"),
        )
        whenever(statements.findByEntranceIdOrderByIssuedAtDesc(entranceId)).thenReturn(listOf(statement))
        val row = signedOff()

        assertThatThrownBy { commit() }.isInstanceOf(HandoverOpen::class.java)
            .hasMessageContaining("mandate $mandate").hasMessageContaining("PM-GOV-018")
        assertThatThrownBy { pay(row) }.isInstanceOf(HandoverOpen::class.java).hasMessageContaining("mandate $mandate")
        assertThat(inserted).isEmpty()
        assertThat(updated).isEmpty()
        assertThat(journal).isEmpty()

        fun signature(side: HandoverSide, party: UUID) = HandoverSignatureRow(
            UUID.randomUUID(), statement.id, entranceId, side.name, party, "hash-of-the-act", "fake", "sig", Instant.parse("2026-09-20T08:00:00Z"), Instant.parse("2026-09-20T08:00:00Z"),
        )
        whenever(signatures.findByStatementId(statement.id)).thenReturn(listOf(signature(HandoverSide.INCOMING, chair)))
        assertThatThrownBy { commit() }.isInstanceOf(HandoverOpen::class.java)          // the incoming side's signature does not release it

        whenever(signatures.findByStatementId(statement.id)).thenReturn(listOf(signature(HandoverSide.OUTGOING, outgoing)))
        assertThat(commit().amountMinor).isEqualTo(20_000)
        assertThat(pay(row).status).isEqualTo("PAID")
    }
}
