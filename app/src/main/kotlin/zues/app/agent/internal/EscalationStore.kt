package zues.app.agent.internal

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.http.HttpStatus
import zues.app.EntranceScope
import zues.app.FieldCipher
import zues.app.agent.Capability
import zues.app.agent.EscalationRefused
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** One interaction handed to the entrance's manager, as the manager reads it. */
data class EscalationRow(
    val id: UUID,
    val interactionId: UUID,
    val capability: Capability,
    /** What the asker asked, in their own words — never what they were told, which only their own reads may show. */
    val question: String?,
    val escalatedByIssuer: String,
    val escalatedBySubject: String,
    val escalatedAt: Instant,
)

/** What came of handing an interaction on: the escalation, and whether this call wrote it. */
sealed interface Escalated {
    data class Recorded(val id: UUID, val created: Boolean) : Escalated
    /** No interaction of this id in the entrance. */
    data object Unknown : Escalated
    /** The interaction is another person's: only its asker may hand it on. */
    data object NotTheirs : Escalated
}

/**
 * agent.escalation and agent.escalation_read (migration V202612270640), written as `domuvai_agent` in the request's one
 * entrance (PM-AI-008), added and never changed (PM-SEC-004).
 */
@Repository
class EscalationStore(
    private val jdbc: JdbcClient, transactions: PlatformTransactionManager, private val clock: Clock, private val policy: Policy, private val cipher: FieldCipher,
) {
    private val tx = TransactionTemplate(transactions)

    /** Through the matrix (ADR-002), on today in Sofia: the login, and the role that carried it. */
    // Rule: PM-AI-011, PM-AI-006
    private fun allowed(who: Asking, action: Action, entranceId: UUID): Pair<Login, String> {
        val login = who.login ?: throw EscalationRefused(HttpStatus.FORBIDDEN, "PM-AI-006", "only a signed-in person")
        val decision = policy.decide(who, action, Resource.OfEntrance(entranceId), LocalDate.parse(toSofiaDate(clock.instant())))
        if (!decision.allowed) throw EscalationRefused(HttpStatus.FORBIDDEN, decision.ruleId, "not allowed: $action")
        return login to decision.role!!.name
    }

    /** [who] hands their own [interactionId] on, if the matrix lets them escalate in the entrance. */
    fun escalate(who: Asking, entranceId: UUID, interactionId: UUID): Escalated =
        escalate(entranceId, interactionId, allowed(who, Action.ESCALATE_TO_MANAGER, entranceId).first)

    /** The entrance's escalations, for whom the matrix lets read them; the read is kept. */
    fun read(who: Asking, entranceId: UUID): List<EscalationRow> =
        allowed(who, Action.READ_ESCALATIONS, entranceId).let { (login, role) -> read(entranceId, login, role) }

    // Rule: PM-AI-011 — the asker's own interaction, once: a second escalation of it writes nothing and returns the first
    private fun escalate(entranceId: UUID, interactionId: UUID, by: Login): Escalated = asAgent {
        val asker = jdbc.sql("SELECT requested_by_issuer, requested_by_subject FROM agent.interaction WHERE id = ? AND entrance_id = ?")
            .params(interactionId, entranceId).query { rs, _ -> Login(rs.getString(1), rs.getString(2)) }.optional().orElse(null)
        when {
            asker == null -> Escalated.Unknown
            asker != by -> Escalated.NotTheirs
            else -> {
                val id = UUID.randomUUID()
                val written = jdbc.sql(
                    """INSERT INTO agent.escalation (id, interaction_id, entrance_id, escalated_by_issuer, escalated_by_subject, created_at)
                       VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (interaction_id) DO NOTHING""",
                ).params(id, interactionId, entranceId, by.issuer, by.subject, Timestamp.from(clock.instant())).update()
                if (written == 1) Escalated.Recorded(id, true)
                else Escalated.Recorded(
                    jdbc.sql("SELECT id FROM agent.escalation WHERE interaction_id = ?").param(interactionId).query(UUID::class.java).single(), false,
                )
            }
        }
    }

    // Rule: PM-AI-011, PM-SEC-004 — the entrance's open escalations (none is closed yet), and the read kept in the same transaction
    private fun read(entranceId: UUID, by: Login, role: String): List<EscalationRow> = asAgent {
        val rows = jdbc.sql(
            """SELECT e.id, e.interaction_id, i.capability, i.question, e.escalated_by_issuer, e.escalated_by_subject, e.created_at, i.question_sealed
               FROM agent.escalation e JOIN agent.interaction i ON i.id = e.interaction_id AND i.entrance_id = e.entrance_id
               WHERE e.entrance_id = ? ORDER BY e.created_at, e.id""",
        ).param(entranceId).query { rs, _ ->
            EscalationRow(
                rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), Capability.valueOf(rs.getString(3)), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getTimestamp(7).toInstant(),
            ) to rs.getBytes(8)
        }.list()
        jdbc.sql(
            """INSERT INTO agent.escalation_read (id, entrance_id, read_by_issuer, read_by_subject, role, escalations, read_at)
               VALUES (?, ?, ?, ?, ?, ?::json, ?)""",
        ).params(
            UUID.randomUUID(), entranceId, by.issuer, by.subject, role, rows.joinToString(",", "[", "]") { "\"${it.first.id}\"" }, Timestamp.from(clock.instant()),
        ).update()
        rows
    }.map { (row, sealed) -> sealed?.let { row.copy(question = cipher.open(entranceId, QUESTION, it)) } ?: row }   // Rule: PM-SEC-010 — opened in the scope's role

    @Suppress("UNCHECKED_CAST")
    private fun <T> asAgent(work: () -> T): T = tx.execute {
        jdbc.sql("SET LOCAL ROLE ${CapabilityClassLog.AGENT_ROLE}").update()   // Rule: PM-AI-008 — the agent's own role
        work().also {
            // back to the scope's role, which alone reads the entrance's key, should the caller's transaction go on
            jdbc.sql("SELECT set_config('role', ?, true)").param(EntranceScope.current().role).query(String::class.java).single()
        }
    } as T
}
