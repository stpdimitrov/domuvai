package zues.app.identity_org

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** The firm's register entries the compliance sweep reads to raise renewal reminders (PM-PMC-002). */
class PmRegistrationEntriesTest {

    private val mandates: MandateStore = mock()
    private val store: PmRegistrationStore = mock()
    private val read = PmRegistrationEntries(mandates, store, mock())
    private val block = UUID.randomUUID()
    private fun day(iso: String) = LocalDate.parse(iso)
    private fun mandate(body: String, from: String, to: String, ended: String? = null) =
        Mandate(UUID.randomUUID(), block, body, if (body == "PMC") null else UUID.randomUUID(), day(from), day(to), ended?.let(::day))
    private fun entry(mandate: Mandate, until: String) =
        PmRegistrationEntry(UUID.randomUUID(), mandate.id, "131234567", "ПУ-0042", day(until), Instant.parse("2026-01-02T08:00:00Z"))

    @Test
    fun `PM-PMC-002 each firm's mandate is listed with the entry that stands for it, and one with none as absent`() {
        val first = mandate("PMC", "2024-01-01", "2026-01-01")
        val second = mandate("PMC", "2026-01-01", "2028-01-01")
        whenever(mandates.ofEntrance(block)).thenReturn(listOf(first, second))
        val renewed = entry(second, "2031-06-30")
        whenever(store.latest(block, second.id)).thenReturn(renewed)
        whenever(store.latest(block, first.id)).thenReturn(null)

        assertThat(read.standingOf(block)).containsExactlyInAnyOrder(
            FirmRegistration(first.id, day("2024-01-01"), day("2026-01-01"), day("2026-01-01"), null),
            FirmRegistration(second.id, day("2026-01-01"), day("2028-01-01"), day("2028-01-01"), renewed),
        )
    }

    @Test
    fun `PM-PMC-002 a manager's or board's mandate is not listed, and an ended firm's mandate ends on its recorded end`() {
        val manager = mandate("BM", "2025-01-01", "2027-01-01")
        val board = mandate("MB", "2025-01-01", "2027-01-01")
        val firm = mandate("PMC", "2025-01-01", "2027-01-01", ended = "2026-03-01")
        whenever(mandates.ofEntrance(block)).thenReturn(listOf(manager, board, firm))

        val listed = read.standingOf(block)
        assertThat(listed.map { it.mandateId }).containsExactly(firm.id)
        assertThat(listed.single().endsOn).isEqualTo(day("2026-03-01"))
        assertThat(listed.single().entry).isNull()
    }

    @Test
    fun `PM-PMC-002 an entrance with no mandate lists nothing`() {
        whenever(mandates.ofEntrance(block)).thenReturn(emptyList())
        assertThat(read.standingOf(block)).isEmpty()
    }
}
