package zues.app.agent.internal

import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import zues.app.EntranceScope
import zues.app.agent.InteractionReadRefused
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import java.sql.Timestamp
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/**
 * The production read of an interaction's evidence (#1369): decided by the policy's matrix alone (ADR-002,
 * READ_INTERACTION_EVIDENCE), opened through the cipher and checked against its kept hashes ([InteractionLog.text]),
 * and each read kept in agent.interaction_read (migration V202612280914) in the read's own transaction — written as
 * `domuvai_agent` in the path's one entrance, added and never changed (PM-SEC-004).
 */
@Repository
class EvidenceReads(
    private val jdbc: JdbcClient, transactions: PlatformTransactionManager, private val clock: Clock, private val policy: Policy, private val log: InteractionLog,
) {
    private val tx = TransactionTemplate(transactions)

    /** [interactionId]'s words, for whom the matrix lets read them in [entranceId]; null when it is not kept there. */
    // Rule: PM-AI-007, PM-SEC-004
    fun read(who: Asking, entranceId: UUID, interactionId: UUID): InteractionText? {
        val login = who.login ?: throw InteractionReadRefused(HttpStatus.FORBIDDEN, Action.READ_INTERACTION_EVIDENCE.governedBy, "only a signed-in person")
        val decision = policy.decide(who, Action.READ_INTERACTION_EVIDENCE, Resource.OfEntrance(entranceId), LocalDate.parse(toSofiaDate(clock.instant())))
        if (!decision.allowed) throw InteractionReadRefused(HttpStatus.FORBIDDEN, decision.ruleId, "not allowed: ${Action.READ_INTERACTION_EVIDENCE}")
        return tx.execute {
            // opened in the scope's role, which alone reads the entrance's key (PM-SEC-010); nothing kept there is no read
            val text = log.text(interactionId, entranceId) ?: return@execute null
            jdbc.sql("SET LOCAL ROLE ${CapabilityClassLog.AGENT_ROLE}").update()   // Rule: PM-AI-008 — the agent's own role
            jdbc.sql(
                """INSERT INTO agent.interaction_read (id, interaction_id, entrance_id, read_by_issuer, read_by_subject, role, read_at)
                   VALUES (?, ?, ?, ?, ?, ?, ?)""",
            ).params(UUID.randomUUID(), interactionId, entranceId, login.issuer, login.subject, decision.role!!.name, Timestamp.from(clock.instant())).update()
            jdbc.sql("SELECT set_config('role', ?, true)").param(EntranceScope.current().role).query(String::class.java).single()
            text
        }
    }
}
