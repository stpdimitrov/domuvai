package zues.app.registry

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.SharedPostgres
import zues.app.ordinaryMeetingAt
import zues.kernel.toSofiaDate
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

private const val INDEPENDENCE_REALM = "https://id.example.test/realms/domuvai"

/**
 * The acceptance of PM-ORG-001 over the API, sign-in on: one building registered with three entrances is three isolation
 * units, and each holds its own manager mandate, general assembly and fund account — none of which the others' manager
 * reaches. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = ["domuvai.auth.issuer-uri=$INDEPENDENCE_REALM", "domuvai.auth.audience=domuvai-api", "domuvai.auth.mode=", "domuvai.auth.admins=operator-i"])
@AutoConfigureMockMvc
class EntranceIndependenceIT {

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

    private fun MockHttpServletRequestBuilder.by(subject: String) = with(jwt().jwt { it.subject(subject).issuer(INDEPENDENCE_REALM) })
    private fun send(path: String, body: String, subject: String) =
        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body).by(subject))
    private fun created(path: String, body: String, subject: String): JsonNode =
        send(path, body, subject).andExpect { assertThat(it.response.status).isIn(200, 201) }.andReturn().response.contentAsString.let(json::readTree)
    private fun read(path: String, subject: String): JsonNode =
        json.readTree(mvc.perform(get(path).by(subject)).andExpect(status().isOk).andReturn().response.contentAsString)

    private class Entrance(val id: String, val manager: String, val partyId: String)

    @Test
    fun `PM-ORG-001 a building registered with three entrances holds three managers, three general assemblies and three fund accounts, each on its own`() {
        val admin = "operator-i"
        val first = created("/api/registry/entrances", """{"address":"ул. Оборище 5","label":"А","managementForm":"GA"}""", admin)
        val condominium = first.get("condominiumId").asText()
        val ids = listOf(first.get("entranceId").asText()) + listOf("Б", "В").map {
            created("/api/registry/entrances", """{"label":"$it","managementForm":"GA","condominiumId":"$condominium"}""", admin).get("entranceId").asText()
        }
        assertThat(ids).doesNotHaveDuplicates()

        // A manager each, on its own mandate.
        val today = LocalDate.parse(toSofiaDate(Instant.now()))
        val entrances = ids.mapIndexed { i, id ->
            val party = created("/api/registry/parties", """{"entranceId":"$id","fullName":"Управител ${i + 1}"}""", admin).get("partyId").asText()
            val login = "manager-${UUID.randomUUID()}"
            created("/api/identity/logins", """{"subject":"$login","partyId":"$party"}""", admin)
            created(
                "/api/identity/entrances/$id/mandates",
                """{"body":"BM","partyId":"$party","validFrom":"${today.minusMonths(1)}","validTo":"${today.plusMonths(11)}","protocolRef":"Протокол № ${i + 1}"}""",
                admin,
            )
            Entrance(id, login, party)
        }

        // Each convenes its own assembly and opens its own fund account.
        val at = ordinaryMeetingAt()
        fun convening(e: Entrance) = """{"convenedBy":"${e.partyId}","convenedAs":"BM","scheduledAt":"$at","place":"фоайе","mode":"IN_PERSON","urgent":false}"""
        fun assemblies(e: Entrance) = "/api/assembly/entrances/${e.id}/assemblies"
        fun accounts(e: Entrance) = "/api/money/entrances/${e.id}/fund-accounts"
        fun account(n: Int) = """{"iban":"BG80BNBG${"%014d".format(n)}","purpose":"REPAIR_RENEWAL","holderName":"Етажна собственост $n","holderKind":"ASSOCIATION"}"""
        val meetings = entrances.mapIndexed { i, e ->
            val meeting = created(assemblies(e), convening(e), e.manager).get("id").asText()
            created("${assemblies(e)}/$meeting/agenda", """{"text":"Отчет на вход ${i + 1}","itemType":"GENERAL"}""", e.manager)
            created(accounts(e), account(i + 1), e.manager)
            meeting
        }

        entrances.forEachIndexed { i, e ->
            assertThat(read(assemblies(e), e.manager).map { it.get("id").asText() }).containsExactly(meetings[i])
            assertThat(read("${assemblies(e)}/${meetings[i]}", e.manager).get("agenda").map { it.get("text").asText() }).containsExactly("Отчет на вход ${i + 1}")
            assertThat(read(accounts(e), e.manager).map { it.get("iban").asText() }).containsExactly("BG80BNBG" + "%014d".format(i + 1))
        }

        // Independent: one entrance's manager does nothing in another, and its records are not found under another's path.
        val (a, b) = entrances
        mvc.perform(get(assemblies(b)).by(a.manager)).andExpect(status().isForbidden)
        mvc.perform(get(accounts(b)).by(a.manager)).andExpect(status().isForbidden)
        send(assemblies(b), convening(a), a.manager).andExpect(status().isForbidden)
        send(accounts(b), account(9), a.manager).andExpect(status().isForbidden)
        mvc.perform(get("${assemblies(a)}/${meetings[1]}").by(a.manager)).andExpect(status().isNotFound)
    }
}
