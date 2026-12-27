package zues.app.agent

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.hamcrest.Matchers.hasSize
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
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.EntranceScope
import zues.app.SharedPostgres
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
import java.util.UUID

private const val AI10_REALM = "https://id.example.test/realms/domuvai"

/**
 * The processing mode and the model provider's agreement over HTTP against real PostgreSQL (PM-AI-013, ADR-016 §2.9),
 * in a self-managed deployment: the administrator records the agreement; the manager records EXTERNAL_EU only once it
 * is in force, and reads the dated history back; a resident does neither; no entrance scope writes an agreement. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.issuer-uri=$AI10_REALM", "domuvai.auth.audience=domuvai-api", "domuvai.auth.mode=", "domuvai.auth.admins=operator-ai10"])
@AutoConfigureMockMvc
class AgentProviderAgreementIT {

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
    @Autowired lateinit var logins: Logins
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var clock: Clock

    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(clock.instant()))
    private fun person(entrance: UUID, name: String, subject: String): UUID =
        ownership.registerParty(RegisterParty(entrance, name)).also { logins.tie(AI10_REALM, subject, it) }

    /** An entrance with an owner `<tag>-owner` and `<tag>-manager` holding a BM mandate. */
    private fun entrance(tag: String): UUID {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 9", tag, "GA")).entranceId
        val (flat) = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000")))
        ownership.assignTitle(entrance, flat, AssignTitle(person(entrance, "Иван Петров", "$tag-owner"), "OWN", validFrom = "2020-01-01"))
        jdbc.update(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, ?, ?, ?, ?)",
            UUID.randomUUID(), entrance, "BM", person(entrance, "Мария Иванова", "$tag-manager"), today.minusMonths(1), today.plusMonths(11),
        )
        return entrance
    }

    private fun signedIn(subject: String) = jwt().jwt { it.subject(subject).issuer(AI10_REALM) }
    private fun postJson(path: String, body: Any, subject: String) =
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)).with(signedIn(subject)))

    private fun setMode(entrance: UUID, mode: String, subject: String) =
        postJson("/api/agent/entrances/$entrance/processing-mode", mapOf("mode" to mode, "reason" to "решение на управителя"), subject)

    private val agreement = mapOf(
        "provider" to "доставчик-ЕС", "locality" to "EXTERNAL_EU", "agreementRef" to "DPA-2026-1", "documentHash" to "d".repeat(64),
    )

    @Test
    fun `PM-AI-013 the endpoint records and reads back the dated history, and EXTERNAL_EU waits for a provider agreement in force`() {
        val a = entrance("P")
        mvc.perform(get("/api/agent/entrances/$a/processing-mode").with(signedIn("P-manager"))).andExpect(status().isOk)
            .andExpect(jsonPath("$.inForce").value("OFF")).andExpect(jsonPath("$.history.length()").value(0))
        setMode(a, "EXTERNAL_EU", "P-manager").andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-AI-013"))
        setMode(a, "LOCAL_ONLY", "P-manager").andExpect(status().isCreated).andExpect(jsonPath("$.inForceFrom").value(today.toString()))

        // the provider's agreement: the administrator's alone, and from tomorrow it is not yet in force
        postJson("/api/agent/provider-agreements", agreement + ("validFrom" to today.toString()), "P-manager").andExpect(status().isForbidden)
        postJson("/api/agent/provider-agreements", agreement + mapOf("provider" to "утрешен", "validFrom" to today.plusDays(1).toString()), "operator-ai10")
            .andExpect(status().isCreated)
        setMode(a, "EXTERNAL_EU", "P-manager").andExpect(status().isConflict)
        // a record dated before the provider's latest would be ignored: refused
        postJson("/api/agent/provider-agreements", agreement + mapOf("provider" to "утрешен", "validFrom" to today.toString()), "operator-ai10")
            .andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-AI-013"))
        postJson("/api/agent/provider-agreements", agreement + ("validFrom" to today.toString()), "operator-ai10").andExpect(status().isCreated)
            .andExpect(jsonPath("$.recordedBySubject").value("operator-ai10"))
        mvc.perform(get("/api/agent/provider-agreements").with(signedIn("operator-ai10"))).andExpect(status().isOk)
            .andExpect(jsonPath("$[?(@.provider == 'доставчик-ЕС')]", hasSize<Any>(1)))
            .andExpect(jsonPath("$[?(@.provider == 'утрешен')]", hasSize<Any>(1)))
        mvc.perform(get("/api/agent/provider-agreements").with(signedIn("P-owner"))).andExpect(status().isForbidden)

        setMode(a, "EXTERNAL_EU", "P-manager").andExpect(status().isCreated)
        mvc.perform(get("/api/agent/entrances/$a/processing-mode").with(signedIn("P-manager"))).andExpect(status().isOk)
            .andExpect(jsonPath("$.inForce").value("EXTERNAL_EU"))
            .andExpect(jsonPath("$.history.length()").value(2))
            .andExpect(jsonPath("$.history[0].mode").value("LOCAL_ONLY"))
            .andExpect(jsonPath("$.history[1].mode").value("EXTERNAL_EU"))
            .andExpect(jsonPath("$.history[1].role").value("BM"))
            .andExpect(jsonPath("$.history[1].bySubject").doesNotExist())   // the role, never the login
            .andExpect(jsonPath("$.history[1].inForceFrom").value(today.toString()))

        // a resident neither records nor reads the mode
        setMode(a, "OFF", "P-owner").andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-AI-013"))
        mvc.perform(get("/api/agent/entrances/$a/processing-mode").with(signedIn("P-owner"))).andExpect(status().isForbidden)
    }

    @Test
    fun `PM-AI-013 no entrance scope writes a provider agreement, and none is changed`() {
        val a = entrance("Q")
        assertThatThrownBy {
            EntranceScope.within(EntranceScope.of(a)) {
                jdbc.update(
                    """INSERT INTO agent.provider_agreement (id, provider, locality, agreement_ref, document_hash, valid_from, by_issuer, by_subject, recorded_at)
                       VALUES (?, 'x', 'EXTERNAL_EU', 'r', ?, ?, 'i', 's', now())""",
                    UUID.randomUUID(), "e".repeat(64), today,
                )
            }
        }.hasStackTraceContaining("row-level security")
        // another provider's, from next year: it puts nothing in force today for the other test
        postJson("/api/agent/provider-agreements", agreement + mapOf("provider" to "друг", "validFrom" to today.plusYears(1).toString()), "operator-ai10")
            .andExpect(status().isCreated)
        assertThatThrownBy { jdbc.update("UPDATE agent.provider_agreement SET valid_to = ?", today.plusDays(1)) }.hasMessageContaining("none is changed")
    }
}
