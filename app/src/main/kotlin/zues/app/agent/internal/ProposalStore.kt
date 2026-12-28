package zues.app.agent.internal

import org.springframework.context.ApplicationEventPublisher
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
import zues.app.agent.Capability
import zues.app.agent.CapabilityRequest
import zues.app.agent.Grounding
import zues.app.agent.Output
import zues.app.agent.ProposalCreated
import zues.app.agent.Proposals
import zues.app.agent.RequestingSubject
import zues.app.agent.StoredProposal
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.security.MessageDigest
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Clock
import java.util.UUID

/** The one write of a proposal. Only [zues.app.agent.CapabilityDispatcher] calls it (AgentBoundaryTest). */
fun interface ProposalWriter {
    fun write(request: CapabilityRequest, proposal: Output.Proposal): UUID
}

/**
 * A draft's exact content, which can name the owners and officers it addresses: personal data the register marks
 * (PM-SEC-005), stored sealed under the entrance's key (PM-SEC-010). Its hash is kept keyed (PM-SEC-010, #1411).
 */
internal val CONTENT = PersonalField("agent.proposal.content")

/** SHA-256 of the exact UTF-8 bytes, lower-case hex — the database checks the same of every row it keeps. */
fun sha256Hex(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

/**
 * The hash a new row keeps of [text]: keyed under the key version that sealed it ([sealed]), over the text's SHA-256 —
 * the blind index trims its value, and the hash is of the exact bytes. Once the entrance's key is destroyed, a guessed
 * text confirms against nothing; while it stands, the hash still proves the exact content (PM-AI-002, PM-AI-007).
 */
// Rule: PM-SEC-010
internal fun keyedHash(cipher: FieldCipher, entranceId: UUID, field: PersonalField, text: String, sealed: ByteArray): String =
    cipher.indexAs(entranceId, field, sha256Hex(text), sealed).joinToString("") { "%02x".format(it) }

/** The one-off sealing runs in a SYSTEM scope only: under any other no key is used and no row is touched. */
// Rule: PM-SEC-010
internal fun inSystemScope(what: String) =
    check(EntranceScope.current() is EntranceScope.System) { "$what is sealed in a SYSTEM scope only; nothing is sealed" }

/**
 * A row hashed before the hashes were keyed keeps them: it is append-only (PM-SEC-004), so the one-off sealing names it
 * once in agent.unkeyed_hash_log — its id, never a value. A second run adds none.
 */
// Rule: PM-SEC-010
// Rule: PM-SEC-004
internal fun keepUnkeyed(jdbc: JdbcTemplate, what: String, rows: String) {
    jdbc.update(
        """INSERT INTO agent.unkeyed_hash_log (id, run_id, run_at, entrance_id, what, row_id)
           SELECT gen_random_uuid(), ?, now(), entrance_id, ?, id FROM $rows
           ON CONFLICT (what, row_id) DO NOTHING""",
        UUID.randomUUID(), what,
    )
}

/**
 * agent.proposal (migration V202612270029) — written as `domuvai_agent`, in the asking person's one entrance, with
 * [ProposalCreated] raised in the same transaction (the outbox); read as the connection's own scope, so row-level
 * security, not this code, decides which proposals a caller can see.
 */
@Repository
class ProposalStore(
    private val jdbc: JdbcClient,
    transactions: PlatformTransactionManager,
    private val events: ApplicationEventPublisher,
    private val clock: Clock,
    private val cipher: FieldCipher,
) : ProposalWriter, Proposals {
    private val tx = TransactionTemplate(transactions)

    // Rule: PM-AI-002, PM-AI-005, PM-AI-006, PM-SEC-004 — the exact content and its hash, its grounding, under the asking
    // person's subject; added once, never changed
    override fun write(request: CapabilityRequest, proposal: Output.Proposal): UUID {
        val id = UUID.randomUUID()
        val basis = proposal.grounding.canonical()
        val basisHash = sha256Hex(basis)
        tx.executeWithoutResult {
            // Rule: PM-SEC-010 — sealed under the entrance's key before the agent's role, which reads no key; its hash keyed
            val contentSealed = cipher.seal(request.entranceId, CONTENT, proposal.text)
            val contentHash = keyedHash(cipher, request.entranceId, CONTENT, proposal.text, contentSealed)
            jdbc.sql("SET LOCAL ROLE ${CapabilityClassLog.AGENT_ROLE}").update()   // Rule: PM-AI-008 — the agent's own role
            jdbc.sql(
                """INSERT INTO agent.proposal (id, entrance_id, capability, target_kind, content_sealed, content_hash, basis, basis_hash,
                     law_version, engine_version, requested_by_issuer, requested_by_subject, created_at, hash_keyed)
                   VALUES (?, ?, ?, ?, ?, ?, ?::json, ?, ?, ?, ?, ?, ?, true)""",
            ).params(
                id, request.entranceId, request.capability.name, proposal.targetKind, contentSealed, contentHash, basis, basisHash,
                CATALOGUE_VERSION, ENGINE_VERSION, request.onBehalfOf.issuer, request.onBehalfOf.subject, Timestamp.from(clock.instant()),
            ).update()
            // back to the scope's role for the rest of the transaction: the outbox row is the application's, not the agent's
            jdbc.sql("SELECT set_config('role', ?, true)").param(EntranceScope.current().role).query(String::class.java).single()
            events.publishEvent(ProposalCreated(id, request.entranceId, request.capability, proposal.targetKind, contentHash, basisHash, ENGINE_VERSION, hashKeyed = true))
        }
        return id
    }

    // Rule: PM-AI-006 — within the asking scope: another entrance's proposal is not there to be read
    override fun find(proposalId: UUID): StoredProposal? =
        jdbc.sql("$SELECT WHERE id = ?").param(proposalId).query { rs, _ -> stored(rs) }.optional().orElse(null)

    // Rule: PM-AI-005, PM-AI-006 — by a record the basis cites, within the asking scope
    override fun citing(entranceId: UUID, targetKind: String, sourceId: UUID): List<StoredProposal> =
        jdbc.sql(
            """$SELECT WHERE entrance_id = ? AND target_kind = ?
                 AND EXISTS (SELECT 1 FROM json_array_elements_text(basis -> 'sources') AS cited (id) WHERE cited.id = ?)""",
        ).params(entranceId, targetKind, sourceId.toString()).query { rs, _ -> stored(rs) }.list()

    // Rule: PM-SEC-010, PM-AI-002 — opened under the row's entrance's key, and read only if it is the content its hash is of:
    // a keyed hash under the key version that sealed it, an older row's the plain SHA-256. The port answers the plain one.
    private fun stored(rs: ResultSet): StoredProposal {
        val basis = rs.getString("basis")
        val id = rs.getObject("id", UUID::class.java)
        val entranceId = rs.getObject("entrance_id", UUID::class.java)
        val sealed: ByteArray? = rs.getBytes("content_sealed")
        val content = rs.getString("content") ?: cipher.open(entranceId, CONTENT, checkNotNull(sealed))
        val sha = sha256Hex(content)
        val kept = if (rs.getBoolean("hash_keyed")) keyedHash(cipher, entranceId, CONTENT, content, checkNotNull(sealed)) else sha
        check(kept == rs.getString("content_hash")) { "proposal $id does not open to the content its hash is of; it is not read" }
        return StoredProposal(
            id = id,
            entranceId = entranceId,
            capability = Capability.valueOf(rs.getString("capability")),
            targetKind = rs.getString("target_kind"),
            content = content,
            contentHash = sha,
            grounding = Grounding(ids(basis, "sources").map(UUID::fromString), ids(basis, "rules")),
            requestedBy = RequestingSubject(rs.getString("requested_by_issuer"), rs.getString("requested_by_subject")),
            createdAt = rs.getTimestamp("created_at").toInstant(),
            basisHash = rs.getString("basis_hash"),
            lawVersion = rs.getString("law_version"),
            engineVersion = rs.getString("engine_version"),
        )
    }

    /** The quoted ids of one array of the basis as stored — uuids and rule ids, which hold no quote or comma. */
    private fun ids(basis: String, key: String): List<String> =
        Regex("\"$key\"\\s*:\\s*\\[([^\\]]*)]").find(basis)!!.groupValues[1].split(',').map { it.trim().trim('"') }.filter { it.isNotEmpty() }

    private companion object {
        const val SELECT = """SELECT id, entrance_id, capability, target_kind, content, content_sealed, content_hash, hash_keyed, basis::text AS basis, basis_hash,
              law_version, engine_version, requested_by_issuer, requested_by_subject, created_at FROM agent.proposal"""
    }
}

/**
 * The drafts written in plaintext before the field cipher (PM-SEC-010, ADR-017 §2.3), sealed in place by the one-off
 * `DOMUVAI_SEAL_EXISTING=1` command under their own entrance's key, opened again to prove it, the plaintext emptied —
 * the one change the table's trigger lets through, once. The content hash is left as it was (PM-AI-002), unkeyed, and the
 * row is named in agent.unkeyed_hash_log.
 */
@Component
class ProposalsToSeal(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : PlaintextToSeal {
    override val what = "agent.proposal (content)"

    private class Plain(val id: UUID, val entranceId: UUID, val content: String)

    // Rule: PM-SEC-010, PM-SEC-004
    @Transactional
    override fun sealExisting(): Int {
        inSystemScope(what)
        val plain = jdbc.query(
            "SELECT id, entrance_id, content FROM agent.proposal WHERE content IS NOT NULL ORDER BY created_at, id FOR UPDATE",
            RowMapper { rs, _ -> Plain(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getString(3)) },
        )
        plain.forEach { row ->
            val updated = jdbc.update(
                "UPDATE agent.proposal SET content = NULL, content_sealed = ? WHERE id = ? AND content_sealed IS NULL",
                sealed(row.entranceId, CONTENT, row.content), row.id,
            )
            // a row the table's trigger let nothing through for stops the command, and the transaction rolls every row back
            check(updated == 1) { "the proposal ${row.id} was not sealed: the table let no change through; nothing is sealed" }
        }
        keepUnkeyed(jdbc, "agent.proposal.content_hash", "agent.proposal WHERE NOT hash_keyed")
        return plain.size
    }

    /** Sealed, and opened again before the plaintext is let go: a value that does not round-trip stops the command. */
    private fun sealed(entranceId: UUID, field: PersonalField, plaintext: String): ByteArray = cipher.seal(entranceId, field, plaintext).also {
        check(cipher.open(entranceId, field, it) == plaintext) { "a sealed draft of entrance $entranceId does not open to what was sealed; nothing is emptied" }
    }
}
