package zues.app.agent

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.event.ApplicationEvents
import org.springframework.test.context.event.RecordApplicationEvents
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.agent.internal.CapabilityClassLog
import zues.app.agent.internal.sha256Hex
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegistryService
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/**
 * agent.proposal against real PostgreSQL (ADR-016 §2.4 step 1): written only through the dispatcher, with its exact
 * content, hash and grounding, under the asking person in their one entrance, append-only, and announced by
 * ProposalCreated. Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@RecordApplicationEvents
@Import(AgentProposalIT.Drafting::class)
class AgentProposalIT {

    companion object {
        @JvmStatic
        val postgres = SharedPostgres.database()

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,intake,app,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
        }

        /** A notice with a line in Cyrillic and a trailing newline: the bytes the hash is of. */
        const val NOTICE = "Покана за общо събрание\nна 12 януари, 18:30 ч.\n"
        const val INSERT = """INSERT INTO agent.proposal (id, entrance_id, capability, target_kind, content, content_hash, basis, basis_hash,
              law_version, engine_version, requested_by_issuer, requested_by_subject, created_at)
            VALUES (?, ?, 'DRAFT_NOTICE', 'assembly.notice', ?, ?, '{"rules":["PM-GA-004"],"sources":[]}',
              encode(sha256(convert_to('{"rules":["PM-GA-004"],"sources":[]}', 'UTF8')), 'hex'), '1.9', '0', 'i', 's', now())"""
        val SOURCE: UUID = UUID.fromString("5f0c7c1e-7a4b-4d61-9a77-0d1e2f3a4b5c")
    }

    /** A test handler for DRAFT_NOTICE: grounded, unless asked for an ungrounded one. */
    @TestConfiguration
    class Drafting {
        @Bean
        fun noticeDrafter() = object : CapabilityHandler {
            override val capability = Capability.DRAFT_NOTICE
            override fun handle(request: CapabilityRequest, call: AgentCall): Output = call.retrieved(listOf(SOURCE)).let { Output.Proposal(
                NOTICE, "assembly.notice",
                if (request.input == "ungrounded") Grounding(emptyList(), emptyList()) else Grounding(listOf(SOURCE), listOf("PM-GA-004")),
                listOf("12 януари", "18:30"),   // the meeting's day and hour, as the assembly's records hold them
            ) }
        }
    }

    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var dispatcher: CapabilityDispatcher
    @Autowired lateinit var proposals: Proposals
    @Autowired lateinit var noticeDrafts: zues.app.assembly.NoticeDrafts
    @Autowired lateinit var log: CapabilityClassLog
    @Autowired lateinit var clock: Clock
    @Autowired lateinit var events: ApplicationEvents

    private val asking = RequestingSubject("https://id.example.test/realms/domuvai", "chair-of-board")
    private fun entrance(): UUID = registry.registerEntrance(RegisterEntrance("ул. Шипка 3", "Б", "GA")).entranceId
    private fun draft(entrance: UUID, input: String = "") = dispatcher.dispatch(CapabilityRequest(Capability.DRAFT_NOTICE, entrance, asking, input))
    @Autowired lateinit var transactions: PlatformTransactionManager

    /** One row written straight as the agent's role in [scope], past the dispatcher — what the database must refuse. */
    private fun insertAsAgent(scope: EntranceScope, entrance: UUID, content: String = "x", hash: String = sha256Hex(content)) =
        EntranceScope.within(scope) {
            TransactionTemplate(transactions).executeWithoutResult {
                jdbc.execute("SET LOCAL ROLE ${CapabilityClassLog.AGENT_ROLE}")
                jdbc.update(INSERT, UUID.randomUUID(), entrance, content, hash)
            }
        }

    private fun count(entrance: UUID): Int = EntranceScope.within(EntranceScope.System("test: count every proposal")) {
        jdbc.queryForObject("SELECT count(*) FROM agent.proposal WHERE entrance_id = ?", Int::class.java, entrance)!!
    }

    @Test
    fun `PM-AI-002 a draft is stored with its exact content and the SHA-256 of its bytes, and ProposalCreated carries them`() {
        val a = entrance()
        val done = EntranceScope.within(EntranceScope.of(a)) { draft(a) } as Dispatched.Done
        val id = done.proposalId!!
        val stored = EntranceScope.within(EntranceScope.of(a)) { proposals.find(id) }!!
        assertThat(stored.content).isEqualTo(NOTICE)
        assertThat(stored.contentHash).isEqualTo(sha256Hex(NOTICE)).hasSize(64)
        assertThat(stored.targetKind).isEqualTo("assembly.notice")
        assertThat(stored.grounding).isEqualTo(Grounding(listOf(SOURCE), listOf("PM-GA-004")))
        assertThat(stored.basisHash).isEqualTo(sha256Hex(stored.grounding.canonical()))
        assertThat(stored.lawVersion).isEqualTo(CATALOGUE_VERSION)
        assertThat(stored.engineVersion).isEqualTo(ENGINE_VERSION)
        // the event carries the hash as stored — keyed, never the plain SHA-256 the outbox would keep (PM-SEC-010, #1411)
        val kept = EntranceScope.within(EntranceScope.System("test: the stored hash")) {
            jdbc.queryForObject("SELECT content_hash FROM agent.proposal WHERE id = ?", String::class.java, id)!!
        }
        assertThat(kept).isNotEqualTo(stored.contentHash).hasSize(64)
        assertThat(events.stream(ProposalCreated::class.java).toList()).containsExactly(
            ProposalCreated(id, a, Capability.DRAFT_NOTICE, "assembly.notice", kept, stored.basisHash, ENGINE_VERSION, hashKeyed = true),
        )
        // a hash that is not the content's is refused by the database itself, even from the agent's role
        assertThatThrownBy { insertAsAgent(EntranceScope.of(a), a, content = "друго", hash = stored.contentHash) }
            .hasStackTraceContaining("proposal_content_hash")
        // and the scoped role writes none at all: only the agent's role inserts
        assertThatThrownBy {
            EntranceScope.within(EntranceScope.of(a)) { jdbc.update(INSERT, UUID.randomUUID(), a, "x", sha256Hex("x")) }
        }.hasStackTraceContaining("permission denied")
    }

    @Test
    fun `PM-AI-005 with no grounding nothing is written, and a prohibited or demoted capability writes nothing`() {
        val a = entrance()
        val ungrounded = EntranceScope.within(EntranceScope.of(a)) { draft(a, "ungrounded") }
        assertThat((ungrounded as Dispatched.Refused).rules).containsExactly("PM-AI-005")
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        EntranceScope.within(EntranceScope.of(a)) {
            log.record(a, Capability.DRAFT_NOTICE, CapabilityClass.PROHIBITED, today, "без чернови на покани", asking.issuer, asking.subject)
            assertThat(draft(a)).isInstanceOf(Dispatched.Refused::class.java)
        }
        assertThat(count(a)).isZero()
        assertThat(events.stream(ProposalCreated::class.java).toList()).isEmpty()
    }

    @Test
    fun `PM-AI-006 a proposal names the asking person and is written and read only in their one entrance`() {
        val a = entrance()
        val b = entrance()
        val id = (EntranceScope.within(EntranceScope.of(a)) { draft(a) } as Dispatched.Done).proposalId!!
        assertThat(EntranceScope.within(EntranceScope.of(a)) { proposals.find(id) }!!.requestedBy).isEqualTo(asking)
        assertThat(EntranceScope.within(EntranceScope.of(b)) { proposals.find(id) }).describedAs("B's scope reads none of A's").isNull()
        // never a system's or a firm's scope — refused by the dispatcher, and by the policy were the code skipped
        assertThat(EntranceScope.within(EntranceScope.System("test: no draft for the system")) { draft(a) }).isInstanceOf(Dispatched.Refused::class.java)
        assertThat(EntranceScope.within(EntranceScope.Entrances(setOf(a, b))) { draft(a) }).isInstanceOf(Dispatched.Refused::class.java)
        assertThat(count(a)).isEqualTo(1)
        listOf(EntranceScope.System("test: the policy has no SYSTEM clause for writes"), EntranceScope.Entrances(setOf(a, b))).forEach { scope ->
            assertThatThrownBy { insertAsAgent(scope, a) }.describedAs(scope.toString()).hasStackTraceContaining("row-level security")
        }
    }

    @Test
    fun `PM-AI-002 assembly reads a draft notice through the agent's proposals - the exact content and stamp, in the asker's one entrance only`() {
        val a = entrance(); val b = entrance()
        val id = (EntranceScope.within(EntranceScope.of(a)) { draft(a) } as Dispatched.Done).proposalId!!
        val stored = EntranceScope.within(EntranceScope.of(a)) { proposals.find(id) }!!
        val read = EntranceScope.within(EntranceScope.of(a)) { noticeDrafts.find(id) }!!
        assertThat(read.content).isEqualTo(stored.content)
        assertThat(read.contentHash).isEqualTo(stored.contentHash).isEqualTo(sha256Hex(stored.content))
        assertThat(read.targetKind).isEqualTo(stored.targetKind)
        assertThat(read.capability).isEqualTo("DRAFT_NOTICE")
        assertThat(sha256Hex(read.basis)).isEqualTo(stored.basisHash)
        assertThat(EntranceScope.within(EntranceScope.of(b)) { noticeDrafts.find(id) }).describedAs("B's scope reads none of A's drafts").isNull()
    }

    @Test
    fun `PM-AI-002 the notice drafts citing a record are listed in the asker's one entrance only`() {
        val a = entrance(); val b = entrance()
        val id = (EntranceScope.within(EntranceScope.of(a)) { draft(a) } as Dispatched.Done).proposalId!!
        val listed = EntranceScope.within(EntranceScope.of(a)) { noticeDrafts.citing(a, SOURCE) }
        assertThat(listed.map { it.id }).containsExactly(id)
        assertThat(listed.single().proposedAt).isEqualTo(EntranceScope.within(EntranceScope.of(a)) { proposals.find(id) }!!.createdAt)
        assertThat(EntranceScope.within(EntranceScope.of(a)) { noticeDrafts.citing(a, UUID.randomUUID()) }).isEmpty()
        assertThat(EntranceScope.within(EntranceScope.of(b)) { noticeDrafts.citing(a, SOURCE) }).describedAs("B's scope reads none of A's").isEmpty()
    }

    @Test
    fun `PM-SEC-004 a proposal is never changed or removed, not even by the login`() {
        val a = entrance()
        EntranceScope.within(EntranceScope.of(a)) { draft(a) }
        EntranceScope.within(EntranceScope.System("test: even the login cannot change a proposal")) {
            assertThatThrownBy { jdbc.update("UPDATE agent.proposal SET content = 'друго' WHERE entrance_id = ?", a) }
                .hasStackTraceContaining("none is changed or removed")
            assertThatThrownBy { jdbc.update("DELETE FROM agent.proposal WHERE entrance_id = ?", a) }
                .hasStackTraceContaining("none is changed or removed")
            assertThatThrownBy { jdbc.execute("TRUNCATE agent.proposal CASCADE") }.hasStackTraceContaining("none is changed or removed")   // CASCADE past the foreign keys, to the trigger
        }
        assertThat(count(a)).isEqualTo(1)
    }
}
