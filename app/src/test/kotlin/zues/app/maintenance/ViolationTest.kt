package zues.app.maintenance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import zues.app.maintenance.ViolationStatus.CONFIRMED
import zues.app.maintenance.ViolationStatus.OPEN
import zues.app.maintenance.ViolationStatus.REFERRED
import zues.app.maintenance.ViolationStatus.REMEDIED
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class ViolationTest {

    private fun step(status: ViolationStatus) = ViolationStep(status, LocalDate.of(2026, 3, 2), UUID.randomUUID(), null, Instant.parse("2026-03-02T10:00:00Z"))

    @Test
    fun `PM-MNT-011 a violation is open, confirmed by its constative protocol, then remedied or referred, and nothing after`() {
        assertThat(violationStatus(emptyList())).isEqualTo(OPEN)
        assertThat(violationStatus(listOf(step(CONFIRMED), step(REFERRED)))).isEqualTo(REFERRED)
        val allowed = ViolationStatus.entries.flatMap { from -> ViolationStatus.entries.filter { violationMayMove(from, it) }.map { from to it } }
        assertThat(allowed).containsExactlyInAnyOrder(OPEN to CONFIRMED, CONFIRMED to REMEDIED, CONFIRMED to REFERRED)
    }
}
