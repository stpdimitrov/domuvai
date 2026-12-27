package zues.app.assembly

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.SharedPostgres
import zues.app.identity_org.Logins
import zues.app.ordinaryMeetingAt
import zues.kernel.toSofiaDate
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

private const val REALM_POSTED = "https://id.example.test/realms/domuvai"
private const val OPERATOR_POSTED = "operator-posted"

/**
 * The notices posted at the entrance, on a real Postgres, the real registry and the real policy, through the HTTP layer
 * with sign-in configured (SEC-OCC4): an occupant — a household member the book ties to a party — reads each
 * assembly's invitation and the notice that its protocol was posted, and nothing beside them. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.issuer-uri=$REALM_POSTED", "domuvai.auth.audience=domuvai-api", "domuvai.auth.mode=", "domuvai.auth.admins=$OPERATOR_POSTED"])
@AutoConfigureMockMvc
class PostedNoticesIT {

    companion object {
        @JvmStatic
        val postgres = SharedPostgres.database()

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,app,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username") { postgres.username }
            registry.add("spring.datasource.password") { postgres.password }
        }
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var json: ObjectMapper
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var logins: Logins

    private fun signed(login: String) = jwt().jwt { it.subject(login).issuer(REALM_POSTED) }

    private fun created(login: String, path: String, body: String, keyed: Boolean = false): JsonNode {
        val request = MockMvcRequestBuilders.post(path).contentType(MediaType.APPLICATION_JSON).content(body).with(signed(login))
        if (keyed) request.header("Idempotency-Key", UUID.randomUUID().toString())
        return json.readTree(mvc.perform(request).andExpect(status().isCreated).andReturn().response.contentAsString)
    }

    private fun read(login: String, path: String) = mvc.perform(MockMvcRequestBuilders.get(path).with(signed(login)))

    private fun entrance(): UUID =
        UUID.fromString(created(OPERATOR_POSTED, "/api/registry/entrances", """{"address":"ул. Шипка 14","label":"А","managementForm":"GA"}""").get("entranceId").asText())

    private fun person(name: String, entranceId: UUID): UUID =
        UUID.fromString(created(OPERATOR_POSTED, "/api/registry/parties", """{"entranceId":"$entranceId","fullName":"$name"}""").get("partyId").asText())
            .also { logins.tie(REALM_POSTED, "login-$it", it) }

    @Test
    fun `PM-SEC-002 an occupant reads the notices posted at the entrance and nothing beside them — not another entrance's, not the full assembly read`() {
        val entranceId = entrance()
        val ana = person("Ана Колева", entranceId)
        val manager = person("Иван Петров", entranceId)
        val occupant = person("Мария Петрова", entranceId)
        jdbc.update(
            sofiaDated("INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (gen_random_uuid(), ?, 'BM', ?, current_date - 30, current_date + 300)"),
            entranceId, manager,
        )
        val m = "login-$manager"
        val unit = created(m, "/api/registry/entrances/$entranceId/units", """{"units":[{"designation":"ап. 1","unitType":"FLAT","idealParts":"100.0000","separateEntrance":false}]}""")
            .get("unitIds")[0].asText()
        created(m, "/api/registry/entrances/$entranceId/units/$unit/titles", """{"partyId":"$ana","titleRole":"OWN","share":"1","validFrom":"2025-01-01"}""")
        val today = LocalDate.parse(toSofiaDate(Instant.now()))
        jdbc.update(
            "INSERT INTO registry.household_member (id, entrance_id, unit_id, party_id, is_child_under_6, valid_from) VALUES (?, ?, ?::uuid, ?, false, ?)",
            UUID.randomUUID(), entranceId, unit, occupant, today.minusYears(1),
        )

        val assemblies = "/api/assembly/entrances/$entranceId/assemblies"
        val id = created(m, assemblies, """{"convenedAs":"BM","scheduledAt":"${ordinaryMeetingAt()}","place":"фоайето","mode":"IN_PERSON","urgent":false}""").get("id").asText()
        val base = "$assemblies/$id"
        val item = created(m, "$base/agenda", """{"text":"Ремонт на покрива","itemType":"GENERAL"}""").get("id").asText()
        created(m, "$base/notice-posting", """{"postedAt":"${Instant.now()}","coSignatoryPartyId":"$ana","photoHash":"${"3f".repeat(32)}"}""")
        jdbc.update("UPDATE assembly.assembly SET scheduled_at = now() WHERE id = ?::uuid", id)
        created(m, "$base/attendance", """{"attendeePartyId":"$ana","channel":"IN_PERSON"}""", keyed = true)
        created(m, "$base/sittings", "{}")
        created(m, "$base/agenda/$item/votes", """{"ownerPartyId":"$ana","choice":"FOR"}""", keyed = true)
        created(m, "$base/agenda/$item/decision", "{}", keyed = true)
        created(m, "$base/protocol-posting", """{"postedOn":"$today","place":"таблото до асансьора"}""", keyed = true)

        val o = "login-$occupant"
        val body = read(o, "/api/assembly/entrances/$entranceId/posted-notices").andExpect(status().isOk).andReturn().response.contentAsString
        val notices = json.readTree(body)
        val invitation = notices.get("invitations").single()
        assertThat(invitation.fieldNames().asSequence().toSet()).containsExactlyInAnyOrder("assemblyId", "postedAt", "scheduledAt", "place", "agenda")
        assertThat(invitation.get("assemblyId").asText()).isEqualTo(id)
        assertThat(invitation.get("place").asText()).isEqualTo("фоайето")
        assertThat(invitation.get("agenda").asText()).contains("Ремонт на покрива")
        val protocol = notices.get("protocols").single()
        assertThat(protocol.fieldNames().asSequence().toSet()).containsExactlyInAnyOrder("assemblyId", "postedOn", "place", "decisions")   // a paper protocol's id and reference, null here, are left out
        assertThat(protocol.get("postedOn").asText()).isEqualTo("$today")
        assertThat(protocol.get("place").asText()).isEqualTo("таблото до асансьора")
        val decision = protocol.get("decisions").single()
        assertThat(decision.fieldNames().asSequence().toSet()).isSubsetOf("ordinal", "text", "status", "takenOn", "statedTerm", "mergedAfterPosting").contains("ordinal", "text", "status", "takenOn", "mergedAfterPosting")   // a null term is left out
        assertThat(decision.get("text").asText()).isEqualTo("Ремонт на покрива")
        assertThat(decision.get("status").asText()).isEqualTo("ADOPTED")
        // nobody is named, no id of a person, no ideal part, no tally
        assertThat(body).doesNotContain("$ana").doesNotContain("$manager").doesNotContain("$occupant")
            .doesNotContain("Ана Колева").doesNotContain("Иван Петров").doesNotContain("100.0000").doesNotContain("photoHash").doesNotContain("tally")

        // another entrance's notices, and the full assembly read: refused
        read(o, "/api/assembly/entrances/${entrance()}/posted-notices").andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001"))
        read(o, assemblies).andExpect(status().isForbidden)
        read(o, base).andExpect(status().isForbidden)
        read(o, "$base/attendance").andExpect(status().isForbidden)
        // an owner reads them too: the read is not the occupant's alone
        read("login-$ana", "/api/assembly/entrances/$entranceId/posted-notices").andExpect(status().isOk).andExpect(jsonPath("$.protocols[0].decisions[0].status").value("ADOPTED"))
    }
}
