package zues.app.agent.internal

import zues.law.CATALOGUE_VERSION
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import zues.app.agent.Capability
import zues.app.agent.CapabilityClass
import zues.app.agent.CapabilityClassesInForce
import zues.law.ENGINE_VERSION
import java.sql.Timestamp
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/** A class looser than the registry's was asked for an entrance: refused, and nothing is written. */
class LooserThanRegistry(message: String) : RuntimeException(message)

/**
 * agent.capability_class_log — the registry's history per entrance (ADR-016 §2.1, §2.3). Every read and write runs as
 * `domuvai_agent` (migration V202612262240): the grant, not this code, bounds what the agent's SQL can touch.
 */
@Repository
class CapabilityClassLog(private val jdbc: JdbcClient, transactions: PlatformTransactionManager, private val clock: Clock) : CapabilityClassesInForce {
    private val tx = TransactionTemplate(transactions)

    @Suppress("UNCHECKED_CAST")   // a null result is a null T: no row recorded
    private fun <T> asAgent(work: () -> T): T = tx.execute {
        jdbc.sql("SET LOCAL ROLE $AGENT_ROLE").update()   // Rule: PM-AI-008 — the agent's own role, which writes agent.* only
        work()
    } as T

    // Rule: PM-AI-003, PM-SEC-004 — only at or past the registry's class; added, never changed
    fun record(entranceId: UUID, capability: Capability, cls: CapabilityClass, inForceFrom: LocalDate, reason: String, byIssuer: String, bySubject: String): UUID {
        if (!cls.atLeastAsStrictAs(capability.cls)) throw LooserThanRegistry("$capability is ${capability.cls} in the registry; an entrance may only make it stricter, not $cls")
        // Rule: PM-AI-014 — AUTONOMOUS is the registry's class, never a recorded one: no row takes a demoted capability back
        if (cls == CapabilityClass.AUTONOMOUS) throw LooserThanRegistry("AUTONOMOUS is never recorded for an entrance: a demotion is one way, and promotion is a code change")
        val id = UUID.randomUUID()
        asAgent {
            jdbc.sql(
                """INSERT INTO agent.capability_class_log (id, entrance_id, capability, cls, in_force_from, reason, by_issuer, by_subject, recorded_at, law_version, engine_version)
                   VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            ).params(id, entranceId, capability.name, cls.name, inForceFrom, reason, byIssuer, bySubject, Timestamp.from(clock.instant()), CATALOGUE_VERSION, ENGINE_VERSION).update()
        }
        return id
    }

    /**
     * The demotion's row (PM-AI-014): HUMAN_RELEASE from [inForceFrom], or null — nothing written, nothing raised — when
     * a row of that entrance, capability and day already stands.
     */
    // Rule: PM-AI-014, PM-SEC-004 — one way, added, never changed
    fun demote(entranceId: UUID, capability: Capability, inForceFrom: LocalDate, reason: String, byIssuer: String, bySubject: String): UUID? {
        val id = UUID.randomUUID()
        return asAgent {
            jdbc.sql(
                """INSERT INTO agent.capability_class_log (id, entrance_id, capability, cls, in_force_from, reason, by_issuer, by_subject, recorded_at, law_version, engine_version)
                   VALUES (?, ?, ?, 'HUMAN_RELEASE', ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (entrance_id, capability, in_force_from) DO NOTHING""",
            ).params(id, entranceId, capability.name, inForceFrom, reason, byIssuer, bySubject, Timestamp.from(clock.instant()), CATALOGUE_VERSION, ENGINE_VERSION).update()
        }.takeIf { it == 1 }?.let { id }
    }

    // Rule: PM-AI-003 — the row in force on that day: the latest from on or before it
    override fun recorded(entranceId: UUID, capability: Capability, on: LocalDate): CapabilityClass? = asAgent {
        jdbc.sql(
            """SELECT cls FROM agent.capability_class_log WHERE entrance_id = ? AND capability = ? AND in_force_from <= ?
               ORDER BY in_force_from DESC LIMIT 1""",
        ).params(entranceId, capability.name, on).query(String::class.java).optional().map { CapabilityClass.valueOf(it) }.orElse(null)
    }

    companion object {
        const val AGENT_ROLE = "domuvai_agent"
    }
}
