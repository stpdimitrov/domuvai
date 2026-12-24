package zues.app.identity_org

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import zues.app.IssuerKeys
import zues.app.policy.Asking
import zues.app.policy.Login
import zues.app.policy.Policy
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Date
import java.util.UUID

private const val DEPLOYMENT_REALM = "https://id.example.test/realms/domuvai"
private const val DEPLOYMENT_API = "domuvai-api"

/** The deployment's mode (PM-PMC-014): one setting, SELF_MANAGED unless told otherwise, and a firm's features only in PROFESSIONAL. */
class DeploymentTest {

    private val runner = ApplicationContextRunner().withUserConfiguration(Deployment::class.java)

    @Test
    fun `PM-PMC-014 with no mode set the deployment is self-managed, with no firm's feature`() {
        runner.run { context ->
            assertThat(context).hasNotFailed()
            assertThat(context.getBean(Deployment::class.java).mode).isEqualTo(DeploymentMode.SELF_MANAGED)
            assertThat(context.getBean(Deployment::class.java).features).isEmpty()
        }
    }

    @Test
    fun `PM-PMC-014 each mode switches on its own features — the professional manager in PROFESSIONAL only`() {
        for ((setting, features) in listOf("SELF_MANAGED" to emptyList(), " PROFESSIONAL " to listOf(DeploymentFeature.PROFESSIONAL_MANAGER))) {
            runner.withPropertyValues("domuvai.deployment.mode=$setting").run { context ->
                assertThat(context.getBean(Deployment::class.java).features).describedAs(setting).isEqualTo(features)
            }
        }
    }

    @Test
    fun `PM-PMC-014 any other mode stops the application at start — a mistyped mode is never the default`() {
        for (bad in listOf("COMPANY", "professional", "SELF-MANAGED", "")) {
            runner.withPropertyValues("domuvai.deployment.mode=$bad").run { context ->
                assertThat(context).describedAs(bad).hasFailed()
                assertThat(context.startupFailure).rootCause().hasMessageContaining("DOMUVAI_DEPLOYMENT_MODE").hasMessageContaining("PM-PMC-014")
            }
        }
    }

    // ---- the firm's paths, refused in SELF_MANAGED; the statutory ones unaffected

    private val store: MandateStore = mock()
    private val acts: MandateActLog = mock()
    private val entries: PmRegistrationStore = mock()
    private val entrance = UUID.randomUUID()
    private val clock = Clock.fixed(Instant.parse("2026-06-01T09:00:00Z"), ZoneOffset.UTC)
    private val operator = Asking(Login(DEPLOYMENT_REALM, "operator"), null)
    private val policy = Policy(listOf(Administrators(DEPLOYMENT_REALM, "operator")))
    private val day = LocalDate.parse("2026-06-01")
    private val firms = Mandate(UUID.randomUUID(), entrance, "PMC", null, LocalDate.parse("2026-01-01"), LocalDate.parse("2027-01-01"), null)

    @Test
    fun `PM-PMC-014 a self-managed deployment refuses the firm's mandate before anything is stored, and records a manager's as ever`() {
        val selfManaged = MandateAdministration(store, policy, acts, clock, { _, _, _ -> true }, delegations = { _, _ -> true }, deployment = Deployment.SELF_MANAGED)
        assertThatThrownBy { selfManaged.record(operator, entrance, RecordMandate("PMC", UUID.randomUUID(), day, day.plusYears(3), "Протокол № 1", delegationDecisionId = "d")) }
            .isInstanceOf(NotInThisDeployment::class.java).hasMessageContaining("PM-PMC-014")
        verify(store, never()).addDelegated(any(), any(), any(), any(), any(), any(), any(), anyOrNull())
        verifyNoInteractions(acts)
        assertThat(selfManaged.record(operator, entrance, RecordMandate("BM", UUID.randomUUID(), day, day.plusYears(1), "Протокол № 1"))).isInstanceOf(MandateAnswer.Done::class.java)
    }

    @Test
    fun `PM-PMC-014 a self-managed deployment refuses a register entry and reads no status, even beside a firm's mandate on record`() {
        whenever(store.ofEntrance(entrance)).thenReturn(listOf(firms))
        val selfManaged = PmRegistrations(entries, store, policy, acts, clock, "", Deployment.SELF_MANAGED, mock(), mock())
        assertThatThrownBy { selfManaged.record(operator, entrance, firms.id, RecordPmRegistration("131234567", "ПУ-1", day.plusYears(1))) }
            .isInstanceOf(NotInThisDeployment::class.java).hasMessageContaining("PM-PMC-014")
        assertThat(selfManaged.read(operator, entrance, null)).isEqualTo(MandateAnswer.Done(PmRegistrationStanding(day)))
        verifyNoInteractions(entries)
        // the same entrance in a professional deployment: the firm's mandate has a status
        val professional = PmRegistrations(entries, store, policy, acts, clock, "", Deployment.PROFESSIONAL, mock(), mock())
        assertThat((professional.read(operator, entrance, null) as MandateAnswer.Done).value.pmRegistration).isEqualTo(PmRegistrationStatus.MISSING)
    }
}

/** Over HTTP, sign-in switched off and the mode set to SELF_MANAGED in so many words: the firm's paths are a 409 naming PM-PMC-014. */
@WebMvcTest(DeploymentController::class, MandateController::class, PmRegistrationController::class, properties = ["domuvai.deployment.mode=SELF_MANAGED"])
@Import(WhoAsks::class, MandateAdministration::class, MandateReading::class, MandateStanding::class, PmRegistrations::class, PmInsurances::class, Policy::class, Administrators::class, Deployment::class)
class SelfManagedWebTest {

    @TestConfiguration
    class Fixed {
        @Bean fun clock(): Clock = Clock.systemUTC()
    }

    @Autowired lateinit var mvc: MockMvc
    @MockitoBean lateinit var store: MandateStore
    @MockitoBean lateinit var acts: MandateActLog
    @MockitoBean lateinit var entries: PmRegistrationStore
    @MockitoBean lateinit var insurances: PmInsuranceStore
    @MockitoBean lateinit var renewals: RenewalDates
    @MockitoBean lateinit var logins: Logins
    @MockitoBean lateinit var names: PartyNames
    @MockitoBean lateinit var titles: TitleHolders

    private val entrance = UUID.randomUUID()
    private val url = "/api/identity/entrances/$entrance/mandates"

    @Test
    fun `PM-PMC-014 a self-managed deployment says so, refuses the firm's mandate and register entry with a 409, and stores nothing`() {
        mvc.perform(get("/api/identity/deployment")).andExpect(status().isOk)
            .andExpect(jsonPath("$.mode").value("SELF_MANAGED")).andExpect(jsonPath("$.features").isEmpty)
        val firm = """{"body":"PMC","partyId":"${UUID.randomUUID()}","validFrom":"2026-05-10","validTo":"2028-05-10","protocolRef":"x","delegationDecisionId":"d"}"""
        mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(firm))
            .andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-PMC-014"))
        mvc.perform(post("$url/${UUID.randomUUID()}/pm-registration").contentType(MediaType.APPLICATION_JSON).content("""{"traderEik":"131234567","registerNo":"ПУ-1","validUntil":"2031-01-04"}"""))
            .andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-PMC-014"))
        verifyNoInteractions(store, acts, entries)
    }
}

/** With sign-in configured the mode is read by any signed-in user, and by nobody without a token. */
@WebMvcTest(
    DeploymentController::class,
    properties = ["domuvai.auth.issuer-uri=$DEPLOYMENT_REALM", "domuvai.auth.audience=$DEPLOYMENT_API", "domuvai.auth.mode=", "domuvai.deployment.mode=PROFESSIONAL"],
)
@Import(Deployment::class)
class DeploymentWebTest {

    companion object {
        val issuer: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    }

    @TestConfiguration
    class TheIssuersKeys {
        @Bean fun keys() = IssuerKeys { NimbusJwtDecoder.withPublicKey(issuer.public as RSAPublicKey).build() }
    }

    @Autowired lateinit var mvc: MockMvc

    private fun token(subject: String) = SignedJWT(
        JWSHeader(JWSAlgorithm.RS256),
        JWTClaimsSet.Builder().subject(subject).issuer(DEPLOYMENT_REALM).audience(DEPLOYMENT_API).expirationTime(Date.from(Instant.now().plusSeconds(300))).build(),
    ).apply { sign(RSASSASigner(issuer.private)) }.serialize()

    @Test
    fun `PM-PMC-014 a professional deployment names the professional manager among its features, to any signed-in user and nobody else`() {
        mvc.perform(get("/api/identity/deployment").header(HttpHeaders.AUTHORIZATION, "Bearer ${token("any-login")}")).andExpect(status().isOk)
            .andExpect(jsonPath("$.mode").value("PROFESSIONAL")).andExpect(jsonPath("$.features[0]").value("PROFESSIONAL_MANAGER"))
        mvc.perform(get("/api/identity/deployment")).andExpect(status().isUnauthorized)
    }
}
