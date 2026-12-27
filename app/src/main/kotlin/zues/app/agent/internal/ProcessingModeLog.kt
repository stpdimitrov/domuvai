package zues.app.agent.internal

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import zues.app.agent.ProcessingMode
import zues.app.policy.Login
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** One recorded processing mode of an entrance, as kept. */
data class RecordedMode(
    val id: UUID, val mode: ProcessingMode, val inForceFrom: LocalDate, val reason: String,
    val byIssuer: String, val bySubject: String, val role: String, val recordedAt: Instant,
)

/**
 * agent.processing_mode_log (migration V202612270723) — the entrance's dated processing mode, written and read as
 * `domuvai_agent` in the connection's scope (PM-AI-008), added and never changed (PM-SEC-004).
 */
@Repository
class ProcessingModeLog(private val jdbc: JdbcClient, transactions: PlatformTransactionManager, private val clock: Clock) {
    private val tx = TransactionTemplate(transactions)

    @Suppress("UNCHECKED_CAST")
    private fun <T> asAgent(work: () -> T): T = tx.execute {
        jdbc.sql("SET LOCAL ROLE ${CapabilityClassLog.AGENT_ROLE}").update()   // Rule: PM-AI-008 — the agent's own role
        work()
    } as T

    // Rule: PM-AI-013, PM-SEC-004
    fun record(entranceId: UUID, mode: ProcessingMode, inForceFrom: LocalDate, reason: String, by: Login, role: String): UUID {
        val id = UUID.randomUUID()
        asAgent {
            jdbc.sql(
                """INSERT INTO agent.processing_mode_log (id, entrance_id, mode, in_force_from, reason, by_issuer, by_subject, role, recorded_at, law_version, engine_version)
                   VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            ).params(id, entranceId, mode.name, inForceFrom, reason, by.issuer, by.subject, role, Timestamp.from(clock.instant()), CATALOGUE_VERSION, ENGINE_VERSION).update()
        }
        return id
    }

    /** The row in force on [on]: the latest from on or before it, the later of one day's; none recorded, null. */
    // Rule: PM-AI-013
    fun recorded(entranceId: UUID, on: LocalDate): ProcessingMode? = asAgent {
        jdbc.sql(
            """SELECT mode FROM agent.processing_mode_log WHERE entrance_id = ? AND in_force_from <= ?
               ORDER BY in_force_from DESC, seq DESC LIMIT 1""",
        ).params(entranceId, on).query(String::class.java).optional().map { ProcessingMode.valueOf(it) }.orElse(null)
    }

    /** Every record of the entrance, in the order recorded. */
    // Rule: PM-AI-013, PM-SEC-004
    fun history(entranceId: UUID): List<RecordedMode> = asAgent {
        jdbc.sql(
            "SELECT id, mode, in_force_from, reason, by_issuer, by_subject, role, recorded_at FROM agent.processing_mode_log WHERE entrance_id = ? ORDER BY seq",
        ).params(entranceId).query { rs, _ ->
            RecordedMode(
                rs.getObject("id", UUID::class.java), ProcessingMode.valueOf(rs.getString("mode")), rs.getObject("in_force_from", LocalDate::class.java),
                rs.getString("reason"), rs.getString("by_issuer"), rs.getString("by_subject"), rs.getString("role"), rs.getTimestamp("recorded_at").toInstant(),
            )
        }.list()
    }
}
