package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Where a task's execution stands by the acts of a court entered against it. */
class CourtActTest {

    private val task = UUID.randomUUID()

    private fun act(kind: CourtActKind, on: String, lifts: UUID? = null) = CourtAct(
        UUID.randomUUID(), UUID.randomUUID(), task, kind, "Районен съд София", "1234/2026", LocalDate.parse(on), lifts,
        UUID.randomUUID(), "iss", "sub", Instant.parse("2026-12-01T09:00:00Z"), UUID.randomUUID(),
    )

    private fun on(day: String) = LocalDate.parse(day)

    @Test
    fun `PM-GA-024 a challenge filed does not pause the execution clock - the task runs before and after it`() {
        val challenge = listOf(act(CourtActKind.CHALLENGE, "2026-12-01"))
        assertThat(executionStatus(emptyList(), on("2026-12-01"))).isEqualTo("RUNNING")
        assertThat(executionStatus(challenge, on("2026-11-30"))).isEqualTo("RUNNING")
        assertThat(executionStatus(challenge, on("2026-12-01"))).isEqualTo("RUNNING")
        assertThat(executionStatus(challenge, on("2027-06-01"))).isEqualTo("RUNNING")
    }

    @Test
    fun `PM-GA-024 a court stay pauses it from the order's day until the day it is lifted`() {
        val stay = act(CourtActKind.STAY, "2026-12-05")
        val unlifted = listOf(act(CourtActKind.CHALLENGE, "2026-12-01"), stay)
        assertThat(executionStatus(unlifted, on("2026-12-04"))).isEqualTo("RUNNING")      // not before its order
        assertThat(executionStatus(unlifted, on("2026-12-05"))).isEqualTo("STAYED")
        assertThat(executionStatus(unlifted, on("2027-06-01"))).isEqualTo("STAYED")       // in force until lifted
        val lifted = unlifted + act(CourtActKind.LIFTING, "2027-01-10", lifts = stay.id)
        assertThat(executionStatus(lifted, on("2027-01-09"))).isEqualTo("STAYED")
        assertThat(executionStatus(lifted, on("2027-01-10"))).isEqualTo("RUNNING")        // lifted: no longer in force
    }

    @Test
    fun `PM-GA-024 a second stay keeps it paused while the first is lifted`() {
        val first = act(CourtActKind.STAY, "2026-12-05")
        val second = act(CourtActKind.STAY, "2027-01-02")
        val acts = listOf(first, second, act(CourtActKind.LIFTING, "2027-01-10", lifts = first.id))
        assertThat(executionStatus(acts, on("2027-01-10"))).isEqualTo("STAYED")
    }
}
