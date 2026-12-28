package zues.app.agent

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.agent.internal.InteractionLog
import zues.app.agent.internal.InteractionText
import zues.app.agent.internal.InteractionsToSeal
import zues.app.agent.internal.ModeReasonsToSeal
import zues.app.agent.internal.ProcessingModeLog
import zues.app.agent.internal.ProposalsToSeal
import zues.app.agent.internal.CONTENT
import zues.app.agent.internal.QUESTION as QUESTION_FIELD
import zues.app.FieldCipher
import org.assertj.core.api.Assertions.assertThatThrownBy
import zues.app.agent.internal.sha256Hex
import zues.app.policy.Login
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegistryService
import zues.kernel.toSofiaDate
import java.sql.DriverManager
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/**
 * The agent's personal fields sealed under the entrance's key (PM-SEC-010, ADR-017 §2.3), read from the raw row by a
 * connection outside the application, as an operator or a stolen backup would see it — and still read whole, through the
 * cipher, as the evidence a reviewer reconstructs (PM-AI-007, PM-AI-002). Docker-gated — runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
class AgentSealingIT {

    companion object {
        @JvmStatic
        val postgres = SharedPostgres.database()

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,app,intake,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
            registry.add("domuvai.agent.demotion.correction-threshold") { "0.5" }   // the fixture's product settings, not law
            registry.add("domuvai.agent.demotion.window") { "P30D" }
        }

        val SOURCE: UUID = UUID.fromString("3c4d5e6f-7a8b-4c9d-8e0f-1a2b3c4d5e6f")
        const val NAME = "Мария Иванова"
        const val QUESTION = "Защо $NAME от ап. 7 не е в протокола?"
        const val BASIS = """{"rules":["PM-AI-013"],"sources":[]}"""
    }

    /** A local adapter that echoes what it was sent, and a capability that drafts from its reply. */
    class LocalEcho : ModelPort {
        override val identity = ModelIdentity("test", "local-echo", "1")
        override val locality = Locality.LOCAL
        override fun complete(prompt: String): String = prompt
    }

    @TestConfiguration
    class Fixture {
        @Bean fun model() = LocalEcho()

        @Bean
        fun echoingDrafter() = object : CapabilityHandler {
            override val capability = Capability.DISPLAY_TALLY
            override fun handle(request: CapabilityRequest, call: AgentCall): Output? {
                call.retrieved(listOf(SOURCE))
                val reply = call.complete(request.input) ?: return null
                return Output.Proposal(reply, "assembly.notice", Grounding(listOf(SOURCE), listOf("PM-AI-013")), figures = listOf("7"))
            }
        }
    }

    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var modes: ProcessingModeLog
    @Autowired lateinit var dispatcher: CapabilityDispatcher
    @Autowired lateinit var interactions: InteractionLog
    @Autowired lateinit var proposals: Proposals
    @Autowired lateinit var clock: Clock
    @Autowired lateinit var sealInteractions: InteractionsToSeal
    @Autowired lateinit var sealProposals: ProposalsToSeal
    @Autowired lateinit var sealReasons: ModeReasonsToSeal
    @Autowired lateinit var cipher: FieldCipher

    private val by = Login("https://id.example.test/realms/domuvai", "manager")
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(clock.instant()))
    private fun entrance(): UUID = registry.registerEntrance(RegisterEntrance("ул. Шипка ${UUID.randomUUID()}", "В", "GA")).entranceId
    private fun <T> within(entrance: UUID, work: () -> T): T = EntranceScope.within(EntranceScope.of(entrance), work)
    private val system = EntranceScope.System("AgentSealingIT: the one-off sealing of the agent's fields")

    /** Raw SQL as the login, outside the application's scope: what an operator or a backup holds. */
    private fun sql(query: String, vararg args: Any?): List<Map<String, Any?>> =
        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { c ->
            c.prepareStatement(query).use { s ->
                args.forEachIndexed { i, v -> s.setObject(i + 1, v) }
                if (!query.trimStart().startsWith("SELECT")) { s.executeUpdate(); emptyList() }
                else s.executeQuery().use { rs ->
                    generateSequence { if (rs.next()) (1..rs.metaData.columnCount).associate { rs.metaData.getColumnName(it) to rs.getObject(it) } else null }.toList()
                }
            }
        }

    private fun refused(query: String, vararg args: Any?): String? = runCatching { sql(query, *args) }.exceptionOrNull()?.message

    /** Every byte of the sealed values, read either way: none of them spells the person's words. */
    private fun assertOpaque(vararg sealed: Any?) = sealed.forEach {
        val bytes = it as ByteArray
        assertThat(String(bytes, Charsets.ISO_8859_1) + String(bytes, Charsets.UTF_8)).doesNotContain(NAME, "Мария", "Иванова", "ап. 7")
    }

    private fun drafted(e: UUID): Kept {
        within(e) { modes.record(e, ProcessingMode.LOCAL_ONLY, today, "по искане на $NAME", by, "BM") }
        return within(e) { dispatcher.kept(CapabilityRequest(Capability.DISPLAY_TALLY, e, RequestingSubject(by.issuer, by.subject), QUESTION)) }
    }

    @Test
    fun `PM-SEC-010 a new interaction's question, prompt, reply, output and answer are stored sealed, never in plaintext`() {
        val e = entrance()
        val kept = drafted(e)
        val row = sql("SELECT * FROM agent.interaction WHERE id = ?", kept.interactionId).single()
        val words = listOf("question", "prompt", "reply", "output", "released")
        words.forEach { assertThat(row[it]).describedAs(it).isNull() }
        assertOpaque(*words.map { row["${it}_sealed"] }.toTypedArray())
        assertThat(row["question_hash"]).isEqualTo(sha256Hex(QUESTION))   // the hash stays the plaintext's (PM-AI-007)
        // a sealed row takes no change: neither its plaintext back, nor its sealed value emptied
        assertThat(refused("UPDATE agent.interaction SET question = 'x' WHERE id = ?", kept.interactionId)).contains("none is changed or removed")
        assertThat(refused("UPDATE agent.interaction SET question_sealed = NULL WHERE id = ?", kept.interactionId)).contains("none is changed or removed")
        // a value beside its sealed one is refused by the table itself
        assertThat(refused(
            """INSERT INTO agent.proposal (id, entrance_id, capability, target_kind, content, content_sealed, content_hash, basis, basis_hash, law_version,
                 engine_version, requested_by_issuer, requested_by_subject, created_at)
               VALUES (?, ?, 'DRAFT_NOTICE', 'assembly.notice', ?, ?, ?, ?::json, ?, '1.9', '0', 'i', 's', now())""",
            UUID.randomUUID(), e, QUESTION, row["question_sealed"], sha256Hex(QUESTION), BASIS, sha256Hex(BASIS),
        )).contains("proposal_content_one_way")
    }

    @Test
    fun `PM-SEC-010 a new draft's content is stored sealed, never in plaintext`() {
        val e = entrance()
        val id = (drafted(e).dispatched as Dispatched.Done).proposalId!!
        val row = sql("SELECT content, content_sealed, content_hash FROM agent.proposal WHERE id = ?", id).single()
        assertThat(row["content"]).isNull()
        assertOpaque(row["content_sealed"])
        // Rule: PM-AI-002 — read through the agent's port, the exact content its hash is of
        val stored = within(e) { proposals.find(id) }!!
        assertThat(stored.content).isEqualTo(QUESTION)
        assertThat(stored.contentHash).isEqualTo(row["content_hash"]).isEqualTo(sha256Hex(QUESTION))
        assertThat(refused("UPDATE agent.proposal SET content_sealed = NULL WHERE id = ?", id)).contains("none is changed or removed")
    }

    @Test
    fun `PM-SEC-010 a new processing mode's reason is stored sealed, never in plaintext`() {
        val e = entrance()
        drafted(e)
        val row = sql("SELECT id, reason, reason_sealed FROM agent.processing_mode_log WHERE entrance_id = ?", e).single()
        assertThat(row["reason"]).isNull()
        assertOpaque(row["reason_sealed"])
        assertThat(within(e) { modes.history(e) }.single().reason).isEqualTo("по искане на $NAME")
        assertThat(refused("UPDATE agent.processing_mode_log SET reason = 'x', reason_sealed = NULL WHERE id = ?", row["id"])).contains("none is changed or removed")
    }

    @Test
    fun `PM-AI-007 a sealed interaction opens to what was asked and answered, each against its kept hash`() {
        val (e, other) = entrance() to entrance()
        val kept = drafted(e)
        val text = within(e) { interactions.text(kept.interactionId) }!!
        assertThat(text).isEqualTo(InteractionText(QUESTION, QUESTION, QUESTION, QUESTION, QUESTION))
        val hashes = sql("SELECT question_hash, prompt_hash, reply_hash, output_hash FROM agent.interaction WHERE id = ?", kept.interactionId).single()
        assertThat(hashes.values.toSet()).containsExactly(sha256Hex(QUESTION))
        assertThat(within(other) { interactions.text(kept.interactionId) }).describedAs("another entrance reads none of it").isNull()
    }

    /** An interaction, a draft and a mode written straight into the tables as before the cipher: in plaintext. */
    private fun legacy(e: UUID): Triple<UUID, UUID, UUID> {
        val (interaction, proposal, mode) = Triple(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
        val h = sha256Hex(QUESTION)
        sql(
            """INSERT INTO agent.interaction (id, entrance_id, requested_by_issuer, requested_by_subject, capability, cls, prompt, prompt_hash,
                 reply, reply_hash, retrieved, basis, basis_hash, model_provider, model_id, model_version, law_version, engine_version, output,
                 output_hash, verdict, released, created_at, question, question_hash)
               VALUES (?, ?, 'i', 's', 'DISPLAY_TALLY', 'AUTONOMOUS', ?, ?, ?, ?, '[]', ?::json, ?, 'test', 'm', '1', '1.9', '0', ?, ?, 'PASSED', ?, now(), ?, ?)""",
            interaction, e, QUESTION, h, QUESTION, h, BASIS, sha256Hex(BASIS), QUESTION, h, QUESTION, QUESTION, h,
        )
        sql(
            """INSERT INTO agent.proposal (id, entrance_id, capability, target_kind, content, content_hash, basis, basis_hash, law_version,
                 engine_version, requested_by_issuer, requested_by_subject, created_at)
               VALUES (?, ?, 'DRAFT_NOTICE', 'assembly.notice', ?, ?, ?::json, ?, '1.9', '0', 'i', 's', now())""",
            proposal, e, QUESTION, h, BASIS, sha256Hex(BASIS),
        )
        sql(
            """INSERT INTO agent.processing_mode_log (id, entrance_id, mode, in_force_from, reason, by_issuer, by_subject, role, recorded_at, law_version, engine_version)
               VALUES (?, ?, 'OFF', current_date, ?, 'i', 's', 'BM', now(), '1.9', '0')""",
            mode, e, "по искане на $NAME",
        )
        return Triple(interaction, proposal, mode)
    }

    private fun sealedBytes(e: UUID): List<List<Byte>> = listOf(
        "SELECT prompt_sealed, question_sealed, reply_sealed, output_sealed, released_sealed FROM agent.interaction WHERE entrance_id = ? ORDER BY id",
        "SELECT content_sealed FROM agent.proposal WHERE entrance_id = ? ORDER BY id",
        "SELECT reason_sealed FROM agent.processing_mode_log WHERE entrance_id = ? ORDER BY id",
    ).flatMap { q -> sql(q, e).flatMap { it.values.map { v -> (v as ByteArray).toList() } } }

    private fun sealAll() = EntranceScope.within(system) { listOf(sealInteractions.sealExisting(), sealProposals.sealExisting(), sealReasons.sealExisting()) }

    @Test
    fun `PM-SEC-010 sealing existing rows twice changes nothing`() {
        val e = entrance()
        val fresh = drafted(e)
        val freshSealed = sql("SELECT question_sealed FROM agent.interaction WHERE id = ?", fresh.interactionId).single()["question_sealed"] as ByteArray
        val (interaction, proposal, _) = legacy(e)
        // a row not yet sealed reads as it stands
        assertThat(within(e) { interactions.text(interaction) }!!.question).isEqualTo(QUESTION)

        assertThat(sealAll()).containsExactly(1, 1, 1)
        assertThat(sql("SELECT num_nonnulls(prompt, question, reply, output, released) AS n FROM agent.interaction WHERE id = ?", interaction).single()["n"]).isEqualTo(0)
        assertThat(within(e) { interactions.text(interaction) }).isEqualTo(InteractionText(QUESTION, QUESTION, QUESTION, QUESTION, QUESTION))
        assertThat(sql("SELECT released_hash FROM agent.interaction WHERE id = ?", interaction).single()["released_hash"]).isEqualTo(sha256Hex(QUESTION))
        assertThat(within(e) { proposals.find(proposal) }!!.content).isEqualTo(QUESTION)
        assertThat(within(e) { modes.history(e) }.map { it.reason }).containsOnly("по искане на $NAME")
        // a row sealed when written is not sealed again
        assertThat(sql("SELECT question_sealed FROM agent.interaction WHERE id = ?", fresh.interactionId).single()["question_sealed"] as ByteArray).isEqualTo(freshSealed)

        val once = sealedBytes(e)
        assertThat(sealAll()).containsExactly(0, 0, 0)
        assertThat(sealedBytes(e)).isEqualTo(once)
    }

    @Test
    fun `PM-SEC-004 a plaintext agent row takes the one sealing change and no other`() {
        val e = entrance()
        val (interaction, proposal, mode) = legacy(e)
        val x = byteArrayOf(1, 2, 3)
        // sealing, but with another column changed beside it
        assertThat(refused(
            """UPDATE agent.interaction SET prompt = NULL, question = NULL, reply = NULL, output = NULL, released = NULL, prompt_sealed = ?,
                 question_sealed = ?, reply_sealed = ?, output_sealed = ?, released_sealed = ?, verdict = 'BLOCKED', reason = 'r' WHERE id = ?""",
            x, x, x, x, x, interaction,
        )).contains("none is changed or removed")
        // emptying a plaintext with nothing sealed in its place, or sealing only part of the row
        assertThat(refused("UPDATE agent.interaction SET released = NULL WHERE id = ?", interaction)).contains("none is changed or removed")
        assertThat(refused("UPDATE agent.interaction SET question = NULL, question_sealed = ? WHERE id = ?", x, interaction)).contains("none is changed or removed")
        assertThat(refused("UPDATE agent.proposal SET content = NULL, content_sealed = ?, target_kind = 'assembly.other' WHERE id = ?", ByteArray(40), proposal))
            .contains("none is changed or removed")
        assertThat(refused("UPDATE agent.processing_mode_log SET reason = NULL, reason_sealed = ?, mode = 'EXTERNAL_EU' WHERE id = ?", ByteArray(40), mode))
            .contains("none is changed or removed")
        assertThat(refused("DELETE FROM agent.interaction WHERE id = ?", interaction)).contains("none is changed or removed")
        // nothing changed: the rows are still whole, in plaintext
        assertThat(sql("SELECT num_nonnulls(prompt, question, reply, output, released) AS n FROM agent.interaction WHERE id = ?", interaction).single()["n"]).isEqualTo(5)
    }

    @Test
    fun `PM-AI-006 a refusal out of its one entrance keeps its question sealed where the scope holds the key, and its hash alone where not`() {
        val (a, b) = entrance() to entrance()
        val request = CapabilityRequest(Capability.DISPLAY_TALLY, a, RequestingSubject(by.issuer, by.subject), QUESTION)
        EntranceScope.within(EntranceScope.Entrances(setOf(a, b))) { dispatcher.dispatch(request) }   // a firm's scope: A's key is in it
        EntranceScope.within(EntranceScope.of(b)) { dispatcher.dispatch(request) }                    // B's alone: A's key is not
        val rows = sql("SELECT question, question_sealed, question_hash, prompt_sealed, output_sealed FROM agent.interaction WHERE entrance_id = ? ORDER BY created_at", a)
        assertThat(rows).hasSize(2)
        assertThat(rows.map { it["question"] }).containsOnly(null)
        assertThat(rows.map { it["question_hash"] }).containsOnly(sha256Hex(QUESTION))   // the attempt stays evidence either way (PM-AI-007)
        assertThat(rows.map { it["prompt_sealed"] to it["output_sealed"] }).containsOnly(null to null)
        assertOpaque(rows[0]["question_sealed"])
        assertThat(within(a) { cipher.open(a, QUESTION_FIELD, rows[0]["question_sealed"] as ByteArray) }).isEqualTo(QUESTION)
        assertThat(rows[1]["question_sealed"]).isNull()
        assertThat(within(a) { interactions.text(sql("SELECT id FROM agent.interaction WHERE entrance_id = ? AND question_sealed IS NULL", a).single()["id"] as UUID) })
            .isEqualTo(InteractionText(null, null, null, null, null))
        // the lone hash is for a row with no content only
        assertThat(refused(
            """INSERT INTO agent.interaction (id, entrance_id, requested_by_issuer, requested_by_subject, capability, cls, retrieved, basis, basis_hash,
                 model_provider, model_id, model_version, law_version, engine_version, output_hash, output_sealed, verdict, created_at, question_hash)
               VALUES (?, ?, 'i', 's', 'DISPLAY_TALLY', 'AUTONOMOUS', '[]', ?::json, ?, 'off', 'm', '1', '1.9', '0', ?, ?, 'PASSED', now(), ?)""",
            UUID.randomUUID(), a, BASIS, sha256Hex(BASIS), sha256Hex("x"), byteArrayOf(1), sha256Hex(QUESTION),
        )).contains("interaction_question_hash")
    }

    @Test
    fun `PM-AI-002 a sealed draft that does not open to its hash is never read`() {
        val e = entrance()
        val id = UUID.randomUUID()
        val other = within(e) { cipher.seal(e, CONTENT, "друга покана") }
        sql(
            """INSERT INTO agent.proposal (id, entrance_id, capability, target_kind, content_sealed, content_hash, basis, basis_hash, law_version,
                 engine_version, requested_by_issuer, requested_by_subject, created_at)
               VALUES (?, ?, 'DRAFT_NOTICE', 'assembly.notice', ?, ?, ?::json, ?, '1.9', '0', 'i', 's', now())""",
            id, e, other, sha256Hex(QUESTION), BASIS, sha256Hex(BASIS),
        )
        assertThatThrownBy { within(e) { proposals.find(id) } }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining(id.toString()).hasMessageNotContaining("друга")
    }

    @Test
    fun `PM-AI-007 a sealed interaction that does not open to its hash is never read`() {
        val e = entrance()
        val id = UUID.randomUUID()
        val other = within(e) { cipher.seal(e, QUESTION_FIELD, "друг въпрос") }
        sql(
            """INSERT INTO agent.interaction (id, entrance_id, requested_by_issuer, requested_by_subject, capability, cls, retrieved, basis, basis_hash,
                 model_provider, model_id, model_version, law_version, engine_version, verdict, created_at, question_sealed, question_hash)
               VALUES (?, ?, 'i', 's', 'DISPLAY_TALLY', 'AUTONOMOUS', '[]', ?::json, ?, 'off', 'm', '1', '1.9', '0', 'NOT_RUN', now(), ?, ?)""",
            id, e, BASIS, sha256Hex(BASIS), other, sha256Hex(QUESTION),
        )
        assertThatThrownBy { within(e) { interactions.text(id) } }.isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("question").hasMessageNotContaining("друг")
    }

    @Test
    fun `PM-SEC-004 the login seals in a SYSTEM scope through the sealed_once policy alone, row-level security applying`() {
        val e = entrance()
        val (interaction, _, _) = legacy(e)
        // an owner that is not a superuser, as the production login is: row-level security is forced on it
        val owner = "agent_owner_" + UUID.randomUUID().toString().take(8)
        sql("CREATE ROLE $owner LOGIN NOSUPERUSER NOBYPASSRLS PASSWORD 'it'")
        sql("GRANT USAGE ON SCHEMA agent, app TO $owner")
        sql("ALTER TABLE agent.interaction OWNER TO $owner")
        val x = byteArrayOf(1, 2, 3)
        val seal = """UPDATE agent.interaction SET prompt = NULL, question = NULL, reply = NULL, output = NULL, released = NULL, prompt_sealed = ?,
                 question_sealed = ?, reply_sealed = ?, output_sealed = ?, released_sealed = ?, released_hash = ? WHERE id = ?"""
        try {
            DriverManager.getConnection(postgres.jdbcUrl, owner, "it").use { c ->
                c.autoCommit = false
                // SET is undone by a rollback: each attempt names its SYSTEM scope afresh
                fun sealed(): Int = c.createStatement().use { it.execute("SET app.entrances = 'SYSTEM'") }.let { c.prepareStatement(seal) }.use { st ->
                    listOf(x, x, x, x, x, sha256Hex(QUESTION), interaction).forEachIndexed { i, v -> st.setObject(i + 1, v) }
                    st.executeUpdate()
                }
                // without the policy the update is refused: no other policy lets a SYSTEM scope write a row
                c.createStatement().use { it.execute("DROP POLICY sealed_once ON agent.interaction") }
                assertThatThrownBy { sealed() }.hasMessageContaining("row-level security")
                c.rollback()
                // with it, the one sealing change goes through
                assertThat(sealed()).isEqualTo(1)
                c.commit()
            }
            assertThat(sql("SELECT num_nonnulls(prompt, question, reply, output, released) AS n FROM agent.interaction WHERE id = ?", interaction).single()["n"]).isEqualTo(0)
        } finally {
            sql("ALTER TABLE agent.interaction OWNER TO ${postgres.username}")
            sql("REVOKE USAGE ON SCHEMA agent, app FROM $owner")
            sql("DROP ROLE $owner")
        }
    }
}
