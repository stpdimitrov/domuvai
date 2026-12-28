package zues.app.agent.internal

import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.transaction.support.TransactionTemplate
import zues.app.EntranceScope
import zues.app.agent.Capability
import zues.app.assembly.NoticeReleased
import java.sql.Timestamp
import java.util.UUID

/**
 * How the agent learns what became of a draft: only from the owning module's outbox event (ADR-016 §2.4 step 5). For
 * each release of a proposal it holds, one row of agent.interaction_release beside the interaction that stored the
 * proposal. Delivery is at least once, so the release record is the row's key.
 *
 * No person is asking here, so the one scope this class makes is the event's own entrance — never SYSTEM, never a
 * firm's (AgentBoundaryTest holds it to that). This is `@ApplicationModuleListener` spelt out, as registry's
 * ImportAdoption is, because that one opens its transaction before the body could name a scope.
 */
@Component
class ReleaseOutcome(private val jdbc: JdbcClient, transactions: PlatformTransactionManager, private val demotion: CapabilityDemotion) {
    private val tx = TransactionTemplate(transactions)
    private val log = LoggerFactory.getLogger(ReleaseOutcome::class.java)

    // Rule: PM-AI-007, PM-AI-002, PM-SEC-004 — who released it, when, and whether as drafted; added once, never changed
    // Rule: PM-PMC-007
    @Async
    @TransactionalEventListener
    fun on(event: NoticeReleased) {
        EntranceScope.within(EntranceScope.of(event.entranceId)) {
            val capability = tx.execute {
                jdbc.sql("SET LOCAL ROLE ${CapabilityClassLog.AGENT_ROLE}").update()   // Rule: PM-AI-008 — the agent's own role
                record(event)
            }
            // Rule: PM-AI-014 — once the release record has committed, in a transaction of its own: a failed check never
            // takes the release evidence (PM-AI-002) with it; it is idempotent, and a redelivery runs it again
            capability?.let { demotion.check(event.entranceId, it) }
        }
    }

    /**
     * The drafting capability, once the release is recorded (or was, on a redelivery); null when the agent holds no such
     * draft. Corrected is read off the event's two hashes, which assembly keeps under one key (keyed since SEC10-25):
     * equal only when the text was released as drafted. The agent keeps the released one as assembly does, keyed or not.
     */
    private fun record(event: NoticeReleased): Capability? {
        val drafted = jdbc.sql(
            """SELECT i.id, i.capability FROM agent.proposal p
               JOIN agent.interaction i ON i.proposal_id = p.id AND i.entrance_id = p.entrance_id
               WHERE p.id = ? AND p.entrance_id = ?""",
        ).params(event.proposalId, event.entranceId)
            .query { rs, _ -> rs.getObject("id", UUID::class.java) to Capability.valueOf(rs.getString("capability")) }
            .optional().orElse(null)
        if (drafted == null) {
            log.warn("release {} names proposal {}, which the agent does not hold in entrance {}: dropped", event.releaseId, event.proposalId, event.entranceId)
            return null
        }
        val (interaction, capability) = drafted
        jdbc.sql(
            """INSERT INTO agent.interaction_release (id, interaction_id, entrance_id, release_ref, released_by_issuer,
                 released_by_subject, released_at, content_hash, corrected, content_hash_keyed)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (release_ref) DO NOTHING""",
        ).params(
            UUID.randomUUID(), interaction, event.entranceId, "assembly.notice_release:${event.releaseId}", event.releasedByIssuer,
            event.releasedBySubject, Timestamp.from(event.releasedAt), event.contentHash, event.contentHash != event.proposedHash, event.hashKeyed,
        ).update()
        return capability
    }
}
