package zues.app.agent

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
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
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
import zues.app.agent.internal.InteractionLog
import zues.app.identity_org.Logins
import zues.app.registry.AssignTitle
import zues.app.registry.OwnershipService
import zues.app.registry.RegisterEntrance
import zues.app.registry.RegisterParty
import zues.app.registry.RegisterUnit
import zues.app.registry.RegistryService
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * The audited read of an interaction's evidence against real PostgreSQL (#1369; PM-AI-007, PM-SEC-004): the entrance's
 * manager or board reads it opened through the cipher, through the policy's matrix alone (ADR-002); every attempt is
 * kept, who asked for which interaction, how it was decided and when; a refused one shows nothing. The model is off. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class AgentInteractionReadIT {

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
    @Autowired lateinit var clock: Clock
    @Autowired lateinit var transactions: PlatformTransactionManager
    @Autowired lateinit var interactions: InteractionLog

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

    private fun evidence(entrance: UUID, interaction: UUID, subject: String) =
        mvc.perform(get("/api/agent/entrances/$entrance/interactions/$interaction/evidence").with(signedIn(subject)))

    private fun rows(entrance: UUID): List<Map<String, Any?>> = EntranceScope.within(EntranceScope.of(entrance)) {
        jdbc.queryForList("SELECT * FROM agent.interaction_read WHERE entrance_id = ? ORDER BY read_at, id", entrance)
    }

    @Test
    fun `PM-AI-007 the manager reads an interaction's evidence opened, and the read is kept - who, which and when`() {
        val a = entrance("R1")
        val asked = ask(a, "R1-owner-1")
        val before = clock.instant()
        val shown = evidence(a, asked, "R1-manager").andExpect(status().isOk)
            .andExpect(jsonPath("$.interactionId").value(asked.toString()))
            .andExpect(jsonPath("$.question").value("Кога е събранието?"))   // opened from its sealed column, checked against its hash
            .andReturn().response.contentAsString
        // every word the evidence keeps, as the log opens it — nothing more, nothing less
        val kept = EntranceScope.within(EntranceScope.of(a)) { interactions.text(asked) }!!
        val tree = json.readTree(shown)
        assertThat(listOf("question", "prompt", "reply", "output", "released").map { tree[it]?.takeUnless { n -> n.isNull }?.asText() })
            .isEqualTo(listOf(kept.question, kept.prompt, kept.reply, kept.output, kept.released))
        assertThat(rows(a).single()["read_by_subject"]).isEqualTo("R1-manager")
        evidence(a, asked, "R1-manager")   // a second read, for below
        val read = rows(a).first()
        assertThat(read["interaction_id"]).isEqualTo(asked)
        assertThat(read["read_by_issuer"] to read["read_by_subject"]).isEqualTo(realm to "R1-manager")
        assertThat(read["role"]).isEqualTo("BM")
        assertThat(read["outcome"] to read["rule_id"]).isEqualTo("SERVED" to "PM-AI-007")
        assertThat((read["read_at"] as java.sql.Timestamp).toInstant()).isAfterOrEqualTo(before.minusSeconds(1))
        // the second read is a second row: every read is kept, never folded into the first
        assertThat(rows(a).map { it["read_by_subject"] }).containsExactly("R1-manager", "R1-manager")
    }

    @Test
    fun `PM-AI-007 the read serves the sources, the model, the basis, the versions and the releasing human as stored`() {
        val a = entrance("R6")
        // an interaction that retrieved records: a row as the module adds one, with no words
        val released = UUID.randomUUID()
        val sources = listOf(UUID.randomUUID(), UUID.randomUUID()).sorted()
        val unreleased = ask(a, "R6-owner-2")
        val releasedAt = clock.instant().truncatedTo(ChronoUnit.MILLIS)
        EntranceScope.within(EntranceScope.of(a)) {
            TransactionTemplate(transactions).executeWithoutResult {
                jdbc.execute("SET LOCAL ROLE domuvai_agent")   // the one role that adds a row or a release, as the module does
                jdbc.update(
                    """INSERT INTO agent.interaction (id, entrance_id, requested_by_issuer, requested_by_subject, capability, cls, retrieved,
                         basis, basis_hash, model_provider, model_id, model_version, law_version, engine_version, verdict, created_at)
                       VALUES (?, ?, ?, ?, 'QA', 'AUTONOMOUS', ?::json, '{}', encode(sha256(convert_to('{}', 'UTF8')), 'hex'),
                         'off', 'off', 'off', 'catalogue', 'engine', 'NOT_RUN', now())""",
                    released, a, realm, "R6-owner-1", json.writeValueAsString(sources),
                )
                jdbc.update(
                    """INSERT INTO agent.interaction_release (id, interaction_id, entrance_id, release_ref, released_by_issuer,
                         released_by_subject, released_at, content_hash, corrected) VALUES (?, ?, ?, ?, ?, ?, ?, ?, true)""",
                    UUID.randomUUID(), released, a, "assembly.notice_release:$released", realm, "R6-manager", java.sql.Timestamp.from(releasedAt), "0".repeat(64),
                )
            }
        }
        for (interaction in listOf(released, unreleased)) {
            val stored = EntranceScope.within(EntranceScope.of(a)) {
                jdbc.queryForMap(
                    """SELECT retrieved::text AS retrieved, model_provider, model_id, model_version, basis::text AS basis, basis_hash,
                         law_version, engine_version FROM agent.interaction WHERE id = ?""",
                    interaction,
                )
            }
            val tree = json.readTree(evidence(a, interaction, "R6-manager").andExpect(status().isOk).andReturn().response.contentAsString)
            assertThat(tree["retrieved"].map { it.asText() }).isEqualTo(json.readTree(stored["retrieved"] as String).map { it.asText() })
            val fields = listOf(
                "modelProvider" to "model_provider", "modelId" to "model_id", "modelVersion" to "model_version", "basis" to "basis",
                "basisHash" to "basis_hash", "lawVersion" to "law_version", "engineVersion" to "engine_version",
            )
            for ((served, column) in fields) assertThat(tree[served].asText()).describedAs(served).isEqualTo(stored[column])
            if (interaction == unreleased) {
                assertThat(tree["releases"]).isEmpty()
            } else {
                assertThat(tree["retrieved"].map { UUID.fromString(it.asText()) }).isNotEmpty().isEqualTo(sources)
                val by = tree["releases"].single()
                assertThat(listOf("releaseRef", "releasedByIssuer", "releasedBySubject").map { by[it].asText() })
                    .containsExactly("assembly.notice_release:$released", realm, "R6-manager")
                assertThat(java.time.Instant.parse(by["releasedAt"].asText())).isEqualTo(releasedAt)
                assertThat(by["contentHash"].asText()).isEqualTo("0".repeat(64))
                assertThat(by["corrected"].asBoolean()).isTrue()
                assertThat(by["contentHashKeyed"].asBoolean()).isFalse()
            }
        }
    }

    @Test
    fun `PM-AI-007 an entrance run by a board has an interaction's evidence read by the board`() {
        val a = entrance("R2", body = "MB")
        evidence(a, ask(a, "R2-owner-1"), "R2-manager").andExpect(status().isOk)
        assertThat(rows(a).map { it["role"] }).containsExactly("MB")
    }

    @Test
    fun `PM-AI-007 a refused reader is shown nothing, and the refusal is kept - who, which, the rule and when`() {
        val a = entrance("R3")
        val b = entrance("R4")
        val asked = ask(a, "R3-owner-1")
        val refused = listOf("R3-owner-1", "R3-owner-2", "R4-manager", "a-login-tied-to-nobody")
        // the asker as such, another owner, another entrance's manager and a login tied to nobody: refused before any read, naming the rule
        for (subject in refused)
            evidence(a, asked, subject).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-AI-007"))
                .andExpect(jsonPath("$.question").doesNotExist())
        // each refusal is committed, though the request failed: one row per attempt, with no role and the rule that refused it
        val kept = rows(a)
        assertThat(kept.map { it["read_by_subject"] }).containsExactlyInAnyOrderElementsOf(refused)
        assertThat(kept).allSatisfy {
            assertThat(it["outcome"]).isEqualTo("REFUSED")
            assertThat(it["interaction_id"]).isEqualTo(asked)
            assertThat(it["read_by_issuer"]).isEqualTo(realm)
            assertThat(it["rule_id"]).isEqualTo("PM-AI-007")
            assertThat(it["role"]).isNull()
            assertThat(it["read_at"]).isNotNull()
        }
        // from another entrance's path the interaction is not there, even for that entrance's own manager: nothing was read
        evidence(b, asked, "R4-manager").andExpect(status().isNotFound).andExpect(jsonPath("$.rule").value("PM-AI-007"))
        evidence(a, UUID.randomUUID(), "R3-manager").andExpect(status().isNotFound)
        assertThat(rows(a).map { it["outcome"] }.distinct()).containsExactly("REFUSED")
        assertThat(rows(b)).isEmpty()
    }

    @Test
    fun `PM-SEC-004 a read of an interaction's evidence is added, never changed, removed or emptied`() {
        val a = entrance("R5")
        evidence(a, ask(a, "R5-owner-1"), "R5-manager").andExpect(status().isOk)
        EntranceScope.within(EntranceScope.System("test: even the login cannot change a row")) {
            for (sql in listOf("UPDATE agent.interaction_read SET role = 'MB'", "DELETE FROM agent.interaction_read", "TRUNCATE agent.interaction_read")) {
                assertThatThrownBy { jdbc.execute(sql) }.describedAs(sql).hasStackTraceContaining("none is changed or removed")
            }
        }
        assertThat(rows(a).single()["role"]).isEqualTo("BM")
    }
}
