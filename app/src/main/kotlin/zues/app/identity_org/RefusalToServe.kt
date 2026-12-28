package zues.app.identity_org

import org.springframework.beans.factory.annotation.Value
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.PlaintextToSeal
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/** The statutory grounds on which a refusal to serve on the board is recorded (Rule: PM-GOV-009, чл. 20 ЗУЕС) — and no other. */
// Rule: PM-GOV-009
enum class RefusalGround { LASTING_ILLNESS, PROLONGED_ABSENCE }

/**
 * A refusal to serve on the board to record, as the protocol gives it. [reason] is text, so that a ground that is none
 * of the statute's is told in words naming the rule, not as a parse error. Each field may be missing: what is missing
 * is said only to whoever may record.
 */
data class RecordRefusal(val partyId: UUID? = null, val on: LocalDate? = null, val protocolRef: String? = null, val reason: String? = null)

/** No ground, or a ground that is not the statute's: the refusal is not recorded (PM-GOV-009). */
class RefusalGroundUnlawful(message: String) : RuntimeException(message)

/** A refusal to serve recorded: who refused, on which day, on which ground, from which protocol, and when it was recorded. */
data class BoardServiceRefusal(val refusalId: UUID, val partyId: UUID, val on: LocalDate, val protocolRef: String, val reason: RefusalGround, val recordedAt: Instant)

/**
 * The ground of a named person's refusal can say they are ill: health data the register marks (PM-SEC-005), stored only
 * sealed under the entrance's key (PM-SEC-010), padded to one width so its length does not say which ground it is.
 */
internal val REFUSAL_REASON = PersonalField("identity_org.board_service_refusal.reason")
internal const val GROUND_WIDTH = 20

/** This module's own table of refusals to serve, added to and read. [RefusalToServe] is its only writer. */
@Repository
class RefusalStore(private val jdbc: JdbcClient, private val cipher: FieldCipher) {

    // Rule: PM-GOV-009
    fun add(entranceId: UUID, refusal: BoardServiceRefusal, by: Login?) {
        // Rule: PM-SEC-010 — the ground is stored only sealed
        jdbc.sql("INSERT INTO identity_org.board_service_refusal (id, entrance_id, party_id, on_day, protocol_ref, reason_sealed, by_issuer, by_subject, at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
            .params(refusal.refusalId, entranceId, refusal.partyId, refusal.on, refusal.protocolRef, cipher.seal(entranceId, REFUSAL_REASON, refusal.reason.name.padEnd(GROUND_WIDTH)), by?.issuer, by?.subject, Timestamp.from(refusal.recordedAt))
            .update()
    }

    /** Every refusal of the entrance, the earliest day first. */
    fun ofEntrance(entranceId: UUID): List<BoardServiceRefusal> =
        jdbc.sql("SELECT id, party_id, on_day, protocol_ref, reason, reason_sealed, at FROM identity_org.board_service_refusal WHERE entrance_id = ? ORDER BY on_day, at, id")
            .param(entranceId)
            .query { rs, _ ->
                // Rule: PM-SEC-010 — opened under the row's own entrance; a row not yet sealed is read as it stands
                val ground = rs.getBytes("reason_sealed")?.let { cipher.open(entranceId, REFUSAL_REASON, it).trimEnd() } ?: rs.getString("reason")
                BoardServiceRefusal(
                    rs.getObject("id", UUID::class.java), rs.getObject("party_id", UUID::class.java), rs.getObject("on_day", LocalDate::class.java),
                    rs.getString("protocol_ref"), RefusalGround.valueOf(ground), rs.getTimestamp("at").toInstant(),
                )
            }.list()
}

/**
 * Refusals to serve on the board (Rule: PM-GOV-009): recorded by whoever records the entrance's mandates — the
 * deployment's administrator, by the same policy line — and read by whoever reads them. The policy decides, as at
 * today in Sofia, before anything else is looked at; a refused caller learns nothing else, and a signed-in attempt is
 * an entry in the mandates' record (PM-SEC-004). A refusal is recorded only on a statutory ground: no ground, or any
 * other, and nothing is stored. Whether the GA accepts it is not said here. With sign-in switched off in so many words
 * a refusal is recorded naming nobody, as a mandate is (#429).
 */
@Service
class RefusalToServe(
    private val refusals: RefusalStore,
    private val policy: Policy,
    private val acts: MandateActLog,
    private val clock: Clock,
    @Value("\${domuvai.auth.mode:}") mode: String = "",
) {
    private val open = mode.trim().equals("off", ignoreCase = true)

    // Rule: PM-GOV-009
    // Rule: PM-SEC-001
    // Rule: PM-SEC-004
    @Transactional
    fun record(by: Asking, entranceId: UUID, request: RecordRefusal): MandateAnswer<BoardServiceRefusal> {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        if (!(open && by.login == null && by.party == null)) {
            val decision = policy.decide(by, Action.RECORD_MANDATE, Resource.OfEntrance(entranceId), today)
            if (!decision.allowed || by.login == null) {
                by.login?.let { acts.record(MandateAct("RECORD_REFUSED", entranceId, it, GOVERNED_BY, partyId = request.partyId, onDay = request.on)) }
                return MandateAnswer.Refused(GOVERNED_BY)
            }
        }
        val ground = groundOf(request.reason)
        val party = requireNotNull(request.partyId) { "the party who refused to serve is required" }
        val day = requireNotNull(request.on?.takeIf { it.year in 1900..2999 }) { "the day of the refusal is required" }
        require(!day.isAfter(today)) { "the day of the refusal is not in the future" }
        val protocol = request.protocolRef.orEmpty().filterNot { it.isISOControl() }.trim()
        require(protocol.isNotEmpty() && protocol.length <= PROTOCOL_REF_MAX) { "the protocol that took note of the refusal is required, in at most $PROTOCOL_REF_MAX characters" }
        val refusal = BoardServiceRefusal(UUID.randomUUID(), party, day, protocol, ground, clock.instant().truncatedTo(ChronoUnit.MICROS))
        try {
            refusals.add(entranceId, refusal, by.login)
        } catch (e: DataIntegrityViolationException) {
            val cause = e.rootCause as? SQLException
            if (cause?.sqlState == FOREIGN_KEY_VIOLATION && "entrance_id" in cause.message.orEmpty()) throw NoSuchElementException("no entrance $entranceId")
            if (cause?.sqlState == FOREIGN_KEY_VIOLATION && "party_id" in cause.message.orEmpty()) throw IllegalArgumentException("no party $party is registered")
            throw e
        }
        return MandateAnswer.Done(refusal)
    }

    /** The entrance's refusals, the earliest first — for whoever reads its mandates. */
    // Rule: PM-GOV-009
    // Rule: PM-SEC-001
    fun read(by: Asking, entranceId: UUID): MandateAnswer<List<BoardServiceRefusal>> {
        val decision = policy.decide(by, Action.READ_MANDATES, Resource.OfEntrance(entranceId), LocalDate.parse(toSofiaDate(clock.instant())))
        if (!decision.allowed) return MandateAnswer.Refused(decision.ruleId)
        return MandateAnswer.Done(refusals.ofEntrance(entranceId))
    }

    /** The statutory ground, required — anything else is no ground, and the caller's error naming the rule. */
    // Rule: PM-GOV-009
    private fun groundOf(given: String?): RefusalGround =
        RefusalGround.entries.firstOrNull { it.name == given?.trim() }
            ?: throw RefusalGroundUnlawful("a refusal to serve on the board is recorded only on a statutory ground: reason is one of ${RefusalGround.entries.joinToString()} (PM-GOV-009)")

    private companion object {
        val GOVERNED_BY = Action.RECORD_MANDATE.governedBy
        const val FOREIGN_KEY_VIOLATION = "23503"
    }
}

/**
 * The grounds written in plaintext before the field cipher (PM-SEC-010, ADR-017 §2.3), sealed in place by the one-off
 * `DOMUVAI_SEAL_EXISTING=1` command under their own entrance's key, opened again to prove it, the plaintext emptied —
 * the one change the table's trigger lets through, once. A second run finds none.
 */
@Component
class RefusalReasonsToSeal(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : PlaintextToSeal {
    override val what = "identity_org.board_service_refusal (reason)"

    private class Plain(val id: UUID, val entranceId: UUID, val reason: String)

    // Rule: PM-SEC-010, PM-SEC-004
    @Transactional
    override fun sealExisting(): Int {
        val plain = jdbc.query(
            "SELECT id, entrance_id, reason FROM identity_org.board_service_refusal WHERE reason IS NOT NULL ORDER BY id FOR UPDATE",
            RowMapper { rs, _ -> Plain(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getString(3)) },
        )
        plain.forEach { row ->
            val updated = jdbc.update(
                "UPDATE identity_org.board_service_refusal SET reason = NULL, reason_sealed = ? WHERE id = ? AND reason_sealed IS NULL",
                sealed(row.entranceId, REFUSAL_REASON, row.reason.padEnd(GROUND_WIDTH)), row.id,
            )
            // a row the table's trigger let nothing through for stops the command, and the transaction rolls every row back
            check(updated == 1) { "the refusal ${row.id} was not sealed: the table let no change through; nothing is sealed" }
        }
        return plain.size
    }

    /** Sealed, and opened again before the plaintext is let go: a value that does not round-trip stops the command. */
    private fun sealed(entranceId: UUID, field: PersonalField, plaintext: String): ByteArray = cipher.seal(entranceId, field, plaintext).also {
        check(cipher.open(entranceId, field, it) == plaintext) { "a sealed ${field.qualified} of entrance $entranceId does not open to what was sealed; nothing is emptied" }
    }
}
