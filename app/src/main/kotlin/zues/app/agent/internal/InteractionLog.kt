package zues.app.agent.internal

import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import zues.app.EntranceScope
import zues.app.agent.CapabilityClass
import zues.app.agent.CapabilityRequest
import zues.app.agent.Dispatched
import zues.app.agent.Grounding
import zues.app.agent.ModelIdentity
import zues.app.agent.Output
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.sql.Timestamp
import java.time.Clock
import java.time.Period
import java.util.UUID

/** PASSED and BLOCKED are the guard's; NOT_RUN — no output to judge: refused before the handler, or it had nothing. */
enum class Verdict { PASSED, BLOCKED, NOT_RUN }

/** One dispatch, as agent.interaction keeps it (ADR-016 §2.7). [released] is what left the module for the person. */
data class Interaction(
    val request: CapabilityRequest,
    val cls: CapabilityClass,
    val prompt: String?,
    /** The model's reply exactly as it came, before the handler made anything of it. */
    val reply: String?,
    /** The entrance's records the handler retrieved for it, cited or not. */
    val retrieved: List<UUID>,
    val model: ModelIdentity,
    val output: Output?,
    val verdict: Verdict,
    val reason: String?,
    val released: String?,
    val proposalId: UUID?,
    /** What the person asked, as the log keeps it — minimised (PM-AI-013). */
    val question: String? = request.input.takeIf { it.isNotBlank() },
    /** The hash of the interaction's token map; the map itself is kept nowhere (PM-AI-013). */
    val tokenMapHash: String? = null,
)

/** One transaction around a dispatch and its evidence; joined by the proposal's write. */
fun interface Atomically {
    fun run(work: () -> Dispatched): Dispatched
}

/** The one write of an interaction. Only [zues.app.agent.CapabilityDispatcher] calls it. */
fun interface InteractionWriter {
    /** In the dispatch's transaction. */
    fun write(interaction: Interaction): UUID
    /** In a transaction of its own, whatever becomes of the caller's: a failure's row, or a refusal's out of scope. */
    fun writeApart(interaction: Interaction): UUID = write(interaction)
}

/**
 * agent.interaction (migration V202612270145) — written as `domuvai_agent` in the asking person's one entrance; read
 * as the connection's own scope. Nothing deletes a row: how long one is kept is configuration with no default,
 * `domuvai.agent.interaction-retention` (an ISO period), unset until counsel answers ADR-016 §7.2 — TODO(legal): PM-AI-007.
 */
@Repository
class InteractionLog(
    private val jdbc: JdbcClient,
    transactions: PlatformTransactionManager,
    private val clock: Clock,
    @Value("\${domuvai.agent.interaction-retention:}") retention: String,
) : InteractionWriter {
    private val tx = TransactionTemplate(transactions)
    private val apart = TransactionTemplate(transactions).apply { propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW }

    /** Null while unset: every row is kept. TODO(legal): PM-AI-007 */
    val retention: Period? = retention.takeIf { it.isNotBlank() }?.let(Period::parse)

    // Rule: PM-AI-007, PM-SEC-004 — the prompt, sources, model and catalogue versions and output of every dispatch; added once
    override fun write(interaction: Interaction): UUID = insert(tx, interaction)

    override fun writeApart(interaction: Interaction): UUID = insert(apart, interaction)

    private fun insert(tx: TransactionTemplate, interaction: Interaction): UUID {
        val id = UUID.randomUUID()
        val basis = (interaction.output?.grounding ?: Grounding(emptyList(), emptyList())).canonical()
        val r = interaction.request
        val question = interaction.question   // what the person asked, kept whether or not a model saw it
        tx.executeWithoutResult {
            jdbc.sql("SET LOCAL ROLE ${CapabilityClassLog.AGENT_ROLE}").update()   // Rule: PM-AI-008 — the agent's own role
            jdbc.sql(
                """INSERT INTO agent.interaction (id, entrance_id, requested_by_issuer, requested_by_subject, capability, cls, prompt,
                     prompt_hash, reply, reply_hash, retrieved, basis, basis_hash, model_provider, model_id, model_version, law_version, engine_version, output,
                     output_hash, verdict, reason, released, proposal_id, created_at, question, question_hash, token_map_hash)
                   VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::json, ?::json, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            ).params(
                id, r.entranceId, r.onBehalfOf.issuer, r.onBehalfOf.subject, r.capability.name, interaction.cls.name, interaction.prompt,
                interaction.prompt?.let(::sha256Hex), interaction.reply, interaction.reply?.let(::sha256Hex),
                interaction.retrieved.joinToString(",", "[", "]") { "\"$it\"" }, basis, sha256Hex(basis), interaction.model.provider, interaction.model.modelId,
                interaction.model.version, CATALOGUE_VERSION, ENGINE_VERSION, interaction.output?.text, interaction.output?.text?.let(::sha256Hex),
                interaction.verdict.name, interaction.reason, interaction.released, interaction.proposalId, Timestamp.from(clock.instant()),
                question, question?.let(::sha256Hex), interaction.tokenMapHash,
            ).update()
            // back to the scope's role: the dispatch's transaction may go on (ProposalStore does the same)
            jdbc.sql("SELECT set_config('role', ?, true)").param(EntranceScope.current().role).query(String::class.java).single()
        }
        return id
    }
}
