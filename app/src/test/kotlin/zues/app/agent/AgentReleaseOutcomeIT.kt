package zues.app.agent

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationEventPublisher
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.agent.internal.sha256Hex
import zues.app.assembly.NoticeReleased
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegistryService
import java.time.Instant
import java.util.UUID

/**
 * The agent's record of a release (ADR-016 §2.4 step 5) against real PostgreSQL: from assembly's event, after commit,
 * one row beside the interaction that stored the proposal. Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@Import(AgentProposalIT.Drafting::class)
class AgentReleaseOutcomeIT {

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

        private val RELEASED_AT: Instant = Instant.parse("2027-01-04T09:15:00Z")
    }

    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var dispatcher: CapabilityDispatcher
    @Autowired lateinit var events: ApplicationEventPublisher
    @Autowired lateinit var transactions: PlatformTransactionManager
    @Autowired lateinit var seal: zues.app.agent.internal.InteractionsToSeal

    private val asking = RequestingSubject("https://id.example.test/realms/domuvai", "chair-of-board")
    private fun entrance(): UUID = registry.registerEntrance(RegisterEntrance("ул. Шипка 3", "Б", "GA")).entranceId
    private fun draft(entrance: UUID): UUID = EntranceScope.within(EntranceScope.of(entrance)) {
        (dispatcher.dispatch(CapabilityRequest(Capability.DRAFT_NOTICE, entrance, asking, "")) as Dispatched.Done).proposalId!!
    }

    private fun released(entrance: UUID, proposal: UUID, content: String = AgentProposalIT.NOTICE) = NoticeReleased(
        UUID.randomUUID(), entrance, UUID.randomUUID(), proposal, sha256Hex(AgentProposalIT.NOTICE), sha256Hex(content), RELEASED_AT,
        "https://id.example.test/realms/domuvai", "the-releaser",
    )

    private fun <T> asSystem(work: () -> T): T = EntranceScope.within(EntranceScope.System("test: read the whole record"), work)

    /** Publishes as assembly does, in a transaction, and waits until every listener of every publication has finished. */
    private fun deliver(event: NoticeReleased) {
        EntranceScope.within(EntranceScope.of(event.entranceId)) {
            TransactionTemplate(transactions).executeWithoutResult { events.publishEvent(event) }
        }
        await().until { asSystem { jdbc.queryForObject("SELECT count(*) FROM event_publication WHERE completion_date IS NULL", Int::class.java) } == 0 }
    }

    private fun rows(proposal: UUID): List<Map<String, Any>> = asSystem {
        jdbc.queryForList(
            """SELECT r.release_ref, r.released_by_issuer, r.released_by_subject, r.released_at = ?::timestamptz AS at_release,
                 r.content_hash, r.corrected, r.entrance_id FROM agent.interaction_release r
               JOIN agent.interaction i ON i.id = r.interaction_id WHERE i.proposal_id = ?""",
            RELEASED_AT.toString(), proposal,
        )
    }

    private fun total(): Int = asSystem { jdbc.queryForObject("SELECT count(*) FROM agent.interaction_release", Int::class.java)!! }

    @Test
    fun `PM-AI-007 a release event links the releasing person to the interaction that drafted it, once however often delivered`() {
        val a = entrance()
        val proposal = draft(a)
        val event = released(a, proposal)
        deliver(event)
        deliver(event)
        assertThat(rows(proposal)).containsExactly(
            mapOf(
                "release_ref" to "assembly.notice_release:${event.releaseId}", "released_by_issuer" to event.releasedByIssuer,
                "released_by_subject" to "the-releaser", "at_release" to true, "content_hash" to sha256Hex(AgentProposalIT.NOTICE),
                "corrected" to false, "entrance_id" to a,
            ),
        )
    }

    @Test
    fun `PM-AI-002 a notice released as edited records the approved content's hash and that it was corrected`() {
        val a = entrance()
        val proposal = draft(a)
        deliver(released(a, proposal, content = "поправена покана"))
        assertThat(rows(proposal)).singleElement().satisfies({
            assertThat(it["content_hash"]).isEqualTo(sha256Hex("поправена покана"))
            assertThat(it["corrected"]).isEqualTo(true)
        })
    }

    @Test
    fun `PM-SEC-010 a release with keyed hashes is recorded keyed, corrected read off its two hashes`() {
        val a = entrance()
        val (same, edited) = draft(a) to draft(a)
        val k = "ab".repeat(32)
        deliver(released(a, same).copy(proposedHash = k, contentHash = k, hashKeyed = true))
        deliver(released(a, edited).copy(proposedHash = k, contentHash = "cd".repeat(32), hashKeyed = true))
        fun kept(p: UUID) = asSystem {
            jdbc.queryForMap("SELECT r.content_hash, r.corrected, r.content_hash_keyed FROM agent.interaction_release r JOIN agent.interaction i ON i.id = r.interaction_id WHERE i.proposal_id = ?", p)
        }
        assertThat(kept(same)).isEqualTo(mapOf("content_hash" to k, "corrected" to false, "content_hash_keyed" to true))
        assertThat(kept(edited)).isEqualTo(mapOf("content_hash" to "cd".repeat(32), "corrected" to true, "content_hash_keyed" to true))
        // an event raised before the keying is kept as it came: unkeyed, and named so by the sealing command
        val old = draft(a)
        deliver(released(a, old))
        assertThat(kept(old)["content_hash_keyed"]).isEqualTo(false)
        asSystem { seal.sealExisting(); seal.sealExisting() }
        assertThat(asSystem {
            jdbc.queryForList("SELECT r.content_hash_keyed FROM agent.unkeyed_hash_log l JOIN agent.interaction_release r ON r.id = l.row_id WHERE l.what = 'agent.interaction_release.content_hash' AND l.entrance_id = ?", Boolean::class.java, a)
        }).containsExactly(false)
    }

    @Test
    fun `PM-AI-007 an event for a proposal the agent does not hold in that entrance writes nothing`() {
        val a = entrance()
        val b = entrance()
        val ofA = draft(a)
        val before = total()
        deliver(released(a, UUID.randomUUID()))
        deliver(released(b, ofA))   // A's proposal under B's name: B's scope does not hold it
        assertThat(total()).isEqualTo(before)
    }

    @Test
    fun `PM-SEC-004 a release record is never changed or removed`() {
        val a = entrance()
        val proposal = draft(a)
        deliver(released(a, proposal))
        asSystem {
            assertThatThrownBy { jdbc.update("UPDATE agent.interaction_release SET corrected = true WHERE entrance_id = ?", a) }
                .hasStackTraceContaining("none is changed or removed")
            assertThatThrownBy { jdbc.update("DELETE FROM agent.interaction_release WHERE entrance_id = ?", a) }
                .hasStackTraceContaining("none is changed or removed")
        }
        assertThat(rows(proposal)).hasSize(1)
    }
}
