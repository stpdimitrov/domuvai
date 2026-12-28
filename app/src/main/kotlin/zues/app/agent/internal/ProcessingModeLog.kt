package zues.app.agent.internal

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import zues.app.EntranceScope
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.PlaintextToSeal
import zues.app.agent.ProcessingMode
import zues.app.policy.Login
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * The reason a manager gives for an entrance's mode is free text that can name a person (a decision's proposer, an
 * objecting owner): personal data the register marks (PM-SEC-005), stored sealed under the entrance's key (PM-SEC-010).
 */
internal val MODE_REASON = PersonalField("agent.processing_mode_log.reason")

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
class ProcessingModeLog(private val jdbc: JdbcClient, transactions: PlatformTransactionManager, private val clock: Clock, private val cipher: FieldCipher) {
    private val tx = TransactionTemplate(transactions)

    @Suppress("UNCHECKED_CAST")
    private fun <T> asAgent(work: () -> T): T = tx.execute {
        jdbc.sql("SET LOCAL ROLE ${CapabilityClassLog.AGENT_ROLE}").update()   // Rule: PM-AI-008 — the agent's own role
        work().also {
            // back to the scope's role, which alone reads the entrance's key, should the caller's transaction go on
            jdbc.sql("SELECT set_config('role', ?, true)").param(EntranceScope.current().role).query(String::class.java).single()
        }
    } as T

    // Rule: PM-AI-013, PM-SEC-004
    fun record(entranceId: UUID, mode: ProcessingMode, inForceFrom: LocalDate, reason: String, by: Login, role: String): UUID {
        val id = UUID.randomUUID()
        // Rule: PM-SEC-010 — sealed under the entrance's key before the agent's role, which reads no key
        val reasonSealed = cipher.seal(entranceId, MODE_REASON, reason)
        asAgent {
            jdbc.sql(
                """INSERT INTO agent.processing_mode_log (id, entrance_id, mode, in_force_from, reason_sealed, by_issuer, by_subject, role, recorded_at, law_version, engine_version)
                   VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            ).params(id, entranceId, mode.name, inForceFrom, reasonSealed, by.issuer, by.subject, role, Timestamp.from(clock.instant()), CATALOGUE_VERSION, ENGINE_VERSION).update()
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
            "SELECT id, mode, in_force_from, reason, reason_sealed, by_issuer, by_subject, role, recorded_at FROM agent.processing_mode_log WHERE entrance_id = ? ORDER BY seq",
        ).params(entranceId).query { rs, _ ->
            RecordedMode(
                rs.getObject("id", UUID::class.java), ProcessingMode.valueOf(rs.getString("mode")), rs.getObject("in_force_from", LocalDate::class.java),
                rs.getString("reason") ?: "", rs.getString("by_issuer"), rs.getString("by_subject"), rs.getString("role"), rs.getTimestamp("recorded_at").toInstant(),
            ) to rs.getBytes("reason_sealed")
        }.list()
    }.map { (row, sealed) -> sealed?.let { row.copy(reason = cipher.open(entranceId, MODE_REASON, it)) } ?: row }   // Rule: PM-SEC-010 — opened in the scope's role
}

/**
 * The reasons written in plaintext before the field cipher (PM-SEC-010, ADR-017 §2.3), sealed in place by the one-off
 * `DOMUVAI_SEAL_EXISTING=1` command under their own entrance's key, opened again to prove it, the plaintext emptied —
 * the one change the table's trigger lets through, once. A second run finds none.
 */
@Component
class ModeReasonsToSeal(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : PlaintextToSeal {
    override val what = "agent.processing_mode_log (reason)"

    private class Plain(val id: UUID, val entranceId: UUID, val reason: String)

    // Rule: PM-SEC-010, PM-SEC-004
    @Transactional
    override fun sealExisting(): Int {
        inSystemScope(what)
        val plain = jdbc.query(
            "SELECT id, entrance_id, reason FROM agent.processing_mode_log WHERE reason IS NOT NULL ORDER BY seq FOR UPDATE",
            RowMapper { rs, _ -> Plain(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getString(3)) },
        )
        plain.forEach { row ->
            val updated = jdbc.update(
                "UPDATE agent.processing_mode_log SET reason = NULL, reason_sealed = ? WHERE id = ? AND reason_sealed IS NULL",
                sealed(row.entranceId, MODE_REASON, row.reason), row.id,
            )
            // a row the table's trigger let nothing through for stops the command, and the transaction rolls every row back
            check(updated == 1) { "the processing mode ${row.id} was not sealed: the table let no change through; nothing is sealed" }
        }
        return plain.size
    }

    /** Sealed, and opened again before the plaintext is let go: a value that does not round-trip stops the command. */
    private fun sealed(entranceId: UUID, field: PersonalField, plaintext: String): ByteArray = cipher.seal(entranceId, field, plaintext).also {
        check(cipher.open(entranceId, field, it) == plaintext) { "a sealed ${field.qualified} of entrance $entranceId does not open to what was sealed; nothing is emptied" }
    }
}
