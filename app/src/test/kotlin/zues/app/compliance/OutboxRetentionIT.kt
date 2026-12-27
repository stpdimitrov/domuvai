package zues.app.compliance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.modulith.events.CompletedEventPublications
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** The purge against the real outbox table (PM-SEC-005). Docker-gated — skips locally, runs in CI. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.compliance.outbox-retention=P10D"])
class OutboxRetentionIT {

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
        }
    }

    @Autowired lateinit var retention: OutboxRetention
    @Autowired lateinit var completed: CompletedEventPublications
    @Autowired lateinit var clock: Clock
    @Autowired lateinit var jdbc: JdbcTemplate

    private val now: Instant = Instant.now()

    private fun publication(published: Duration, completed: Duration?): UUID = UUID.randomUUID().also {
        jdbc.update(
            "INSERT INTO registry.event_publication (id, listener_id, event_type, serialized_event, publication_date, completion_date) VALUES (?, ?, ?, ?, ?, ?)",
            it, "test.listener", "java.lang.String", "\"x\"", Timestamp.from(now - published), completed?.let { age -> Timestamp.from(now - age) },
        )
    }

    private fun kept(): List<UUID> = jdbc.queryForList("SELECT id FROM registry.event_publication", UUID::class.java).filterNotNull()

    @Test
    fun `PM-SEC-005 a completed publication past the period is purged, a newer one and every incomplete one are kept`() {
        EntranceScope.within(EntranceScope.System("outbox retention test")) {
            val old = publication(Duration.ofDays(30), completed = Duration.ofDays(11))
            val recent = publication(Duration.ofDays(30), completed = Duration.ofDays(9))   // published long ago, delivered lately
            val stuck = publication(Duration.ofDays(400), completed = null)

            OutboxRetention(completed, clock, "").purge()
            assertThat(kept()).contains(old, recent, stuck)

            retention.purge()
            assertThat(kept()).contains(recent, stuck).doesNotContain(old)
        }
    }
}
