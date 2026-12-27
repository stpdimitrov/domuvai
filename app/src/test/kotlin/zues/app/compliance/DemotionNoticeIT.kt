package zues.app.compliance

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationEventPublisher
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.agent.Capability
import zues.app.agent.CapabilityClass
import zues.app.agent.CapabilityDemoted
import zues.app.identity_org.Logins
import zues.app.registry.AssignTitle
import zues.app.registry.OwnershipService
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegisterParty
import zues.app.registry.RegisterUnit
import zues.app.registry.RegistryService
import zues.kernel.toSofiaDate
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * The owner's notice of a demotion (PM-AI-014, #1236), from the agent's published event to the holder's read, against
 * real PostgreSQL. Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class DemotionNoticeIT {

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

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var json: ObjectMapper
    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var ownership: OwnershipService
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var logins: Logins
    @Autowired lateinit var sweep: ComplianceSweep
    @Autowired lateinit var events: ApplicationEventPublisher
    @Autowired lateinit var transactions: TransactionTemplate

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    private class Entrance(val id: UUID, val manager: String, val owner: String)

    private fun entrance(): Entrance {
        val id = registry.registerEntrance(RegisterEntrance("ул. Шипка 11", "А", "GA")).entranceId
        val (flat) = registry.registerUnits(id, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000")))
        val manager = "manager-${UUID.randomUUID()}"
        val owner = "owner-${UUID.randomUUID()}"
        val managerParty = ownership.registerParty(RegisterParty(id, "Мария Иванова")).also { logins.tie(realm, manager, it) }
        jdbc.update(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, 'BM', ?, ?, ?)",
            UUID.randomUUID(), id, managerParty, today.minusMonths(1), today.plusMonths(11),
        )
        val ownerParty = ownership.registerParty(RegisterParty(id, "Иван Петров")).also { logins.tie(realm, owner, it) }
        ownership.assignTitle(id, flat, AssignTitle(ownerParty, "OWN", validFrom = "2020-01-01"))
        return Entrance(id, manager, owner)
    }

    private fun demoted(entrance: UUID) = CapabilityDemoted(
        UUID.randomUUID(), entrance, Capability.DISPLAY_TALLY, CapabilityClass.HUMAN_RELEASE, today, "test", "test-model", "v1",
        4, 3, "0.5", "PT720H", "engine-1",
    )

    private fun deliver(event: CapabilityDemoted) {
        EntranceScope.within(EntranceScope.of(event.entranceId)) { transactions.executeWithoutResult { events.publishEvent(event) } }
        await().until {
            EntranceScope.within(EntranceScope.System("test: the outbox")) {
                jdbc.queryForObject("SELECT count(*) FROM event_publication WHERE completion_date IS NULL", Int::class.java)
            } == 0
        }
    }

    private fun token(subject: String) = jwt().jwt { it.subject(subject).issuer(realm) }

    private fun body(url: String, subject: String) =
        json.readTree(mvc.perform(get(url).with(token(subject))).andExpect(status().isOk).andReturn().response.contentAsString)

    private fun notices(of: Entrance) = body("/api/compliance/entrances/${of.id}/notices", of.manager)

    private fun count(table: String, entrance: UUID): Long = EntranceScope.within(EntranceScope.of(entrance)) {
        jdbc.queryForObject("SELECT count(*) FROM $table WHERE entrance_id = ?", Long::class.java, entrance)!!
    }

    @Test
    fun `PM-AI-014 a demotion notifies the entrance's holder once`() {
        val a = entrance()
        deliver(demoted(a.id))
        val notice = notices(a).single()
        assertThat(notice["capability"].asText()).isEqualTo("DISPLAY_TALLY")
        assertThat(notice["previousClass"].asText()).isEqualTo("AUTONOMOUS")
        assertThat(notice["newClass"].asText()).isEqualTo("HUMAN_RELEASE")
        assertThat(notice["demotedOn"].asText()).isEqualTo(today.toString())
        assertThat(listOf(notice["corrected"].asInt(), notice["released"].asInt())).containsExactly(3, 4)
        assertThat(notice["basisHash"].asText()).isEqualTo(ComplianceSweep.sha256(notice["basis"].asText()))
        assertThat(notice["engineVersion"].asText()).isEqualTo("engine-1")
        assertThat(notice["lawVersion"].asText()).isNotBlank()
        assertThat(notice.hasNonNull("seenAt")).isFalse()

        val seen = "/api/compliance/entrances/${a.id}/notices/${notice["id"].asText()}/seen"
        mvc.perform(post(seen).with(token(a.owner))).andExpect(status().isForbidden)
        mvc.perform(post(seen).with(token(a.manager))).andExpect(status().isCreated)
        mvc.perform(post(seen).with(token(a.manager))).andExpect(status().isOk)
        assertThat(count("compliance.demotion_notice_seen", a.id)).isEqualTo(1)
        assertThat(notices(a).single().hasNonNull("seenAt")).isTrue()
        mvc.perform(get("/api/compliance/entrances/${a.id}/notices").with(token(a.owner))).andExpect(status().isForbidden)
        // added, never changed: refused to the deployment's own work too
        EntranceScope.within(EntranceScope.System("test: append-only")) {
            listOf("compliance.demotion_notice", "compliance.demotion_notice_seen").forEach { table ->
                listOf("UPDATE $table SET entrance_id = entrance_id", "DELETE FROM $table", "TRUNCATE $table CASCADE").forEach { sql ->
                    assertThatThrownBy { jdbc.update(sql) }.describedAs(sql).hasStackTraceContaining("never changed nor removed")
                }
            }
        }
    }

    @Test
    fun `PM-AI-014 a replayed event raises no second notice`() {
        val a = entrance()
        val event = demoted(a.id)
        deliver(event)
        deliver(event)
        assertThat(count("compliance.demotion_notice", a.id)).isEqualTo(1)
    }

    @Test
    fun `PM-AI-014 a demotion notice is not an overdue legal obligation`() {
        val a = entrance()
        sweep.run()
        val reads = listOf("health", "filings", "obligations", "penalty-risks").map { "/api/compliance/entrances/${a.id}/$it" }
        val before = reads.map { body(it, a.manager) }
        val tasks = count("compliance.statutory_task", a.id)
        deliver(demoted(a.id))
        assertThat(notices(a)).hasSize(1)
        assertThat(reads.map { body(it, a.manager) }).isEqualTo(before)
        assertThat(count("compliance.statutory_task", a.id)).isEqualTo(tasks)
    }

    @Test
    fun `PM-AI-014 another entrance cannot read the notice`() {
        val a = entrance()
        val b = entrance()
        deliver(demoted(a.id))
        val id = notices(a).single()["id"].asText()
        assertThat(notices(b)).isEmpty()
        mvc.perform(get("/api/compliance/entrances/${a.id}/notices").with(token(b.manager))).andExpect(status().isForbidden)
        mvc.perform(post("/api/compliance/entrances/${b.id}/notices/$id/seen").with(token(b.manager))).andExpect(status().isNotFound)
        EntranceScope.within(EntranceScope.of(b.id)) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM compliance.demotion_notice", Long::class.java)).isZero()
        }
    }
}
