package zues.app.compliance

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.modulith.events.CompletedEventPublications
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Period
import java.time.ZoneId

/**
 * How long a delivered event stays in the outbox, `registry.event_publication` (registered in [Register]): its payload
 * can name people, so it is not kept for ever. The period is configuration with no default,
 * `domuvai.compliance.outbox-retention` (an ISO period): unset, nothing is purged. TODO(legal): PM-SEC-005 — no period
 * is named in code; a deployment sets one once counsel confirms it. A publication not yet completed is never purged.
 */
@Component
class OutboxRetention(
    private val completed: CompletedEventPublications,
    private val clock: Clock,
    @Value("\${domuvai.compliance.outbox-retention:}") retention: String,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Null while unset: every publication is kept. TODO(legal): PM-SEC-005 */
    val retention: Period? = retention.takeIf { it.isNotBlank() }?.let(Period::parse)

    init {
        this.retention?.let { require(!it.isZero && !it.isNegative) { "domuvai.compliance.outbox-retention must be a positive period, not $it" } }
        if (this.retention == null) log.info("outbox retention is not configured (domuvai.compliance.outbox-retention): no completed publication is purged")
    }

    // Rule: PM-SEC-005
    fun purge() {
        val period = retention ?: return
        val now = clock.instant().atZone(ZoneId.of("Europe/Sofia"))   // the period is counted on Sofia's calendar (PM-SYS-004)
        completed.deletePublicationsOlderThan(Duration.between(now.minus(period), now))   // by completion date: an incomplete one has none
    }
}
