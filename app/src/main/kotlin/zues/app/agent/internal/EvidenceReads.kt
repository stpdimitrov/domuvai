package zues.app.agent.internal

import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import zues.app.EntranceScope
import zues.app.agent.InteractionReadRefused
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import java.sql.Timestamp
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/** Everything the log keeps of one interaction that a reviewer is served. */
data class Evidence(val text: InteractionText, val provenance: InteractionProvenance, val releases: List<InteractionRelease>)

/**
 * The production read of an interaction's evidence (#1369): decided by the policy's matrix alone (ADR-002,
 * READ_INTERACTION_EVIDENCE), opened through the cipher and checked against its kept hashes ([InteractionLog.text]),
 * and each attempt kept in agent.interaction_read (migration V202612281050) — a read in its own transaction, a refusal committed before it is answered — written as
 * `domuvai_agent` in the path's one entrance, added and never changed (PM-SEC-004).
 */
@Repository
class EvidenceReads(
    private val jdbc: JdbcClient, transactions: PlatformTransactionManager, private val clock: Clock, private val policy: Policy, private val log: InteractionLog,
) {
    private val tx = TransactionTemplate(transactions)
    private val apart = TransactionTemplate(transactions).apply { propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW }

    /**
     * [interactionId]'s evidence, for whom the matrix lets read them in [entranceId]; null when it is not kept there. A
     * refusal is kept too, committed before it is answered: who asked, for which interaction, under which rule, when —
     * but for a request with no sign-in, which names nobody to keep.
     */
    // Rule: PM-AI-007, PM-SEC-004
    fun read(who: Asking, entranceId: UUID, interactionId: UUID): Evidence? {
        val login = who.login ?: throw InteractionReadRefused(HttpStatus.FORBIDDEN, Action.READ_INTERACTION_EVIDENCE.governedBy, "only a signed-in person")
        val decision = policy.decide(who, Action.READ_INTERACTION_EVIDENCE, Resource.OfEntrance(entranceId), LocalDate.parse(toSofiaDate(clock.instant())))
        if (!decision.allowed) {
            apart.executeWithoutResult { kept(interactionId, entranceId, login, "REFUSED", null, decision.ruleId) }
            throw InteractionReadRefused(HttpStatus.FORBIDDEN, decision.ruleId, "not allowed: ${Action.READ_INTERACTION_EVIDENCE}")
        }
        return tx.execute {
            // opened in the scope's role, which alone reads the entrance's key (PM-SEC-010); nothing kept there is no read
            val text = log.text(interactionId, entranceId) ?: return@execute null
            val evidence = Evidence(text, log.provenance(interactionId, entranceId)!!, log.releases(interactionId, entranceId))
            kept(interactionId, entranceId, login, "SERVED", decision.role!!.name, decision.ruleId)
            evidence
        }
    }

    // Rule: PM-SEC-004 — one row per attempt, as the agent's own role in the path's one entrance
    private fun kept(interactionId: UUID, entranceId: UUID, by: Login, outcome: String, role: String?, ruleId: String) {
        jdbc.sql("SET LOCAL ROLE ${CapabilityClassLog.AGENT_ROLE}").update()   // Rule: PM-AI-008 — the agent's own role
        jdbc.sql(
            """INSERT INTO agent.interaction_read (id, interaction_id, entrance_id, read_by_issuer, read_by_subject, outcome, role, rule_id, read_at)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""",
        ).params(UUID.randomUUID(), interactionId, entranceId, by.issuer, by.subject, outcome, role, ruleId, Timestamp.from(clock.instant())).update()
        // back to the scope's role, should the transaction go on
        jdbc.sql("SELECT set_config('role', ?, true)").param(EntranceScope.current().role).query(String::class.java).single()
    }
}
