package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.testcontainers.junit.jupiter.Testcontainers
import zues.app.SharedPostgres
import zues.app.identity_org.Logins
import zues.kernel.toSofiaDate
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/**
 * A member's month of birth against real PostgreSQL (PM-FEE-005, PM-SEC-004): entered over HTTP by the manager, refused
 * to an owner; the published count reads it, a new entry corrects the one in force, and an entry is never edited,
 * deleted or emptied; a day of the month is refused by the database too. Docker-gated — skips locally, runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@AutoConfigureMockMvc
class HouseholdBirthIT {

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
    @Autowired lateinit var registry: RegistryService
    @Autowired lateinit var ownership: OwnershipService
    @Autowired lateinit var counting: HouseholdCounting
    @Autowired lateinit var jdbc: JdbcTemplate
    @Autowired lateinit var logins: Logins

    private val realm = "https://id.example.test/realms/${UUID.randomUUID()}"
    private val today: LocalDate get() = LocalDate.parse(toSofiaDate(Instant.now()))

    private fun MockHttpServletRequestBuilder.by(subject: String) = with(jwt().jwt { it.subject(subject).issuer(realm) })

    @Test
    fun `PM-FEE-005 PM-SEC-004 a month of birth entered in the book counts a child from the period after the sixth birthday, and is never edited, deleted or emptied`() {
        val entrance = registry.registerEntrance(RegisterEntrance("ул. Шипка 9", "А", "GA")).entranceId
        val flat = registry.registerUnits(entrance, listOf(RegisterUnit("ап. 1", "APARTMENT", idealParts = "100.0000"))).single()
        val owner = ownership.registerParty(RegisterParty(entrance, "Иван Петров")).also { logins.tie(realm, "login-owner", it) }
        ownership.assignTitle(entrance, flat, AssignTitle(owner, "OWN", validFrom = "2020-01-01"))
        val manager = ownership.registerParty(RegisterParty(entrance, "Петър Колев")).also { logins.tie(realm, "login-manager", it) }
        jdbc.update(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to) VALUES (?, ?, ?, ?, ?, ?)",
            UUID.randomUUID(), entrance, "BM", manager, today.minusMonths(1), today.plusMonths(11),
        )
        val (child, flagged) = registry.registerHousehold(
            entrance, flat, listOf(RegisterMember(isChildUnder6 = true, validFrom = "2020-01-01"), RegisterMember(isChildUnder6 = true, validFrom = "2020-01-01")),
        )
        val enter = { month: String, subject: String ->
            post("/api/registry/entrances/$entrance/units/$flat/household/$child/birth-month").contentType("application/json")
                .content("""{"bornIn":"$month"}""").by(subject)
        }
        val count = { jdbc.queryForObject("SELECT count(*) FROM registry.household_member_birth WHERE entrance_id = ?", Int::class.java, entrance) }
        val counted = { period: String -> counting.forPeriod(entrance, YearMonth.parse(period), LocalDate.parse("$period-01")).associateBy { it.memberId } }

        mvc.perform(enter("2020-03", "login-owner")).andExpect(status().isForbidden)
        mvc.perform(enter("2020-03-15", "login-manager")).andExpect(status().isBadRequest)
        assertThat(count()).isZero()

        val first = mvc.perform(enter("2019-03", "login-manager")).andExpect(status().isCreated).andReturn()
            .response.contentAsString.substringAfter("\"entryId\":\"").substringBefore("\"").let(UUID::fromString)
        assertThat(jdbc.queryForObject("SELECT entered_by FROM registry.household_member_birth WHERE id = ?", UUID::class.java, first)).isEqualTo(manager)
        assertThat(counted("2025-04").getValue(child).counted).isTrue()
        mvc.perform(enter("2020-03", "login-manager")).andExpect(status().isCreated)

        // the sixth birthday falls in March 2026: not counted in it, counted from April; the flagged member keeps the flag
        assertThat(counted("2026-03").getValue(child).counted).isFalse()
        assertThat(counted("2026-04").getValue(child)).isEqualTo(MemberCounted(child, flat, counted = true, basis = CountingBasis.BIRTH_MONTH))
        assertThat(counted("2026-04").getValue(flagged)).isEqualTo(MemberCounted(flagged, flat, counted = false, basis = CountingBasis.HAND_SET_FLAG))

        // an entry is never edited, deleted or emptied — by any caller of the database the application connects as
        assertThat(jdbc.update("UPDATE registry.household_member_birth SET born_in = '2018-01-01' WHERE id = ?", first)).isZero()
        assertThat(jdbc.update("DELETE FROM registry.household_member_birth WHERE id = ?", first)).isZero()
        assertThat(count()).isEqualTo(2)
        assertThatThrownBy { jdbc.execute("TRUNCATE registry.household_member_birth") }.hasMessageContaining("not emptied")
        // the month only: a day of it is refused by the database, and so is a second first entry of the member
        assertThatThrownBy {
            jdbc.update("INSERT INTO registry.household_member_birth (id, entrance_id, member_id, born_in, entered_at) VALUES (?, ?, ?, '2020-03-15', now())", UUID.randomUUID(), entrance, flagged)
        }.hasMessageContaining("household_member_birth_month_only")
        assertThatThrownBy {
            jdbc.update("INSERT INTO registry.household_member_birth (id, entrance_id, member_id, born_in, entered_at) VALUES (?, ?, ?, '2020-03-01', now())", UUID.randomUUID(), entrance, child)
        }.hasMessageContaining("household_member_birth_one_first")
    }
}
