package zues.app.agent.internal

import org.springframework.context.ApplicationEventPublisher
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.http.HttpStatus
import zues.app.EntranceScope
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.agent.Capability
import zues.app.agent.EscalationRefused
import zues.app.agent.InteractionEscalated
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import zues.law.ENGINE_VERSION
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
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
    val readAt: Instant?,
    val closedAt: Instant?,
    val closeReason: String?,
)

/** Why an escalation was closed: free text that may name a person, sealed under the entrance's key (PM-SEC-010). */
internal val CLOSE_REASON = PersonalField("agent.escalation_mark.reason")

/** What came of handing an interaction on: the escalation, and whether this call wrote it. */
sealed interface Escalated {
    data class Recorded(val id: UUID, val created: Boolean) : Escalated
    /** No interaction of this id in the entrance. */
    data object Unknown : Escalated
    /** The interaction is another person's: only its asker may hand it on. */
    data object NotTheirs : Escalated
}

/**
 * agent.escalation, agent.escalation_read (migration V202612270640) and agent.escalation_mark, written as `domuvai_agent` in the request's one
 * entrance (PM-AI-008), added and never changed (PM-SEC-004).
 */
@Repository
class EscalationStore(
    private val jdbc: JdbcClient, transactions: PlatformTransactionManager, private val clock: Clock, private val policy: Policy, private val cipher: FieldCipher,
    private val events: ApplicationEventPublisher,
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

    /** Marks one read by [who], once each: true when this call wrote the mark, null when the entrance has no such escalation. */
    // Rule: PM-AI-011, PM-SEC-004
    fun markRead(who: Asking, entranceId: UUID, escalationId: UUID): Boolean? {
        val (login, role) = allowed(who, Action.MARK_ESCALATION_READ, entranceId)
        return asAgent {
            if (!exists(entranceId, escalationId)) return@asAgent null
            jdbc.sql(
                """INSERT INTO agent.escalation_mark (id, escalation_id, entrance_id, kind, by_issuer, by_subject, role, marked_at)
                   VALUES (?, ?, ?, 'READ', ?, ?, ?, ?) ON CONFLICT DO NOTHING""",
            ).params(UUID.randomUUID(), escalationId, entranceId, login.issuer, login.subject, role, Timestamp.from(clock.instant())).update() == 1
        }
    }

    /** Closes it with [reason], once: true when this call closed it, false when it was closed already, the first reason standing. */
    // Rule: PM-AI-011, PM-SEC-004, PM-SEC-010
    fun close(who: Asking, entranceId: UUID, escalationId: UUID, reason: String): Boolean? {
        val (login, role) = allowed(who, Action.CLOSE_ESCALATION, entranceId)
        // sealed before the agent's role, which reads no key (PM-SEC-010)
        val reasonSealed = cipher.seal(entranceId, CLOSE_REASON, reason)
        return asAgent {
            if (!exists(entranceId, escalationId)) return@asAgent null
            jdbc.sql(
                """INSERT INTO agent.escalation_mark (id, escalation_id, entrance_id, kind, by_issuer, by_subject, role, reason_sealed, marked_at)
                   VALUES (?, ?, ?, 'CLOSED', ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING""",
            ).params(UUID.randomUUID(), escalationId, entranceId, login.issuer, login.subject, role, reasonSealed, Timestamp.from(clock.instant())).update() == 1
        }
    }

    private fun exists(entranceId: UUID, escalationId: UUID): Boolean =
        jdbc.sql("SELECT count(*) FROM agent.escalation WHERE id = ? AND entrance_id = ?")
            .params(escalationId, entranceId).query(Int::class.java).single() > 0

    // Rule: PM-AI-011 — the asker's own interaction, once: a second escalation of it writes nothing and returns the first
    private fun escalate(entranceId: UUID, interactionId: UUID, by: Login): Escalated = tx.execute {
        var raised: InteractionEscalated? = null
        val done = asAgent {
            val asker = jdbc.sql("SELECT requested_by_issuer, requested_by_subject FROM agent.interaction WHERE id = ? AND entrance_id = ?")
                .params(interactionId, entranceId).query { rs, _ -> Login(rs.getString(1), rs.getString(2)) }.optional().orElse(null)
            when {
                asker == null -> Escalated.Unknown
                asker != by -> Escalated.NotTheirs
                else -> {
                    val id = UUID.randomUUID()
                    val at = clock.instant().truncatedTo(ChronoUnit.MICROS)
                    val written = jdbc.sql(
                        """INSERT INTO agent.escalation (id, interaction_id, entrance_id, escalated_by_issuer, escalated_by_subject, created_at)
                           VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (interaction_id) DO NOTHING""",
                    ).params(id, interactionId, entranceId, by.issuer, by.subject, Timestamp.from(at)).update()
                    if (written == 1) Escalated.Recorded(id, true).also { raised = InteractionEscalated(id, entranceId, at, ENGINE_VERSION) }
                    else Escalated.Recorded(
                        jdbc.sql("SELECT id FROM agent.escalation WHERE interaction_id = ?").param(interactionId).query(UUID::class.java).single(), false,
                    )
                }
            }
        }
        // the outbox row is written back in the scope's role, the agent's holding no grant outside agent.* (PM-AI-008)
        raised?.let(events::publishEvent)
        done
    }!!

    // Rule: PM-AI-011, PM-SEC-004 — the entrance's escalations, open and closed, and the read kept in the same transaction
    private fun read(entranceId: UUID, by: Login, role: String): List<EscalationRow> = asAgent {
        val rows = jdbc.sql(
            """SELECT e.id, e.interaction_id, i.capability, i.question, e.escalated_by_issuer, e.escalated_by_subject, e.created_at, i.question_sealed,
                 (SELECT min(r.marked_at) FROM agent.escalation_mark r WHERE r.escalation_id = e.id AND r.kind = 'READ'), c.marked_at, c.reason_sealed
               FROM agent.escalation e JOIN agent.interaction i ON i.id = e.interaction_id AND i.entrance_id = e.entrance_id
               LEFT JOIN agent.escalation_mark c ON c.escalation_id = e.id AND c.entrance_id = e.entrance_id AND c.kind = 'CLOSED'
               WHERE e.entrance_id = ? ORDER BY e.created_at, e.id""",
        ).param(entranceId).query { rs, _ ->
            EscalationRow(
                rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), Capability.valueOf(rs.getString(3)), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getTimestamp(7).toInstant(), rs.getTimestamp(9)?.toInstant(), rs.getTimestamp(10)?.toInstant(), null,
            ) to (rs.getBytes(8) to rs.getBytes(11))
        }.list()
        jdbc.sql(
            """INSERT INTO agent.escalation_read (id, entrance_id, read_by_issuer, read_by_subject, role, escalations, read_at)
               VALUES (?, ?, ?, ?, ?, ?::json, ?)""",
        ).params(
            UUID.randomUUID(), entranceId, by.issuer, by.subject, role, rows.joinToString(",", "[", "]") { "\"${it.first.id}\"" }, Timestamp.from(clock.instant()),
        ).update()
        rows
    }.map { (row, sealed) ->   // Rule: PM-SEC-010 — opened in the scope's role
        val (question, reason) = sealed
        row.copy(
            question = question?.let { cipher.open(entranceId, QUESTION, it) } ?: row.question,
            closeReason = reason?.let { cipher.open(entranceId, CLOSE_REASON, it) },
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> asAgent(work: () -> T): T = tx.execute {
        jdbc.sql("SET LOCAL ROLE ${CapabilityClassLog.AGENT_ROLE}").update()   // Rule: PM-AI-008 — the agent's own role
        work().also {
            // back to the scope's role, which alone reads the entrance's key, should the caller's transaction go on
            jdbc.sql("SELECT set_config('role', ?, true)").param(EntranceScope.current().role).query(String::class.java).single()
        }
    } as T
}
