package zues.app.registry

import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.SharedPostgres
import zues.app.assembly.GaDecisions
import zues.app.identity_org.Logins
import zues.app.money.AdoptedLine
import zues.app.money.TariffVersions
import zues.app.money.adopted
import zues.app.money.carriesSplitKeys
import zues.kernel.toSofiaDate
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import zues.app.money.FundFloors

/**
 * The headcount check against a real run (PM-BOOK-012, PM-FEE-005): the book's declared children are read for the run's
 * period as the run counted them, so a hand-set flag the month of birth on record overrides is no mismatch.
 * Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class BookHeadcountPeriodIT {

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
    @Autowired lateinit var tariffs: TariffVersions
    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var ownership: OwnershipService
    @Autowired lateinit var births: HouseholdBirthEntries
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var logins: Logins
    @MockitoBean lateinit var decisions: GaDecisions
    @MockitoBean lateinit var floors: FundFloors     // not this IT's subject: no fund floor is checked (PM-FUND-002) — TariffVersionIT checks the law's

    @BeforeEach
    fun everyCitedDecisionPassed() { whenever(decisions.passed(any(), any())).thenReturn(true); decisions.carriesSplitKeys() }

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    @Test
    fun `PM-BOOK-012 PM-FEE-005 a member whose flag disagrees with the recorded month of birth yields no COUNT_DIFFERS`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Гладстон 4", "А", "GA")).entranceId
        val flat = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000"))).single()
        // two still flagged as children: one born in March 2019, so counted from April 2025; one with no month of birth
        val (pastSix, _, _) = registry.registerHousehold(
            entrance, flat,
            listOf(RegisterMember(isChildUnder6 = true, validFrom = "2020-01-01"), RegisterMember(isChildUnder6 = true, validFrom = "2020-01-01"), RegisterMember(validFrom = "2020-01-01")),
        )
        births.record(entrance, flat, pastSix, RecordBirthMonth("2019-03"), enteredBy = null)
        val manager = ownership.registerParty(RegisterParty(entrance, "Мария Иванова")).also { logins.tie(realm, "login-manager", it) }
        jdbc.update(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, 'BM', ?, ?, ?)",
            UUID.randomUUID(), entrance, manager, today.minusMonths(1), today.plusYears(1),
        )
        val run = tariffs.adopted(entrance, period = "2026-05", legalDate = "2026-05-01", lines = listOf(AdoptedLine("MANAGEMENT", "PER_PERSON", rateMinor = 500)))
        mvc.perform(post("/api/money/entrances/$entrance/charge-runs").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(run)))
            .andExpect(status().isCreated)

        mvc.perform(get("/api/money/entrances/$entrance/charge-runs/2026-05/headcount").with(jwt().jwt { it.subject("login-manager").issuer(realm) }))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.unitsCompared").value(1))
            .andExpect(jsonPath("$.mismatches.length()").value(0))
    }
}
