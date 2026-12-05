package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.security.MessageDigest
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

    private val due = on("2027-01-15")   // a Friday
    private fun stay(ordered: String, lifted: String?): List<CourtAct> {
        val s = act(CourtActKind.STAY, ordered)
        return listOfNotNull(s, lifted?.let { act(CourtActKind.LIFTING, it, lifts = s.id) })
    }
    private fun resumed(vararg acts: List<CourtAct>) = resumedDue(due, acts.flatMap { it })

    @Test
    fun `PM-GA-024 a lifted stay adds the days it was in force - from its order to the day before its lifting - a challenge adds none`() {
        val r = resumed(stay("2027-01-05", "2027-01-12"), listOf(act(CourtActKind.CHALLENGE, "2027-01-04")))!!
        assertThat(r.stayedDays).isEqualTo(7)
        assertThat(r.due.dueOn).isEqualTo("2027-01-22")
        assertThat(resumed(stay("2027-01-05", "2027-01-05"))!!.due.dueOn).isEqualTo("2027-01-15")   // lifted the day it was ordered
    }

    @Test
    fun `PM-GA-024 nothing is recomputed while a stay is in force - not before any stay - not while a second is unlifted`() {
        assertThat(resumed()).isNull()
        assertThat(resumed(stay("2027-01-05", null))).isNull()
        assertThat(resumed(stay("2027-01-05", "2027-01-12"), stay("2027-01-10", null))).isNull()
        val inside = resumed(stay("2027-01-05", "2027-01-12"), stay("2027-01-06", "2027-01-08"))!!   // the later-ordered stay lifted first
        assertThat(inside.stayedDays).isEqualTo(7)
        assertThat(inside.due.dueOn).isEqualTo("2027-01-22")
    }

    @Test
    fun `PM-GA-024 a stay ordered after the due day had passed adds nothing - one ordered on it does`() {
        val late = resumed(stay("2027-01-16", "2027-01-20"))!!
        assertThat(late.stayedDays).isZero()
        assertThat(late.due.dueOn).isEqualTo("2027-01-15")
        assertThat(resumed(stay("2027-01-15", "2027-01-18"))!!.due.dueOn).isEqualTo("2027-01-18")
    }

    @Test
    fun `PM-GA-024 overlapping stays count a day once - a later stay counts against the due day the earlier moved`() {
        val overlapping = resumed(stay("2027-01-05", "2027-01-12"), stay("2027-01-10", "2027-01-15"))!!
        assertThat(overlapping.stayedDays).isEqualTo(10)
        assertThat(overlapping.due.dueOn).isEqualTo("2027-01-25")
        val moved = resumed(stay("2027-01-05", "2027-01-12"), stay("2027-01-20", "2027-01-25"))!!   // ordered after the 15th, before the 22nd
        assertThat(moved.stayedDays).isEqualTo(12)
        assertThat(moved.due.dueOn).isEqualTo("2027-01-27")
    }

    @Test
    fun `PM-GA-025 the resumed due day rolls off a non-working day and carries its own basis - hash - law and engine versions`() {
        val r = resumed(stay("2027-01-05", "2027-01-13"))!!                    // 8 days: Saturday the 23rd
        assertThat(r.due.dueOn).isEqualTo("2027-01-25")
        assertThat(r.due.basis).startsWith("due 2027-01-15 as posted;").contains("8 day(s)").endsWith("due 2027-01-25")
        assertThat(r.due.basisHash).isEqualTo(MessageDigest.getInstance("SHA-256").digest(r.due.basis.toByteArray()).joinToString("") { "%02x".format(it) })
        assertThat(listOf(r.due.lawVersion, r.due.engineVersion)).containsExactly(zues.law.CATALOGUE_VERSION, zues.law.ENGINE_VERSION)
    }
}
