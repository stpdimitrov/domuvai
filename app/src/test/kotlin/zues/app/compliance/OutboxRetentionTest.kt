package zues.app.compliance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.modulith.events.CompletedEventPublications
import org.springframework.modulith.events.EventPublication
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.function.Predicate

/** The outbox's retention period (PM-SEC-005): configuration with no default. What the purge removes: [OutboxRetentionIT]. */
class OutboxRetentionTest {

    private class Purges : CompletedEventPublications {
        val asked = mutableListOf<Duration>()
        override fun findAll(): Collection<EventPublication> = emptyList()
        override fun deletePublications(filter: Predicate<EventPublication>) = error("not used")
        override fun deletePublicationsOlderThan(duration: Duration) { asked += duration }
    }

    private val clock = Clock.fixed(Instant.parse("2027-03-10T12:00:00Z"), ZoneOffset.UTC)

    @Test
    fun `PM-SEC-005 with no retention configured nothing is purged`() {
        val outbox = Purges()
        val retention = OutboxRetention(outbox, clock, "")
        retention.purge()
        assertThat(retention.retention).isNull()
        assertThat(outbox.asked).isEmpty()
    }

    @Test
    fun `PM-SEC-005 the purge asks for what completed before the configured period`() {
        val outbox = Purges()
        OutboxRetention(outbox, clock, "P10D").purge()
        assertThat(outbox.asked).containsExactly(Duration.ofDays(10))
    }

    @Test
    fun `PM-SEC-005 a period that would purge everything delivered at once is refused at start`() {
        listOf("P0D", "-P1D").forEach { assertThatThrownBy { OutboxRetention(Purges(), clock, it) }.isInstanceOf(IllegalArgumentException::class.java) }
    }
}
