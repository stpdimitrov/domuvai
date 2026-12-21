package zues.app.identity_org

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Decision
import zues.app.policy.Held
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.app.policy.Role
import java.time.LocalDate
import java.util.UUID

/**
 * Roles from mandates on a real Postgres (ADR-002 §4.4): a past date is replayed and the roles are those of the
 * mandates in force then — and the policy, wired as the application wires it, decides by them. Docker-gated.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
class MandateRolesIT {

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

    @Autowired lateinit var roles: MandateRoles
    @Autowired lateinit var standing: MandateStanding
    @Autowired lateinit var policy: Policy
    @Autowired lateinit var jdbc: JdbcTemplate

    private fun entrance(): UUID {
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, ?)", it, "ул. Шипка 1") }
        return UUID.randomUUID().also { jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'А', 'GA')", it, condominium) }
    }

    /** BOOK-02e: a party is registered in an entrance; these hold no title here, so they are registered in one aside. */
    private val aside: UUID by lazy {
        val condominium = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.condominium (id, address) VALUES (?, ?)", it, "ул. Другаде 1") }
        UUID.randomUUID().also { jdbc.update("INSERT INTO registry.entrance (id, condominium_id, label, management_form) VALUES (?, ?, 'Б', 'GA')", it, condominium) }
    }

    private fun party(): UUID = UUID.randomUUID().also { jdbc.update("INSERT INTO registry.party (id, entrance_id, full_name) VALUES (?, ?, ?)", it, aside, "Иван Петров") }

    private fun mandate(entrance: UUID, body: String, party: UUID?, from: String, to: String, succeededAt: String? = null): UUID = UUID.randomUUID().also {
        jdbc.update(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, succeeded_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
            it, entrance, body, party, LocalDate.parse(from), LocalDate.parse(to), succeededAt?.let { LocalDate.parse(it) },
        )
    }

    private fun day(iso: String) = LocalDate.parse(iso)

    @Test
    fun `PM-SEC-011 who held which role in an entrance is answered for any past date — the roles are those of the mandates in force then`() {
        val block = entrance()
        val (ivan, maria, petar, elena) = List(4) { party() }
        val first = mandate(block, "BM", ivan, "2022-03-01", "2024-03-01")                    // stayed on until Maria took over — and nobody stamped it
        val second = mandate(block, "BM", maria, "2024-05-10", "2026-05-10")
        val controller = mandate(block, "CTL", petar, "2023-01-01", "2025-01-01")
        val cashier = mandate(block, "CSH", elena, "2024-05-10", "2026-05-10")
        mandate(block, "MB", null, "2026-05-10", "2028-05-10")                                // nobody's — and no role, though it starts later
        mandate(entrance(), "BM", party(), "2023-01-01", "2025-01-01")                        // another entrance's

        val ivanManager = RoleHolder(ivan, Role.BM, first)
        val mariaManager = RoleHolder(maria, Role.BM, second)
        assertThat(roles.holdersOn(block, day("2022-02-28"))).isEmpty()
        assertThat(roles.holdersOn(block, day("2023-06-01"))).containsExactlyInAnyOrder(ivanManager, RoleHolder(petar, Role.CTL, controller))
        assertThat(roles.holdersOn(block, day("2024-04-01"))).containsExactlyInAnyOrder(ivanManager, RoleHolder(petar, Role.CTL, controller))
        assertThat(roles.holdersOn(block, day("2024-05-10"))).containsExactlyInAnyOrder(mariaManager, RoleHolder(petar, Role.CTL, controller), RoleHolder(elena, Role.CSH, cashier))
        assertThat(roles.holdersOn(block, day("2025-01-01"))).containsExactlyInAnyOrder(mariaManager, RoleHolder(elena, Role.CSH, cashier))
        assertThat(roles.holdersOn(block, day("2026-05-09"))).containsExactlyInAnyOrder(mariaManager, RoleHolder(elena, Role.CSH, cashier))
        assertThat(roles.holdersOn(block, day("2026-05-10"))).isEmpty()                       // the board that follows her has no member on record

        // PM-GOV-004 — and how each stands: Ivan in term, then acting past it until Maria; the read and the roles agree on who is in force
        fun standing(on: String) = standing.of(block, day(on)).associate { it.partyId to it.standing }
        assertThat(standing("2023-06-01")[ivan]).isEqualTo(Standing(StandingKind.IN_TERM, until = day("2024-05-10")))          // his successor is on record
        assertThat(standing("2024-04-01")[ivan]).isEqualTo(Standing(StandingKind.EXPIRED_ACTING, electBy = day("2024-03-01"), actingSince = day("2024-03-01"), until = day("2024-05-10")))
        assertThat(standing("2024-05-10")[ivan]).isNull()
        assertThat(standing("2024-05-10")[petar]).isEqualTo(Standing(StandingKind.IN_TERM, until = day("2025-01-01")))
        for (on in listOf("2022-02-28", "2023-06-01", "2024-04-01", "2024-05-10", "2025-01-01", "2026-05-09", "2026-05-10"))
            assertThat(this.standing.of(block, day(on)).filter { it.partyId != null }.map { it.mandateId }).describedAs(on)
                .containsExactlyInAnyOrderElementsOf(roles.holdersOn(block, day(on)).map { it.mandateId })
        // the seat that names nobody gives nobody a role, and is listed all the same: its office is held by a mandate, and will need its election
        assertThat(this.standing.of(block, day("2026-05-10")).single().partyId).isNull()

        assertThat(roles.held(Asking(null, ivan), block, day("2024-04-01"))).containsExactly(Held(Role.BM, block))
        assertThat(roles.held(Asking(null, ivan), block, day("2024-05-10"))).isEmpty()
        assertThat(roles.held(Asking(null, null), block, day("2024-04-01"))).isEmpty()
    }

    @Test
    fun `PM-GOV-004 two managers on the table with no end recorded — one manager on every date, and the read and the roles say the same one`() {
        val block = entrance()
        val ivan = party(); val maria = party()
        mandate(block, "BM", ivan, "2025-01-01", "2027-01-01")
        mandate(block, "BM", maria, "2026-03-01", "2028-03-01")
        fun manager(on: String) = roles.holdersOn(block, day(on)).filter { it.role == Role.BM }.map { it.partyId }
        assertThat(manager("2026-02-28")).containsExactly(ivan)
        for (on in listOf("2026-03-01", "2026-12-31", "2027-01-01", "2028-03-01")) assertThat(manager(on)).describedAs(on).containsExactly(maria)
        assertThat(roles.held(Asking(null, ivan), block, day("2026-02-28"))).containsExactly(Held(Role.BM, block))
        assertThat(roles.held(Asking(null, ivan), block, day("2026-03-01"))).isEmpty()
        for (on in listOf("2026-02-28", "2026-03-01", "2027-01-01"))
            assertThat(standing.of(block, day(on)).map { it.partyId }).describedAs(on).containsExactlyElementsOf(manager(on))
    }

    @Test
    fun `PM-SEC-011 a mandate in one entrance is no role in another`() {
        val block = entrance()
        val next = entrance()
        val ivan = party()
        mandate(block, "BM", ivan, "2025-01-01", "2027-01-01")
        assertThat(roles.held(Asking(null, ivan), next, day("2026-01-01"))).isEmpty()
        assertThat(roles.holdersOn(next, day("2026-01-01"))).isEmpty()
        assertThat(policy.decide(Asking(null, ivan), Action.READ_BOOK, Resource.OfEntrance(next), day("2026-01-01")).allowed).isFalse()
    }

    @Test
    fun `PM-SEC-011 the policy decides by the mandate in force on the date asked about — a manager reads the book then, and not before or after`() {
        val block = entrance()
        val ivan = party()
        val petar = party()
        mandate(block, "BM", ivan, "2022-03-01", "2024-03-01", succeededAt = "2024-05-10")
        mandate(block, "CSH", petar, "2022-03-01", "2024-03-01")
        fun reads(who: UUID, on: String) = policy.decide(Asking(null, who), Action.READ_BOOK, Resource.OfEntrance(block), day(on))
        assertThat(reads(ivan, "2022-02-28")).isEqualTo(Decision(false, "PM-BOOK-006", null, Policy.MATRIX_VERSION))
        assertThat(reads(ivan, "2023-06-01")).isEqualTo(Decision(true, "PM-BOOK-006", Role.BM, Policy.MATRIX_VERSION))
        assertThat(reads(ivan, "2024-04-01").allowed).isTrue()                                // past its end, no successor yet
        assertThat(reads(ivan, "2024-05-10").allowed).isFalse()
        assertThat(reads(petar, "2023-06-01").allowed).isFalse()                              // the cashier holds a role, and it reads no book
        assertThat(reads(party(), "2023-06-01").allowed).isFalse()
    }

    @Test
    fun `PM-REG-003 the published read gives back the protocol each mandate was recorded with, from the table — and none where the row has none`() {
        val block = entrance()
        val elected = UUID.randomUUID().also {
            jdbc.update(
                "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref) VALUES (?, ?, 'MB', ?, ?, ?, ?)",
                it, block, party(), day("2025-01-10"), day("2028-01-10"), "Протокол от ОС № 2 / 2025-01-05",
            )
        }
        val bare = mandate(block, "CTL", party(), "2025-01-10", "2028-01-10")
        assertThat(standing.of(block, day("2025-06-01")).associate { it.mandateId to it.protocolRef })
            .isEqualTo(mapOf(elected to "Протокол от ОС № 2 / 2025-01-05", bare to null))
    }
}
