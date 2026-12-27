package zues.app.agent

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.agent.internal.CapabilityClassLog
import zues.app.agent.internal.LooserThanRegistry
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegistryService
import java.time.Clock
import java.time.LocalDate
import zues.kernel.toSofiaDate
import java.util.UUID

/**
 * The agent schema against real PostgreSQL (ADR-016 §2.1–§2.3): the class log is per entrance under forced row-level
 * security, append-only, stricter-only, and the agent's role writes nothing outside agent.*. Docker-gated — skips
 * locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
class AgentIsolationIT {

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
            // PM-AI-014: unset, nothing runs AUTONOMOUS — the fixture's product settings, not law
            registry.add("domuvai.agent.demotion.correction-threshold") { "0.5" }
            registry.add("domuvai.agent.demotion.window") { "P30D" }
        }
    }

    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var log: CapabilityClassLog
    @Autowired lateinit var dispatcher: CapabilityDispatcher
    @Autowired lateinit var transactions: PlatformTransactionManager
    @Autowired lateinit var clock: Clock

    private val from by lazy { LocalDate.parse(toSofiaDate(clock.instant())) }   // today, as the dispatcher reads it
    private val asking = RequestingSubject("https://id.example.test/realms/domuvai", "manager")

    /** An entrance with DISPLAY_TALLY demoted to HUMAN_RELEASE from [on]. */
    private fun entranceWithDemotion(on: LocalDate = from): UUID {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Раковски 1", "А", "GA")).entranceId
        EntranceScope.within(EntranceScope.of(entrance)) {
            log.record(entrance, Capability.DISPLAY_TALLY, CapabilityClass.HUMAN_RELEASE, on, "по-строго за този вход", asking.issuer, asking.subject)
        }
        return entrance
    }

    @Test
    fun `PM-PMC-007 the class log is under a forced policy, and A's scope reads none of B's rows - zero, not filtered in code`() {
        val a = entranceWithDemotion()
        val b = entranceWithDemotion()
        val bare = jdbc.queryForList(
            """SELECT c.relname::text FROM pg_class c WHERE c.relnamespace = 'agent'::regnamespace AND c.relkind IN ('r', 'p')
                 AND NOT (c.relrowsecurity AND c.relforcerowsecurity AND EXISTS (SELECT 1 FROM pg_policy p WHERE p.polrelid = c.oid))""",
            String::class.java,
        )
        assertThat(bare).describedAs("every agent table is under a forced policy").isEmpty()
        EntranceScope.within(EntranceScope.of(a)) {
            assertThat(jdbc.queryForList("SELECT DISTINCT entrance_id FROM agent.capability_class_log", UUID::class.java)).containsExactly(a)
            assertThat(log.recorded(b, Capability.DISPLAY_TALLY, from)).isNull()   // B's demotion is not visible from A
            assertThat(log.recorded(a, Capability.DISPLAY_TALLY, from)).isEqualTo(CapabilityClass.HUMAN_RELEASE)
            assertThatThrownBy {
                log.record(b, Capability.DRAFT_NOTICE, CapabilityClass.PROHIBITED, from, "чуждо", asking.issuer, asking.subject)
            }.hasStackTraceContaining("violates row-level security policy")
        }
        // a SYSTEM setting does not widen the agent's role
        EntranceScope.within(EntranceScope.System("test: the agent is never system")) {
            assertThat(log.recorded(a, Capability.DISPLAY_TALLY, from)).isNull()
        }
    }

    @Test
    fun `PM-AI-003 the dispatcher reads the class in force for the entrance on the day, and a looser class is refused`() {
        val a = entranceWithDemotion()
        val later = entranceWithDemotion(from.plusDays(1))
        EntranceScope.within(EntranceScope.of(later)) {
            assertThat(dispatcher.classInForce(later, Capability.DISPLAY_TALLY)).isEqualTo(CapabilityClass.AUTONOMOUS)   // not yet in force
        }
        EntranceScope.within(EntranceScope.of(a)) {
            assertThat(dispatcher.classInForce(a, Capability.DISPLAY_TALLY)).isEqualTo(CapabilityClass.HUMAN_RELEASE)
            val refused = dispatcher.dispatch(CapabilityRequest(Capability.DISPLAY_TALLY, a, asking, ""))
            assertThat(refused).isInstanceOf(Dispatched.Refused::class.java)   // no handler in the context, and demoted
            assertThatThrownBy {
                log.record(a, Capability.DRAFT_NOTICE, CapabilityClass.AUTONOMOUS, from, "по-свободно", asking.issuer, asking.subject)
            }.isInstanceOf(LooserThanRegistry::class.java)
        }
    }

    @Test
    fun `PM-AI-008 the agent's role writes no ledger, and its own log is append-only`() {
        val a = entranceWithDemotion()
        val tx = TransactionTemplate(transactions)
        EntranceScope.within(EntranceScope.of(a)) {
            assertThatThrownBy {
                tx.execute {
                    jdbc.execute("SET LOCAL ROLE ${CapabilityClassLog.AGENT_ROLE}")
                    jdbc.update("DELETE FROM money.posting WHERE entrance_id = ?", a)
                }
            }.hasStackTraceContaining("permission denied")
        }
        EntranceScope.within(EntranceScope.System("test: even the login cannot change a row")) {
            assertThatThrownBy {
                jdbc.update("UPDATE agent.capability_class_log SET cls = 'AUTONOMOUS' WHERE entrance_id = ?", a)
            }.hasStackTraceContaining("none is changed or removed")
        }
    }
}
