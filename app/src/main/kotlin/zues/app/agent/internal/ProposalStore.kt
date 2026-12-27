package zues.app.agent.internal

import org.springframework.context.ApplicationEventPublisher
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import zues.app.EntranceScope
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

/** SHA-256 of the exact UTF-8 bytes, lower-case hex — the database checks the same of every row it keeps. */
fun sha256Hex(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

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
) : ProposalWriter, Proposals {
    private val tx = TransactionTemplate(transactions)

    // Rule: PM-AI-002, PM-AI-005, PM-AI-006, PM-SEC-004 — the exact content and its hash, its grounding, under the asking
    // person's subject; added once, never changed
    override fun write(request: CapabilityRequest, proposal: Output.Proposal): UUID {
        val id = UUID.randomUUID()
        val basis = proposal.grounding.canonical()
        val basisHash = sha256Hex(basis)
        val contentHash = sha256Hex(proposal.text)
        tx.executeWithoutResult {
            jdbc.sql("SET LOCAL ROLE ${CapabilityClassLog.AGENT_ROLE}").update()   // Rule: PM-AI-008 — the agent's own role
            jdbc.sql(
                """INSERT INTO agent.proposal (id, entrance_id, capability, target_kind, content, content_hash, basis, basis_hash,
                     law_version, engine_version, requested_by_issuer, requested_by_subject, created_at)
                   VALUES (?, ?, ?, ?, ?, ?, ?::json, ?, ?, ?, ?, ?, ?)""",
            ).params(
                id, request.entranceId, request.capability.name, proposal.targetKind, proposal.text, contentHash, basis, basisHash,
                CATALOGUE_VERSION, ENGINE_VERSION, request.onBehalfOf.issuer, request.onBehalfOf.subject, Timestamp.from(clock.instant()),
            ).update()
            // back to the scope's role for the rest of the transaction: the outbox row is the application's, not the agent's
            jdbc.sql("SELECT set_config('role', ?, true)").param(EntranceScope.current().role).query(String::class.java).single()
            events.publishEvent(ProposalCreated(id, request.entranceId, request.capability, proposal.targetKind, contentHash, basisHash, ENGINE_VERSION))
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

    private fun stored(rs: ResultSet): StoredProposal {
        val basis = rs.getString("basis")
        return StoredProposal(
            id = rs.getObject("id", UUID::class.java),
            entranceId = rs.getObject("entrance_id", UUID::class.java),
            capability = Capability.valueOf(rs.getString("capability")),
            targetKind = rs.getString("target_kind"),
            content = rs.getString("content"),
            contentHash = rs.getString("content_hash"),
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
        const val SELECT = """SELECT id, entrance_id, capability, target_kind, content, content_hash, basis::text AS basis, basis_hash,
              law_version, engine_version, requested_by_issuer, requested_by_subject, created_at FROM agent.proposal"""
    }
}
