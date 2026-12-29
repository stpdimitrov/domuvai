package zues.app.agent.internal

import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import zues.app.EntranceScope
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.PlaintextToSeal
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
import java.time.Instant
import java.time.Period
import java.util.UUID

private val UUID_IN_JSON = Regex("[0-9a-fA-F-]{36}")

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

/**
 * What an interaction keeps of a person's words and of what was said back: personal data the register marks (PM-SEC-005),
 * each stored sealed under the entrance's key (PM-SEC-010). Its hash is keyed under the key version that sealed it (#1411),
 * so the evidence still proves what was asked and answered once opened (PM-AI-007), and a guess confirms nothing without the key.
 */
internal val PROMPT = PersonalField("agent.interaction.prompt")
internal val QUESTION = PersonalField("agent.interaction.question")
internal val REPLY = PersonalField("agent.interaction.reply")
internal val OUTPUT = PersonalField("agent.interaction.output")
internal val RELEASED = PersonalField("agent.interaction.released")

/** An interaction's words as a reviewer reads them, opened through the cipher and each checked against its kept hash. */
data class InteractionText(val question: String?, val prompt: String?, val reply: String?, val output: String?, val released: String?)

/** What an interaction was made from, as the log stores it beside its words; [basis] is the JSON bytes as written. */
data class InteractionProvenance(
    val retrieved: List<UUID>, val modelProvider: String, val modelId: String, val modelVersion: String,
    val basis: String, val basisHash: String, val lawVersion: String, val engineVersion: String,
)

/** Who released an interaction's output, when, the owning module's record of it, and whether the text was changed. */
data class InteractionRelease(
    val releaseRef: String, val releasedByIssuer: String, val releasedBySubject: String, val releasedAt: Instant,
    val contentHash: String, val corrected: Boolean, val contentHashKeyed: Boolean,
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
    private val cipher: FieldCipher,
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
        // Rule: PM-SEC-010 — no key outside the work's scope is used: a refusal out of its one entrance (PM-AI-006) keeps
        // the question only where its scope holds that entrance; otherwise its unkeyed hash alone, which needs no key (PM-AI-007),
        // and the table's trigger names that row in agent.unkeyed_hash_log as it is added
        val question = interaction.question.takeIf { keyInScope(r.entranceId) }   // what the person asked, model or not
        val prompt = interaction.prompt
        val reply = interaction.reply
        val output = interaction.output?.text
        val released = interaction.released
        tx.executeWithoutResult {
            // Rule: PM-SEC-010 — sealed under the entrance's key before the agent's role, which reads no key
            val promptSealed = prompt?.let { cipher.seal(r.entranceId, PROMPT, it) }
            val questionSealed = question?.let { cipher.seal(r.entranceId, QUESTION, it) }
            val replySealed = reply?.let { cipher.seal(r.entranceId, REPLY, it) }
            val outputSealed = output?.let { cipher.seal(r.entranceId, OUTPUT, it) }
            val releasedSealed = released?.let { cipher.seal(r.entranceId, RELEASED, it) }
            // Rule: PM-SEC-010 — each hash keyed under the key version that sealed its text (#1411)
            fun keyed(text: String?, field: PersonalField, sealed: ByteArray?) = text?.let { keyedHash(cipher, r.entranceId, field, it, checkNotNull(sealed)) }
            val questionHash = keyed(question, QUESTION, questionSealed) ?: interaction.question?.let(::sha256Hex)
            val hashesKeyed = interaction.question == null || questionSealed != null
            jdbc.sql("SET LOCAL ROLE ${CapabilityClassLog.AGENT_ROLE}").update()   // Rule: PM-AI-008 — the agent's own role
            jdbc.sql(
                """INSERT INTO agent.interaction (id, entrance_id, requested_by_issuer, requested_by_subject, capability, cls, prompt_sealed,
                     prompt_hash, reply_sealed, reply_hash, retrieved, basis, basis_hash, model_provider, model_id, model_version, law_version, engine_version, output_sealed,
                     output_hash, verdict, reason, released_sealed, released_hash, proposal_id, created_at, question_sealed, question_hash, token_map_hash, hashes_keyed)
                   VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::json, ?::json, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            ).params(
                id, r.entranceId, r.onBehalfOf.issuer, r.onBehalfOf.subject, r.capability.name, interaction.cls.name, promptSealed,
                keyed(prompt, PROMPT, promptSealed), replySealed, keyed(reply, REPLY, replySealed),
                interaction.retrieved.joinToString(",", "[", "]") { "\"$it\"" }, basis, sha256Hex(basis), interaction.model.provider, interaction.model.modelId,
                interaction.model.version, CATALOGUE_VERSION, ENGINE_VERSION, outputSealed, keyed(output, OUTPUT, outputSealed),
                interaction.verdict.name, interaction.reason, releasedSealed, keyed(released, RELEASED, releasedSealed), interaction.proposalId, Timestamp.from(clock.instant()),
                questionSealed, questionHash, interaction.tokenMapHash, hashesKeyed,
            ).update()
            // back to the scope's role: the dispatch's transaction may go on (ProposalStore does the same)
            jdbc.sql("SELECT set_config('role', ?, true)").param(EntranceScope.current().role).query(String::class.java).single()
        }
        return id
    }

    /**
     * An interaction's words, opened under its entrance's key in the connection's own scope — plaintext as it stands for
     * a row written before the cipher — each checked against the hash kept beside it (keyed, or on an older row the plain
     * SHA-256); another entrance's is not there.
     */
    // Rule: PM-AI-007, PM-SEC-010 — reconstructible years later, through the cipher
    fun text(interactionId: UUID): InteractionText? = text(interactionId, null)

    /** As [text], and only an interaction kept in [entranceId]: the path's entrance, never another the scope holds. */
    // Rule: PM-AI-007, PM-SEC-010
    fun text(interactionId: UUID, entranceId: UUID?): InteractionText? = jdbc.sql(
        """SELECT entrance_id, question, question_sealed, question_hash, prompt, prompt_sealed, prompt_hash, reply, reply_sealed, reply_hash,
                  output, output_sealed, output_hash, released, released_sealed, released_hash, hashes_keyed FROM agent.interaction
           WHERE id = ?""" + if (entranceId == null) "" else " AND entrance_id = ?",
    ).params(listOfNotNull(interactionId, entranceId)).query { rs, _ ->
        val entrance = rs.getObject("entrance_id", UUID::class.java)
        val keyed = rs.getBoolean("hashes_keyed")
        fun read(column: String, field: PersonalField): String? {
            val sealed = rs.getBytes("${column}_sealed")
            val text = rs.getString(column) ?: sealed?.let { cipher.open(entrance, field, it) } ?: return null   // a hash alone opens to nothing
            val hash = rs.getString("${column}_hash")
            // read only as the text its hash is of — but for an answer kept in plaintext before released_hash, which the
            // sealing command hashes as it seals it
            if (sealed != null || hash != null) check(hash == if (keyed) keyedHash(cipher, entrance, field, text, checkNotNull(sealed)) else sha256Hex(text)) { "the $column of interaction $interactionId does not match its kept hash" }
            return text
        }
        InteractionText(read("question", QUESTION), read("prompt", PROMPT), read("reply", REPLY), read("output", OUTPUT), read("released", RELEASED))
    }.optional().orElse(null)

    /** What [interactionId] of [entranceId] was made from, its basis checked against its kept hash. */
    // Rule: PM-AI-007 — retrieved sources, model and catalogue versions, as stored
    fun provenance(interactionId: UUID, entranceId: UUID): InteractionProvenance? = jdbc.sql(
        """SELECT retrieved, model_provider, model_id, model_version, basis, basis_hash, law_version, engine_version
           FROM agent.interaction WHERE id = ? AND entrance_id = ?""",
    ).params(interactionId, entranceId).query { rs, _ ->
        val basis = rs.getString("basis")
        val basisHash = rs.getString("basis_hash")
        // defence in depth behind the interaction_basis_hash constraint
        check(basisHash == sha256Hex(basis)) { "the basis of interaction $interactionId does not match its kept hash" }
        InteractionProvenance(
            // a JSON array of ids, as written above
            UUID_IN_JSON.findAll(rs.getString("retrieved")).map { UUID.fromString(it.value) }.toList(),
            rs.getString("model_provider"), rs.getString("model_id"), rs.getString("model_version"),
            basis, basisHash, rs.getString("law_version"), rs.getString("engine_version"),
        )
    }.optional().orElse(null)

    /** The releases of [interactionId]'s output, oldest first; none where no human released it. */
    // Rule: PM-AI-007 — "the releasing human where one applied"
    fun releases(interactionId: UUID, entranceId: UUID): List<InteractionRelease> = jdbc.sql(
        """SELECT release_ref, released_by_issuer, released_by_subject, released_at, content_hash, corrected, content_hash_keyed
           FROM agent.interaction_release
           WHERE interaction_id = ? AND entrance_id = ? ORDER BY released_at, id""",
    ).params(interactionId, entranceId).query { rs, _ ->
        InteractionRelease(
            rs.getString(1), rs.getString(2), rs.getString(3), rs.getTimestamp(4).toInstant(),
            rs.getString(5), rs.getBoolean(6), rs.getBoolean(7),
        )
    }.list()

    private fun keyInScope(entranceId: UUID) = when (val scope = EntranceScope.current()) {
        is EntranceScope.System -> true
        is EntranceScope.Entrances -> entranceId in scope.ids
        EntranceScope.None -> false
    }
}

/**
 * The interactions written in plaintext before the field cipher (PM-SEC-010, ADR-017 §2.3), sealed in place by the
 * one-off `DOMUVAI_SEAL_EXISTING=1` command: each value under its own row's entrance, opened again to prove it, and its
 * plaintext emptied — the one change the table's trigger lets through, once. A second run finds no row in plaintext.
 * Its hashes stay unkeyed, as written (PM-AI-007), and the row is named in agent.unkeyed_hash_log; so is a release record
 * of the agent's carrying assembly's unkeyed hash.
 */
@Component
class InteractionsToSeal(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : PlaintextToSeal {
    override val what = "agent.interaction (prompt, question, reply, output, released)"

    private class Plain(val id: UUID, val entranceId: UUID, val prompt: String?, val question: String?, val reply: String?, val output: String?, val released: String?)

    // Rule: PM-SEC-010, PM-SEC-004
    @Transactional
    override fun sealExisting(): Int {
        inSystemScope(what)
        val plain = jdbc.query(
            """SELECT id, entrance_id, prompt, question, reply, output, released FROM agent.interaction
               WHERE num_nonnulls(prompt, question, reply, output, released) > 0 ORDER BY created_at, id FOR UPDATE""",
            RowMapper { rs, _ ->
                Plain(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7))
            },
        )
        plain.forEach { row ->
            val updated = jdbc.update(
                """UPDATE agent.interaction SET prompt = NULL, question = NULL, reply = NULL, output = NULL, released = NULL,
                     prompt_sealed = ?, question_sealed = ?, reply_sealed = ?, output_sealed = ?, released_sealed = ?, released_hash = ?
                   WHERE id = ? AND num_nonnulls(prompt_sealed, question_sealed, reply_sealed, output_sealed, released_sealed) = 0""",
                row.prompt?.let { sealed(row.entranceId, PROMPT, it) }, row.question?.let { sealed(row.entranceId, QUESTION, it) },
                row.reply?.let { sealed(row.entranceId, REPLY, it) }, row.output?.let { sealed(row.entranceId, OUTPUT, it) },
                row.released?.let { sealed(row.entranceId, RELEASED, it) }, row.released?.let(::sha256Hex), row.id,
            )
            // a row the table's trigger let nothing through for stops the command, and the transaction rolls every row back
            check(updated == 1) { "the interaction ${row.id} was not sealed: the table let no change through; nothing is sealed" }
        }
        keepUnkeyed(jdbc, "agent.interaction.hashes",
            "agent.interaction WHERE NOT hashes_keyed AND num_nonnulls(prompt_hash, question_hash, reply_hash, output_hash, released_hash) > 0")
        keepUnkeyed(jdbc, "agent.interaction_release.content_hash", "agent.interaction_release WHERE NOT content_hash_keyed")
        return plain.size
    }

    /** Sealed, and opened again before the plaintext is let go: a value that does not round-trip stops the command. */
    private fun sealed(entranceId: UUID, field: PersonalField, plaintext: String): ByteArray = cipher.seal(entranceId, field, plaintext).also {
        check(cipher.open(entranceId, field, it) == plaintext) { "a sealed ${field.qualified} of entrance $entranceId does not open to what was sealed; nothing is emptied" }
    }
}
