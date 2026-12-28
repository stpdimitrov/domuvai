package zues.app.agent

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.agent.internal.CapabilityDemotion
import zues.app.agent.internal.Rate
import zues.app.identity_org.Logins
import zues.app.registry.AssignTitle
import zues.app.registry.OwnershipService
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegisterParty
import zues.app.registry.RegisterUnit
import zues.app.registry.RegistryService
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.util.UUID

/**
 * The route to the human manager against real PostgreSQL (PM-AI-011 ⚠, ADR-016 §2.10): every answer discloses the
 * assistant and names its interaction; its asker hands it on once; the entrance's manager lists it, and only theirs;
 * every read is kept; the rate is counted (PM-AI-014). The model is off. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class AgentEscalationIT {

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
            // PM-AI-014: unset, nothing runs AUTONOMOUS — the fixture's product settings, not law
            registry.add("domuvai.agent.demotion.correction-threshold") { "0.5" }
            registry.add("domuvai.agent.demotion.window") { "P30D" }
        }
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var json: ObjectMapper
    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var ownership: OwnershipService
    @Autowired lateinit var logins: Logins
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var demotion: CapabilityDemotion
    @Autowired lateinit var clock: Clock
    @Autowired lateinit var transactions: TransactionTemplate

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(clock.instant()))

    private fun person(entrance: UUID, name: String, subject: String): UUID =
        ownership.registerParty(RegisterParty(entrance, name)).also { logins.tie(realm, subject, it) }

    /** An entrance with two owners, `<tag>-owner-1` and `<tag>-owner-2`, and `<tag>-manager` holding a mandate of [body]. */
    private fun entrance(tag: String, body: String = "BM"): UUID {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 7", tag, "GA")).entranceId
        val (flat1, flat2) = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "60.0000"), RegisterUnit("ап. 2", "APARTMENT", idealParts = "40.0000")))
        ownership.assignTitle(entrance, flat1, AssignTitle(person(entrance, "Иван Петров", "$tag-owner-1"), "OWN", validFrom = "2020-01-01"))
        ownership.assignTitle(entrance, flat2, AssignTitle(person(entrance, "Георги Стоянов", "$tag-owner-2"), "OWN", validFrom = "2020-01-01"))
        jdbc.update(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, ?, ?, ?, ?)",
            UUID.randomUUID(), entrance, body, person(entrance, "Мария Иванова", "$tag-manager"), today.minusMonths(1), today.plusMonths(11),
        )
        return entrance
    }

    private fun signedIn(subject: String) = jwt().jwt { it.subject(subject).issuer(realm) }

    /** Asks, and returns the interaction the answer names. */
    private fun ask(entrance: UUID, subject: String): UUID {
        val body = mvc.perform(
            post("/api/agent/entrances/$entrance/ask").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(mapOf("question" to "Кога е събранието?")))
                .with(signedIn(subject)),
        ).andExpect(status().isOk)
            .andExpect(jsonPath("$.disclosure.automated").value(true))
            .andExpect(jsonPath("$.disclosure.text").value(AGENT_DISCLOSURE))
            .andExpect(jsonPath("$.disclosure.escalation.path").value("/api/agent/entrances/$entrance/escalations"))
            .andReturn().response.contentAsString
        val tree = json.readTree(body)
        assertThat(tree["disclosure"]["escalation"]["interactionId"].asText()).isEqualTo(tree["interactionId"].asText())
        return UUID.fromString(tree["interactionId"].asText())
    }

    private fun escalate(entrance: UUID, subject: String, interaction: UUID) =
        mvc.perform(
            post("/api/agent/entrances/$entrance/escalations").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(mapOf("interactionId" to interaction))).with(signedIn(subject)),
        )

    private fun list(entrance: UUID, subject: String) = mvc.perform(get("/api/agent/entrances/$entrance/escalations").with(signedIn(subject)))

    private fun rows(entrance: UUID, table: String): List<Map<String, Any?>> = EntranceScope.within(EntranceScope.of(entrance)) {
        jdbc.queryForList("SELECT * FROM agent.$table WHERE entrance_id = ?", entrance)
    }

    @Test
    fun `PM-AI-011 every answer discloses the assistant and offers the route to the manager`() {
        val a = entrance("A")
        val asked = ask(a, "A-owner-1")
        escalate(a, "A-owner-1", asked).andExpect(status().isCreated).andExpect(jsonPath("$.created").value(true))
        assertThat(rows(a, "escalation").map { it["interaction_id"] }).containsExactly(asked)
    }

    @Test
    fun `PM-AI-011 an escalation reaches the entrance's manager list and no other entrance's`() {
        val a = entrance("B")
        val b = entrance("C")
        val asked = ask(a, "B-owner-1")
        escalate(a, "B-owner-1", asked).andExpect(status().isCreated)
        list(a, "B-manager").andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].interactionId").value(asked.toString()))
            .andExpect(jsonPath("$[0].question").value("Кога е събранието?"))
            .andExpect(jsonPath("$[0].escalatedBySubject").value("B-owner-1"))
            .andExpect(jsonPath("$[0].answer").doesNotExist())   // what the asker was told is theirs to read, not the list's
        list(b, "C-manager").andExpect(status().isOk).andExpect(jsonPath("$.length()").value(0))
        // another entrance's manager, and an owner, are refused the list
        list(a, "C-manager").andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-AI-011"))
        list(a, "B-owner-1").andExpect(status().isForbidden)
        // every read is kept, with what it showed (PM-SEC-004); a refused one shows nothing and is not a read
        val reads = rows(a, "escalation_read")
        assertThat(reads.map { it["read_by_subject"] to it["role"] }).containsExactly("B-manager" to "BM")
        assertThat(reads.single()["escalations"].toString()).contains(rows(a, "escalation").single()["id"].toString())
        assertThat(rows(b, "escalation_read").map { it["read_by_subject"] }).containsExactly("C-manager")
    }

    @Test
    fun `PM-AI-011 an entrance run by a board - no manager - has its escalations read by the board`() {
        val a = entrance("H", body = "MB")
        val asked = ask(a, "H-owner-1")
        escalate(a, "H-owner-1", asked).andExpect(status().isCreated)
        list(a, "H-manager").andExpect(status().isOk).andExpect(jsonPath("$[0].interactionId").value(asked.toString()))
        assertThat(rows(a, "escalation_read").map { it["role"] }).containsExactly("MB")
    }

    @Test
    fun `PM-SEC-004 an escalation and a read of them are added, never changed, removed or emptied`() {
        val a = entrance("I")
        escalate(a, "I-owner-1", ask(a, "I-owner-1")).andExpect(status().isCreated)
        list(a, "I-manager").andExpect(status().isOk)
        EntranceScope.within(EntranceScope.System("test: even the login cannot change a row")) {
            for (table in listOf("agent.escalation", "agent.escalation_read")) {
                for (sql in listOf("UPDATE $table SET entrance_id = entrance_id", "DELETE FROM $table")) {
                    assertThatThrownBy { jdbc.execute(sql) }.describedAs(sql).hasStackTraceContaining("none is changed or removed")
                }
            }
        }
        EntranceScope.within(EntranceScope.System("test: neither table is emptied")) {
            assertThatThrownBy { jdbc.execute("TRUNCATE agent.escalation_read") }.hasStackTraceContaining("none is changed or removed")
            // the marks' key makes this a CASCADE, whose own trigger raises the same words: it is off here, and rolled back,
            // so only escalation_not_emptied is left to refuse
            transactions.executeWithoutResult { tx ->
                tx.setRollbackOnly()
                jdbc.execute("ALTER TABLE agent.escalation_mark DISABLE TRIGGER escalation_mark_not_emptied")
                assertThatThrownBy { jdbc.execute("TRUNCATE agent.escalation CASCADE") }.hasStackTraceContaining("none is changed or removed")
            }
        }
        assertThat(rows(a, "escalation")).hasSize(1)
        assertThat(rows(a, "escalation_read")).hasSize(1)
    }

    @Test
    fun `PM-AI-011 a second escalation of the same interaction writes nothing`() {
        val a = entrance("D")
        val asked = ask(a, "D-owner-1")
        val first = json.readTree(escalate(a, "D-owner-1", asked).andExpect(status().isCreated).andReturn().response.contentAsString)
        escalate(a, "D-owner-1", asked).andExpect(status().isOk)
            .andExpect(jsonPath("$.created").value(false)).andExpect(jsonPath("$.escalationId").value(first["escalationId"].asText()))
        assertThat(rows(a, "escalation")).hasSize(1)
    }

    @Test
    fun `PM-AI-011 another person's interaction is refused`() {
        val a = entrance("E")
        val b = entrance("F")
        val asked = ask(a, "E-owner-1")
        escalate(a, "E-owner-2", asked).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-AI-006"))
        escalate(a, "E-manager", asked).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-AI-006"))
        // from another entrance's path it is not found there, and that entrance's people are refused before any read
        escalate(b, "F-owner-1", asked).andExpect(status().isNotFound)
        escalate(a, "a-login-tied-to-nobody", asked).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-AI-011"))
        assertThat(rows(a, "escalation")).isEmpty()
        assertThat(rows(b, "escalation")).isEmpty()
    }

    private fun escalationId(entrance: UUID, subject: String, question: UUID): UUID =
        UUID.fromString(json.readTree(escalate(entrance, subject, question).andExpect(status().isCreated).andReturn().response.contentAsString)["escalationId"].asText())

    private fun mark(entrance: UUID, subject: String, escalation: UUID, what: String, reason: String? = null) = mvc.perform(
        post("/api/agent/entrances/$entrance/escalations/$escalation/$what").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsString(mapOf("reason" to reason))).with(signedIn(subject)),
    )

    private fun notices(entrance: UUID, subject: String) = mvc.perform(get("/api/compliance/entrances/$entrance/escalation-notices").with(signedIn(subject)))

    /** The listener runs after the commit, off the request's thread. */
    private fun awaitNotice(entrance: UUID) = await().until {
        EntranceScope.within(EntranceScope.of(entrance)) {
            jdbc.queryForObject("SELECT count(*) FROM compliance.escalation_notice WHERE entrance_id = ?", Int::class.java, entrance)
        } == 1
    }

    @Test
    fun `PM-AI-011 an escalation is delivered to the manager as a notice naming its id and time, never the question`() {
        val a = entrance("J")
        val id = escalationId(a, "J-owner-1", ask(a, "J-owner-1"))
        awaitNotice(a)
        val body = notices(a, "J-manager").andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].escalationId").value(id.toString()))
            .andExpect(jsonPath("$[0].escalatedAt").isNotEmpty)
            .andReturn().response.contentAsString
        assertThat(body).doesNotContain("Кога е събранието?", "J-owner-1")
    }

    @Test
    fun `PM-SEC-004 an escalation notice is added, never changed, removed or emptied`() {
        val a = entrance("N")
        escalate(a, "N-owner-1", ask(a, "N-owner-1")).andExpect(status().isCreated)
        awaitNotice(a)
        EntranceScope.within(EntranceScope.System("test: even the login cannot change a row")) {
            for (sql in listOf(
                "UPDATE compliance.escalation_notice SET entrance_id = entrance_id",
                "DELETE FROM compliance.escalation_notice",
                "TRUNCATE compliance.escalation_notice",
            )) {
                assertThatThrownBy { jdbc.execute(sql) }.describedAs(sql).hasStackTraceContaining("an escalation notice is a record")
            }
        }
    }

    @Test
    fun `PM-AI-011 a reader who is not the entrance's manager or board is refused the notices and the marks`() {
        val a = entrance("K")
        val other = entrance("L")
        val id = escalationId(a, "K-owner-1", ask(a, "K-owner-1"))
        for (subject in listOf("K-owner-1", "L-manager")) {
            notices(a, subject).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-AI-011"))
            mark(a, subject, id, "read").andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-AI-011"))
            mark(a, subject, id, "close", "x").andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-AI-011"))
        }
        // another entrance's manager, on their own path, finds no such escalation
        mark(other, "L-manager", id, "read").andExpect(status().isNotFound)
        assertThat(rows(a, "escalation_mark")).isEmpty()
    }

    @Test
    fun `PM-AI-011 a read mark and a close are added once each, the reason sealed, and never changed`() {
        val a = entrance("M")
        val id = escalationId(a, "M-owner-1", ask(a, "M-owner-1"))
        mark(a, "M-manager", id, "read").andExpect(status().isCreated)
        mark(a, "M-manager", id, "read").andExpect(status().isOk).andExpect(jsonPath("$.created").value(false))
        mark(a, "M-manager", id, "close", " ").andExpect(status().isBadRequest)
        mark(a, "M-manager", id, "close", "я".repeat(501)).andExpect(status().isBadRequest)
        mark(a, "M-manager", id, "close", "Отговорено по телефона").andExpect(status().isCreated)
        mark(a, "M-manager", id, "close", "я".repeat(500)).andExpect(status().isOk).andExpect(jsonPath("$.created").value(false))
        list(a, "M-manager").andExpect(status().isOk)
            .andExpect(jsonPath("$[0].readAt").isNotEmpty)
            .andExpect(jsonPath("$[0].closedAt").isNotEmpty)
            .andExpect(jsonPath("$[0].closeReason").value("Отговорено по телефона"))
        val marks = rows(a, "escalation_mark")
        assertThat(marks.map { it["kind"] }).containsExactlyInAnyOrder("READ", "CLOSED")
        assertThat(marks.mapNotNull { it["reason_sealed"] as ByteArray? }.single().toString(Charsets.UTF_8)).doesNotContain("Отговорено")
        EntranceScope.within(EntranceScope.System("test: even the login cannot change a row")) {
            for (sql in listOf("UPDATE agent.escalation_mark SET role = role", "DELETE FROM agent.escalation_mark", "TRUNCATE agent.escalation_mark")) {
                assertThatThrownBy { jdbc.execute(sql) }.describedAs(sql).hasStackTraceContaining("none is changed or removed")
            }
        }
    }

    @Test
    fun `PM-AI-014 the escalation rate is measured per capability and model version`() {
        val a = entrance("G")
        val asked = ask(a, "G-owner-1")
        ask(a, "G-owner-2")
        ask(a, "G-owner-1")
        escalate(a, "G-owner-1", asked).andExpect(status().isCreated)
        // a refused question still names its interaction, disclosed as an answer is; escalated, it is listed but not counted
        val refusedBody = mvc.perform(
            post("/api/agent/entrances/$a/ask").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(mapOf("question" to "А този обект?", "unitId" to UUID.randomUUID()))).with(signedIn("G-owner-1")),
        ).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-AI-006"))
            .andExpect(jsonPath("$.disclosure.automated").value(true))
            .andExpect(jsonPath("$.disclosure.escalation.path").value("/api/agent/entrances/$a/escalations"))
            .andReturn().response.contentAsString
        val refused = UUID.fromString(json.readTree(refusedBody)["interactionId"].asText())
        escalate(a, "G-owner-1", refused).andExpect(status().isCreated)
        list(a, "G-manager").andExpect(jsonPath("$.length()").value(2))
        val since = clock.instant().minus(Duration.ofDays(30))
        val (metrics, otherModel, otherCapability) = EntranceScope.within(EntranceScope.of(a)) {
            Triple(
                demotion.metrics(a, Capability.ANSWER_GROUNDED_QUESTION, OffModel.identity, since),
                demotion.metrics(a, Capability.ANSWER_GROUNDED_QUESTION, ModelIdentity("test", "test-model", "v1"), since),
                demotion.metrics(a, Capability.DISPLAY_TALLY, OffModel.identity, since),
            )
        }
        assertThat(metrics.escalation).isEqualTo(Rate.Measured(1, 3))
        assertThat(otherModel.escalation).isEqualTo(Rate.Measured(0, 0))
        assertThat(otherCapability.escalation).isEqualTo(Rate.Measured(0, 0))
        // no demotion on escalation: nothing is recorded in the class log
        assertThat(rows(a, "capability_class_log")).isEmpty()
    }
}
