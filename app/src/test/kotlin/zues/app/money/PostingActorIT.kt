package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.springframework.test.context.bean.override.mockito.MockitoBean
import zues.app.assembly.GaDecisions
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import zues.app.identity_org.Logins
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
 * Rule: PM-PMC-013 against real PostgreSQL: a posting made through the api names the individual signed in, never the
 * firm, and the entrance it was for; the ledger refuses a posting that names nobody. Docker-gated — runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class PostingActorIT {

    companion object {
        @Container
        @JvmStatic
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer(DockerImageName.parse("postgres:16"))

        @DynamicPropertySource
        @JvmStatic
        fun datasource(registry: DynamicPropertyRegistry) {
            val schemas = "registry,identity_org,assembly,money,maintenance,compliance,evidence,app,intake,public"
            registry.add("spring.datasource.url") { "${postgres.jdbcUrl}&currentSchema=$schemas" }
            registry.add("spring.datasource.username", postgres::getUsername)
            registry.add("spring.datasource.password", postgres::getPassword)
        }
    }

    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var json: ObjectMapper
    @Autowired lateinit var tariffs: TariffVersions
    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var ownership: OwnershipService
    @Autowired lateinit var logins: Logins
    @Autowired lateinit var jdbc: JdbcTemplate
    @MockitoBean lateinit var decisions: GaDecisions     // the assembly's port: the tariff a run bills cites a decision it answers as passed (PM-FEE-012)

    @BeforeEach
    fun everyCitedDecisionPassed() { whenever(decisions.passed(any(), any())).thenReturn(true) }
    @Autowired lateinit var tx: TransactionTemplate

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))
    private fun MockHttpServletRequestBuilder.by(subject: String) = with(jwt().jwt { it.subject(subject).issuer(realm) })

    private fun actors(entrance: UUID): Set<Pair<String?, String?>> = jdbc.query(
        "SELECT DISTINCT acting_user_issuer, acting_user_id FROM money.posting WHERE entrance_id = ?",
        { rs, _ -> rs.getString(1) to rs.getString(2) }, entrance,
    ).toSet()

    @Test
    fun `PM-PMC-013 a charge run and a payment made by the manager name the manager, and the journal reads them back`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 5", "А", "GA")).entranceId
        val (flat) = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000")))
        val aside = registry.registerEntrance(RegisterEntrance("ул. Другаде 2", "Б", "GA")).entranceId
        val manager = ownership.registerParty(RegisterParty(aside, "Мария Иванова")).also { logins.tie(realm, "manager", it) }
        jdbc.update(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, 'BM', ?, ?, ?)",
            UUID.randomUUID(), entrance, manager, today.minusMonths(1), today.plusMonths(11),
        )

        mvc.perform(
            post("/api/money/entrances/$entrance/charge-runs").contentType(MediaType.APPLICATION_JSON).by("manager").content(
                json.writeValueAsString(tariffs.adopted(entrance, "2026-05", "2026-05-01", lines = listOf(AdoptedLine("MAINTENANCE", "BY_IDEAL_PARTS", totalMinor = 10_000)))),
            ),
        ).andExpect(status().isCreated)
        mvc.perform(
            post("/api/money/entrances/$entrance/payments").header("Idempotency-Key", "k-1").contentType(MediaType.APPLICATION_JSON).by("manager")
                .content("""{"unitId":"$flat","amountMinor":4000,"valueDate":"2026-05-20","receivedInto":"CASH"}"""),
        ).andExpect(status().isCreated)

        assertThat(actors(entrance)).containsExactly(realm to "manager")                 // every leg of both journals: the person
        mvc.perform(get("/api/money/entrances/$entrance/journal").param("from", "2026-01-01").param("to", "2026-12-31").by("manager"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.journals.length()").value(2))
            .andExpect(jsonPath("$.journals[*].actingUserId").value(org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.equalTo("manager"))))
            .andExpect(jsonPath("$.journals[*].actingUserIssuer").value(org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.equalTo(realm))))
            .andExpect(jsonPath("$.journals[*].onBehalfOfEntranceId").value(org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.equalTo(entrance.toString()))))
    }

    @Test
    fun `PM-PMC-013 with nobody signed in the posting names the platform's actor, and a posting naming nobody is refused`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 7", "А", "GA")).entranceId
        val (flat) = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000")))
        mvc.perform(                                                                          // the tests run with sign-in off
            post("/api/money/entrances/$entrance/charge-runs").contentType(MediaType.APPLICATION_JSON).content(
                json.writeValueAsString(tariffs.adopted(entrance, "2026-05", "2026-05-01", lines = listOf(AdoptedLine("MAINTENANCE", "BY_IDEAL_PARTS", totalMinor = 10_000)))),
            ),
        ).andExpect(status().isCreated)
        assertThat(actors(entrance)).containsExactly(PostingActor.SYSTEM.issuer to PostingActor.SYSTEM.subject)

        val journal = UUID.randomUUID()
        val refused = assertThrows<DataIntegrityViolationException> {                       // a balanced journal, naming nobody
            tx.executeWithoutResult {
                jdbc.update(
                    "INSERT INTO money.posting (id, entrance_id, journal_id, account, unit_id, amount_minor, value_date) VALUES " +
                        "(gen_random_uuid(), ?, ?, 'RECEIVABLE', ?, 100, DATE '2026-06-01'), (gen_random_uuid(), ?, ?, 'INCOME:MAINTENANCE', NULL, -100, DATE '2026-06-01')",
                    entrance, journal, flat, entrance, journal,
                )
            }
        }
        assertThat(refused.message).contains("posting_names_its_actor")
    }
}
