package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataAccessException
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.SharedPostgres
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** The release of an agent-drafted notice on a real Postgres: kept as entered, and a notice of agent origin needs it. Docker-gated. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.mode=off"])
class NoticeReleasePersistenceIT {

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

    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var aggregates: JdbcAggregateTemplate
    @Autowired lateinit var releases: NoticeReleaseRepository

    private val now = Instant.now().truncatedTo(ChronoUnit.MICROS)
    private val text = "ПОКАНА: управителят свиква общо събрание на 15.01.2027 от 18:30 ч."

    private fun seeded(): Triple<UUID, UUID, UUID> {
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, ?)", it, "ул. Шипка 1") }
        val entrance = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'А', 'GA')", it, condominium) }
        val parties = List(2) { UUID.randomUUID().also { p -> jdbc.update("INSERT INTO registry.party (id, full_name, entrance_id) VALUES (?, ?, ?)", p, "Лице $it", entrance) } }
        val assembly = aggregates.insert(Assembly(
            UUID.randomUUID(), entrance, parties[0], "BM", now.plus(20, ChronoUnit.DAYS), "фоайето", "IN_PERSON", "DRAFT", false, null,
            convenedLoginIssuer = "https://id.example.test", convenedLoginSubject = "login-manager",
        ))
        return Triple(entrance, assembly.id, parties[0]).also { coSignatory = parties[1] }
    }
    private var coSignatory: UUID = UUID(0, 0)

    private fun release(entrance: UUID, assembly: UUID, by: UUID, content: String = text) = NoticeRelease(
        UUID.randomUUID(), entrance, assembly, UUID.randomUUID(), sha256Of(text), content, sha256Of(content), by, "https://id.example.test", "login-manager",
        "BM", now, now.plus(20, ChronoUnit.DAYS), "фоайето", "1. Отчет", """{"rules":["PM-GA-004"],"sources":[]}""", "ab".repeat(32), "1.9", "engine-test",
    )

    private fun posting(entrance: UUID, assembly: UUID, by: UUID, proposalId: UUID?, releaseId: UUID?, agenda: String = "1. Отчет") = NoticePosting(
        UUID.randomUUID(), entrance, assembly, now, by, coSignatory, "3f".repeat(32), now.plus(20, ChronoUnit.DAYS), "фоайето", agenda, now,
        loginIssuer = "https://id.example.test", loginSubject = "login-manager", proposalId = proposalId, noticeReleaseId = releaseId,
    )

    @Test
    fun `PM-AI-002 an agent-originated notice without its release row is refused by the database`() {
        val (entrance, assembly, manager) = seeded()
        val kept = aggregates.insert(release(entrance, assembly, manager))
        assertThatThrownBy { aggregates.insert(posting(entrance, assembly, manager, kept.proposalId, null, agenda = "1. Друго")) }
            .hasStackTraceContaining("notice_posting_agent_origin_released")
        assertThatThrownBy { aggregates.insert(posting(entrance, assembly, manager, UUID.randomUUID(), kept.id)) }   // another proposal's release
            .hasStackTraceContaining("notice_posting_release_of_its_proposal")
        val (_, other, _) = seeded()
        assertThatThrownBy { aggregates.insert(posting(entrance, other, manager, kept.proposalId, kept.id)) }   // another assembly's release
            .hasStackTraceContaining("notice_posting_release_of_its_proposal")
        // origin is not the caller's to declare: the notice the release states, posted naming no release
        assertThatThrownBy { aggregates.insert(posting(entrance, assembly, manager, null, null)) }.hasStackTraceContaining("notice_posting_names_its_release")
        // the release names an agenda the posting does not state (an item taken off since)
        assertThatThrownBy { aggregates.insert(posting(entrance, assembly, manager, kept.proposalId, kept.id, agenda = "1. Друго")) }
            .hasStackTraceContaining("notice_posting_states_its_release")
        val posted = aggregates.insert(posting(entrance, assembly, manager, kept.proposalId, kept.id))
        assertThat(jdbc.queryForObject("SELECT notice_release_id FROM assembly.notice_posting WHERE id = ?", UUID::class.java, posted.id)).isEqualTo(kept.id)
        aggregates.insert(posting(entrance, assembly, manager, null, null, agenda = "1. Друго"))   // a person's notice of another agenda names neither
    }

    @Test
    fun `PM-AI-002 a release keeps the exact content approved - its hash is the content's, and it is never changed`() {
        val (entrance, assembly, manager) = seeded()
        val edited = aggregates.insert(release(entrance, assembly, manager, "$text\n2. Разни"))
        assertThat(jdbc.queryForObject("SELECT proposed_hash <> content_hash FROM assembly.notice_release WHERE id = ?", Boolean::class.java, edited.id)).isTrue()
        assertThatThrownBy { aggregates.insert(release(entrance, assembly, manager).copy(contentHash = "00".repeat(32))) }
            .hasStackTraceContaining("notice_release_hash_is_the_content")
        assertThat(releases.findByAssemblyId(assembly).map { it.id }).containsExactly(edited.id)
        for (change in listOf("UPDATE assembly.notice_release SET content = 'x' WHERE id = '${edited.id}'",
            "DELETE FROM assembly.notice_release WHERE id = '${edited.id}'", "TRUNCATE assembly.notice_release CASCADE")) {
            assertThatThrownBy { jdbc.execute(change) }.isInstanceOf(DataAccessException::class.java)
        }
    }
}
