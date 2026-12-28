package zues.app.assembly

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import zues.app.identity_org.PartyNames
import zues.app.IssuerKeys
import zues.app.identity_org.Logins
import zues.app.identity_org.Succession
import zues.app.identity_org.WhoAsks
import zues.app.policy.Held
import zues.app.policy.Policy
import zues.app.policy.Role
import zues.app.policy.RoleSource
import zues.app.registry.HeldOn
import zues.app.registry.Holding
import zues.app.registry.Holdings
import zues.app.registry.TitleRole
import java.math.BigDecimal
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Date
import java.util.Optional
import java.util.UUID

private const val REALM = "https://id.example.test/realms/domuvai"
private const val API = "domuvai-api"

/** The minutes' read with sign-in configured: the real policy, guard and gathering over mocked repositories — no database. */
@WebMvcTest(MinutesController::class, properties = ["domuvai.auth.issuer-uri=$REALM", "domuvai.auth.audience=$API", "domuvai.auth.mode="])
@Import(WhoAsks::class, AssemblyReads::class, Policy::class, MinutesRecord::class)
class MinutesWebTest {

    companion object {
        val issuer: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val entranceId: UUID = UUID.randomUUID()
        val held = mutableMapOf<UUID, Set<Role>>()
    }

    @TestConfiguration
    class Fixed {
        @Bean fun clock(): Clock = Clock.fixed(Instant.parse("2026-10-09T09:00:00Z"), ZoneOffset.UTC)
        @Bean fun rows(aggregates: org.springframework.data.jdbc.core.JdbcAggregateTemplate): AssemblyRows = RowsOnAggregates(aggregates)
        @Bean fun keys() = IssuerKeys { NimbusJwtDecoder.withPublicKey(issuer.public as RSAPublicKey).build() }
        @Bean fun roles() = RoleSource { who, entrance, _ ->
            if (entrance != entranceId) emptySet() else held[who.party].orEmpty().mapTo(mutableSetOf()) { Held(it, entrance, setOf(UUID.randomUUID())) }
        }
    }

    @Autowired lateinit var mvc: MockMvc
    @MockitoBean lateinit var assemblies: AssemblyRepository
    @MockitoBean lateinit var archive: ProtocolArchiveRepository
    @MockitoBean lateinit var sittings: SittingRepository
    @MockitoBean lateinit var attendance: AttendanceService
    @MockitoBean lateinit var agenda: AgendaItemRepository
    @MockitoBean lateinit var decisions: DecisionRepository
    @MockitoBean lateinit var holdings: Holdings
    @MockitoBean lateinit var names: PartyNames
    @MockitoBean lateinit var logins: Logins
    @MockitoBean lateinit var succession: Succession
    @MockitoBean lateinit var aggregates: org.springframework.data.jdbc.core.JdbcAggregateTemplate

    private val assemblyId = UUID.randomUUID()
    private val url = "/api/assembly/entrances/$entranceId/assemblies/$assemblyId/minutes"
    private val at = Instant.parse("2026-10-09T09:00:00Z")

    private fun person(subject: String, vararg roles: Role): UUID = UUID.randomUUID().also {
        whenever(logins.partyOf(REALM, subject)).thenReturn(it)
        held[it] = roles.toSet()
    }

    private fun MockHttpServletRequestBuilder.by(subject: String) = header(
        HttpHeaders.AUTHORIZATION,
        "Bearer " + SignedJWT(
            JWSHeader(JWSAlgorithm.RS256),
            JWTClaimsSet.Builder().subject(subject).issuer(REALM).audience(API).expirationTime(Date.from(Instant.now().plusSeconds(300))).build(),
        ).apply { sign(RSASSASigner(issuer.private)) }.serialize(),
    ).contentType(MediaType.APPLICATION_JSON)

    @Test
    fun `PM-SEC-002 the minutes with each person's ideal parts go to nobody but the manager, the board and the controller, asked before anything is read`() {
        for ((n, role) in Role.entries.filter { it !in setOf(Role.BM, Role.MB, Role.CTL) }.withIndex()) {
            person("login-other-$n", role)
            mvc.perform(get(url).by("login-other-$n")).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-002"))
        }
        person("login-stranger")
        mvc.perform(get(url).by("login-stranger")).andExpect(status().isForbidden)
        val elsewhere = "/api/assembly/entrances/${UUID.randomUUID()}/assemblies/$assemblyId/minutes"
        person("login-manager", Role.BM)
        mvc.perform(get(elsewhere).by("login-manager")).andExpect(status().isForbidden)                 // this entrance's manager, asking under another
        mvc.perform(get(url).by("login-tied-to-nobody")).andExpect(status().isForbidden)
        mvc.perform(get(url)).andExpect(status().isUnauthorized)
        verifyNoInteractions(assemblies, sittings, attendance, agenda, decisions, holdings)
    }

    @Test
    fun `PM-GA-021 the manager, the board and the controller read the six, what is missing and whether the minutes are complete`() {
        val (owner, unit) = List(2) { UUID.randomUUID() }
        val item = AgendaItem(UUID.randomUUID(), entranceId, assemblyId, 1, "Избор на управител", "ORDINARY", "ORDINARY@2009-05-01")
        val open = item.copy(id = UUID.randomUUID(), ordinal = 2)
        whenever(assemblies.findById(assemblyId)).thenReturn(Optional.of(Assembly(assemblyId, entranceId, owner, "BM", at, "фоайето", "HYBRID", "OPEN", false, null)))
        whenever(sittings.findByAssemblyIdOrderBySessionNo(assemblyId)).thenReturn(
            listOf(
                Sitting(
                    UUID.randomUUID(), entranceId, assemblyId, 1, at, BigDecimal("51.0000000000"), true, at, LocalDate.parse("2026-10-09"), BigDecimal("51"), "GA_QUORUM_PCT", true,
                    "basis", "hash", "v1.3", "engine", owner, REALM, "login-runner",
                ),
            ),
        )
        val line = Present(Attendance(UUID.randomUUID(), entranceId, assemblyId, 1, owner, "IN_PERSON", owner, REALM, "login-runner", at), null, setOf(owner))
        whenever(attendance.register(entranceId, assemblyId, 1)).thenReturn(listOf(line))
        whenever(holdings.inForce(any(), any(), any())).thenReturn(HeldOn(emptyList(), emptyList()))
        whenever(holdings.inForce(entranceId, LocalDate.parse("2026-10-09"), TitleRole.OWN)).thenReturn(HeldOn(listOf(Holding(owner, unit, "OWN", "1", "51", "51.00", "DECLARED")), emptyList()))
        whenever(agenda.findByAssemblyIdOrderByOrdinal(assemblyId)).thenReturn(listOf(item, open))
        val decision = Decision(
            UUID.randomUUID(), entranceId, assemblyId, item.id, 1, item.majorityRuleId, "REPRESENTED", "MORE_THAN", BigDecimal("50"), BigDecimal("51.0000000000"), BigDecimal("40.50"),
            BigDecimal("10"), BigDecimal("0.50"), "PASSED", "PROVISIONAL", "item x at sitting 1: FOR 79.41% — PASSED\nmore", "hash", "v1.3", "engine", at, owner, REALM, "login-runner",
        )
        whenever(decisions.findByAgendaItemId(item.id)).thenReturn(decision)

        for ((n, role) in listOf(Role.BM, Role.MB, Role.CTL).withIndex()) {
            person("login-office-$n", role)
            mvc.perform(get(url).by("login-office-$n"))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.date").value("2026-10-09"))
                .andExpect(jsonPath("$.place").value("фоайето"))
                .andExpect(jsonPath("$.representedPct").value("51"))
                .andExpect(jsonPath("$.attendance[0].attendeePartyId").value(owner.toString()))
                .andExpect(jsonPath("$.attendance[0].represents[0]").value(owner.toString()))
                .andExpect(jsonPath("$.attendance[0].idealParts").value("51"))
                .andExpect(jsonPath("$.attendance[0].names").doesNotExist())
                .andExpect(jsonPath("$.agenda[0].text").value("Избор на управител"))
                .andExpect(jsonPath("$.agenda[0].votes.represented").value("51"))
                .andExpect(jsonPath("$.agenda[0].votes.tallyFor").value("40.5"))
                .andExpect(jsonPath("$.agenda[0].votes.tallyAgainst").value("10"))
                .andExpect(jsonPath("$.agenda[0].votes.tallyAbstain").value("0.5"))
                .andExpect(jsonPath("$.agenda[0].decision.id").value(decision.id.toString()))
                .andExpect(jsonPath("$.agenda[0].decision.result").value("FOR 79.41% — PASSED"))
                .andExpect(jsonPath("$.agenda[0].decision.outcome").value("PASSED"))
                .andExpect(jsonPath("$.agenda[1].ordinal").value(2))
                .andExpect(jsonPath("$.agenda[1].votes").doesNotExist())
                .andExpect(jsonPath("$.missing[0]").value("VOTES"))
                .andExpect(jsonPath("$.missing[1]").value("DECISIONS"))
                .andExpect(jsonPath("$.complete").value(false))
                .andExpect(jsonPath("$.archiveMissing").value(true))               // PM-GA-022: nothing says where the original is
        }
        whenever(decisions.findByAgendaItemId(open.id)).thenReturn(decision.copy(agendaItemId = open.id))
        mvc.perform(get(url).by("login-office-0")).andExpect(jsonPath("$.missing").isEmpty).andExpect(jsonPath("$.complete").value(true))
    }

    @Test
    fun `PM-GA-026 the five papers come from the one read of the minutes' dataset, to the minutes' readers only`() {
        val owner = UUID.randomUUID()
        val item = AgendaItem(UUID.randomUUID(), entranceId, assemblyId, 1, "Избор на управител", "ORDINARY", "ORDINARY@2009-05-01")
        whenever(assemblies.findById(assemblyId)).thenReturn(Optional.of(Assembly(assemblyId, entranceId, owner, "BM", at, "фоайето", "HYBRID", "OPEN", false, null)))
        whenever(sittings.findByAssemblyIdOrderBySessionNo(assemblyId)).thenReturn(
            listOf(
                Sitting(
                    UUID.randomUUID(), entranceId, assemblyId, 1, at, BigDecimal("51.0000000000"), true, at, LocalDate.parse("2026-10-09"), BigDecimal("51"), "GA_QUORUM_PCT", true,
                    "basis", "hash", "v1.3", "engine", owner, REALM, "login-runner",
                ),
            ),
        )
        whenever(attendance.register(entranceId, assemblyId, 1)).thenReturn(emptyList())
        whenever(holdings.inForce(any(), any(), any())).thenReturn(HeldOn(emptyList(), emptyList()))
        whenever(agenda.findByAssemblyIdOrderByOrdinal(assemblyId)).thenReturn(listOf(item))

        person("login-cashier", Role.CSH)
        mvc.perform(get("$url/documents").by("login-cashier")).andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-002"))
        person("login-docs", Role.BM)
        mvc.perform(get("$url/documents").by("login-docs"))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.notice").value("ПОКАНА\nДата и час: 2026-10-09 12:00\nМясто: фоайето\nДневен ред:\n1. Избор на управител"))
            .andExpect(jsonPath("$.ballots[0].agendaItemId").value(item.id.toString()))
            .andExpect(jsonPath("$.extracts").isEmpty)
            .andExpect(jsonPath("$.protocol").value(org.hamcrest.Matchers.containsString("Дневен ред:\n1. Избор на управител\n")))
    }

    @Test
    fun `PM-GA-021 an assembly no sitting of which opened has no minutes`() {
        person("login-office", Role.BM)
        mvc.perform(get(url).by("login-office")).andExpect(status().isNotFound)
    }
}
