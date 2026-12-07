package zues.app.identity_org

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import zues.app.policy.Role
import java.time.LocalDate
import java.util.UUID

/** Whose keeping of the book and fund has ended on record — the manager's or the board chair's (PM-GOV-018). */
class EndedMandatesTest {

    private val store: MandateStore = mock()
    private val ended = EndedMandates(store)
    private val block = UUID.randomUUID()
    private fun day(iso: String) = LocalDate.parse(iso)
    private val ivan = UUID.randomUUID(); private val maria = UUID.randomUUID(); private val petar = UUID.randomUUID()

    private fun mandate(body: String, party: UUID?, from: String, to: String, ended: String? = null, chair: Boolean = false) =
        Mandate(UUID.randomUUID(), block, body, party, day(from), day(to), ended?.let(::day), chair)

    private fun record(vararg mandates: Mandate) = whenever(store.ofEntrance(block)).thenReturn(mandates.toList())

    @Test
    fun `PM-GOV-018 a manager's keeping ends when a successor begins or an end is recorded, not when the term runs out`() {
        val first = mandate("BM", ivan, "2022-03-01", "2024-03-01")
        val second = mandate("BM", maria, "2024-05-10", "2026-05-10", ended = "2025-02-01")
        record(first, second)
        assertThat(ended.endedBy(block, day("2024-05-09"))).isEmpty()                          // acting past term: he still keeps it
        assertThat(ended.endedBy(block, day("2024-05-10"))).containsExactly(EndedKeeping(first.id, ivan, Role.BM, day("2022-03-01"), day("2024-05-10")))
        assertThat(ended.endedBy(block, day("2025-02-01")).map { it.partyId }).containsExactly(ivan, maria)   // her resignation ends hers
    }

    @Test
    fun `PM-GOV-018 only the chair keeps for a board, a firm's mandate hands nothing over, and a keeper re-elected has handed nothing`() {
        val chair = mandate("MB", ivan, "2022-03-01", "2025-03-01", chair = true)
        val member = mandate("MB", maria, "2022-03-01", "2025-03-01")
        val reelected = mandate("MB", ivan, "2025-03-01", "2028-03-01", chair = true)
        val firm = mandate("PMC", null, "2028-03-01", "2030-03-01")
        record(chair, member, reelected)
        assertThat(ended.endedBy(block, day("2026-01-01"))).isEmpty()                          // the member keeps nothing; Ivan keeps it on
        record(chair, member, reelected, firm)
        assertThat(ended.endedBy(block, day("2028-03-01"))).containsExactly(EndedKeeping(reelected.id, ivan, Role.MB, day("2025-03-01"), day("2028-03-01")))
        val petarsBoard = mandate("MB", petar, "2025-03-01", "2028-03-01", chair = true)
        record(chair, member, petarsBoard)
        assertThat(ended.endedBy(block, day("2025-03-01")).map { it.mandateId }).containsExactly(chair.id)   // Ivan hands over to Petar
    }
}
