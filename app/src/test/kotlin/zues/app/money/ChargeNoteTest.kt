package zues.app.money

import org.junit.jupiter.api.Assertions.assertEquals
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
import zues.app.identity_org.Deployment
import zues.app.intake.GoLiveGate
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * A correction of an issued charge is a note, never an edit (PM-FEE-015): what each note posts, and what is refused.
 * No database — the refused UPDATE and DELETE of a charge line and the journal end to end are in `ChargeNoteIT`.
 */
class ChargeNoteTest {

    private val entranceId = UUID.randomUUID()
    private val unitId = UUID.randomUUID()
    private val april = LocalDate.parse("2026-04-01")
    private val today = LocalDate.parse("2026-06-10")
    private val run = ChargeRunRow(UUID.randomUUID(), entranceId, "2026-04", april, JsonbValue("{}"), "h", "1.9", "0", RUN_ISSUED)
    private val line = ChargeLineRow(UUID.randomUUID(), entranceId, run.id, unitId, "MAINTENANCE", "BY_IDEAL_PARTS", BigDecimal.ONE, 12_000, "EUR", "d")

    private val notes: ChargeNoteRepository = mock()
    private val lines: ChargeLineRepository = mock { on { findById(line.id) } doReturn Optional.of(line) }
    private val runs: ChargeRunRepository = mock { on { findById(run.id) } doReturn Optional.of(run) }
    private val postings: PostingRepository = mock()
    private val aggregates: JdbcAggregateTemplate = mock()
    private val goLive: GoLiveGate = mock()                                                  // no sheet reproduced
    private val service = serviceIn("SELF_MANAGED")

    private fun serviceIn(mode: String) = ChargeNoteService(
        notes, lines, runs, postings, aggregates, mock(), Clock.fixed(Instant.parse("2026-06-10T08:00:00Z"), ZoneOffset.UTC), goLive, Deployment(mode),
        mock { on { seal(any(), any(), any()) } doReturn byteArrayOf(1, 2, 3) },
    )

    private fun receivable(date: LocalDate, amountMinor: Long, settles: LocalDate? = null) =
        PostingRow(UUID.randomUUID(), entranceId, UUID.randomUUID(), Ledger.RECEIVABLE, unitId, amountMinor, "EUR", date, settles)

    private fun note(kind: NoteKind, amountMinor: Long, on: LocalDate = today) = ChargeNoteRow(
        UUID.randomUUID(), entranceId, line.id, unitId, kind.name, amountMinor, "EUR", on, "грешен ключ", JsonbValue("{}"), "h", "1.9", "0", "k-${UUID.randomUUID()}", null,
    )

    private fun request(kind: NoteKind, amountMinor: Long, on: LocalDate = today, reason: String = "грешен ключ") =
        IssueChargeNoteRequest(line.id, kind, amountMinor, on.toString(), reason)

    /** Every posting the service inserted. */
    private fun posted(): List<PostingRow> = argumentCaptor<Any>().run {
        verify(aggregates, atLeastOnce()).insert(capture())
        allValues.filterIsInstance<PostingRow>()
    }

    @Test
    fun `PM-FEE-015 a credit note settles the charge's open debt, credits what was paid to ADVANCE, and balances`() {
        // April's charge of 12 000 is 9 000 paid: 3 000 open
        whenever(postings.findByUnitIdAndAccount(unitId, Ledger.RECEIVABLE)).thenReturn(listOf(receivable(april, 12_000), receivable(april.plusDays(9), -9_000, settles = april)))
        whenever(notes.findByChargeLineId(line.id)).thenReturn(emptyList())

        service.issue(entranceId, "k-1", request(NoteKind.CREDIT, 5_000), null, aKeeper)

        val journal = posted()
        assertEquals(0, journal.sumOf { it.amountMinor })
        assertEquals(5_000, journal.single { it.account == Ledger.incomeAccount("MAINTENANCE") }.amountMinor)   // the income taken back
        assertEquals(-3_000, journal.single { it.account == Ledger.RECEIVABLE }.amountMinor)
        assertEquals(april, journal.single { it.account == Ledger.RECEIVABLE }.settlesValueDate)               // banded with its debt
        assertEquals(-2_000, journal.single { it.account == Ledger.ADVANCE }.amountMinor)                       // the paid part, now the owner's credit
        assertEquals(setOf(today), journal.map { it.valueDate }.toSet())
    }

    @Test
    fun `PM-FEE-015 a credit note never exceeds what stands of the charge — as issued, plus debit notes, less credit notes`() {
        whenever(postings.findByUnitIdAndAccount(unitId, Ledger.RECEIVABLE)).thenReturn(listOf(receivable(april, 12_000)))
        whenever(notes.findByChargeLineId(line.id)).thenReturn(listOf(note(NoteKind.CREDIT, 4_000), note(NoteKind.DEBIT, 1_000)))

        assertThrows<CreditNoteExceedsCharge> { service.issue(entranceId, "k-1", request(NoteKind.CREDIT, 9_001), null, aKeeper) }
        verify(aggregates, never()).insert(any<Any>())
        service.issue(entranceId, "k-2", request(NoteKind.CREDIT, 9_000), null, aKeeper)                          // all that stands is allowed
    }

    @Test
    fun `PM-FEE-015 a debit note raises a new debt dated on the note, never back-dated onto the bill`() {
        whenever(notes.findByChargeLineId(line.id)).thenReturn(emptyList())

        service.issue(entranceId, "k-1", request(NoteKind.DEBIT, 700), null, aKeeper)

        val journal = posted()
        assertEquals(0, journal.sumOf { it.amountMinor })
        val debt = journal.single { it.account == Ledger.RECEIVABLE }
        assertEquals(700, debt.amountMinor)
        assertEquals(today, Ledger.debtDate(debt))
        assertEquals(-700, journal.single { it.account == Ledger.incomeAccount("MAINTENANCE") }.amountMinor)
    }

    @Test
    fun `PM-FEE-014 a professional entrance with no reproduced sheet cannot be issued a debit note`() {
        whenever(notes.findByChargeLineId(line.id)).thenReturn(emptyList())

        assertThrows<NotReproducedYet> { serviceIn("PROFESSIONAL").issue(entranceId, "k-1", request(NoteKind.DEBIT, 700), null, aKeeper) }

        verify(aggregates, never()).insert(any<Any>())
    }

    @Test
    fun `PM-FEE-014 a credit note is never gated`() {
        whenever(postings.findByUnitIdAndAccount(unitId, Ledger.RECEIVABLE)).thenReturn(listOf(receivable(april, 12_000)))
        whenever(notes.findByChargeLineId(line.id)).thenReturn(emptyList())

        serviceIn("PROFESSIONAL").issue(entranceId, "k-1", request(NoteKind.CREDIT, 700), null, aKeeper)

        assertEquals(-700, posted().single { it.account == Ledger.RECEIVABLE }.amountMinor)
    }

    @Test
    fun `PM-FEE-014 after a reproduced sheet the debit note is issued`() {
        whenever(notes.findByChargeLineId(line.id)).thenReturn(emptyList())
        whenever(goLive.reproducedFor(entranceId)).thenReturn(true)

        serviceIn("PROFESSIONAL").issue(entranceId, "k-1", request(NoteKind.DEBIT, 700), null, aKeeper)

        assertEquals(700, posted().single { it.account == Ledger.RECEIVABLE }.amountMinor)
    }

    @Test
    fun `PM-FEE-015 a note states its reason, is dated within the charge and today, and cites a charge of the entrance`() {
        whenever(notes.findByChargeLineId(line.id)).thenReturn(emptyList())
        assertThrows<IllegalArgumentException> { service.issue(entranceId, "k-1", request(NoteKind.DEBIT, 700, reason = " "), null, aKeeper) }
        assertThrows<IllegalArgumentException> { service.issue(entranceId, "k-1", request(NoteKind.DEBIT, 700, on = today.plusDays(1)), null, aKeeper) }
        assertThrows<IllegalArgumentException> { service.issue(entranceId, "k-1", request(NoteKind.DEBIT, 700, on = april.minusDays(1)), null, aKeeper) }
        assertThrows<IllegalArgumentException> { service.issue(entranceId, "k-1", request(NoteKind.CREDIT, 0), null, aKeeper) }
        assertThrows<NoSuchElementException> { service.issue(UUID.randomUUID(), "k-1", request(NoteKind.CREDIT, 100), null, aKeeper) }
        verify(aggregates, never()).insert(any<Any>())
        verify(notes, never()).insert(any())
    }

    @Test
    fun `PM-FEE-015 the note records its basis, hash, law and engine versions`() {
        whenever(notes.findByChargeLineId(line.id)).thenReturn(emptyList())
        service.issue(entranceId, "k-1", request(NoteKind.DEBIT, 700), null, aKeeper)
        val stored = argumentCaptor<ChargeNoteRow>().also { verify(notes).insert(it.capture()) }.firstValue
        assertEquals(BasisJson.hash(stored.basis.json), stored.basisHash)
        assertEquals(zues.law.CATALOGUE_VERSION, stored.lawVersion)
        assertEquals(zues.law.ENGINE_VERSION, stored.engineVersion)
        assert(stored.basis.json.contains("\"rule\":\"PM-FEE-015\"") && stored.basis.json.contains(line.id.toString()))
    }
}
