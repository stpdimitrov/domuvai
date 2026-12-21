package zues.app.identity_org

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.SimpleTransactionStatus
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import zues.app.IssuerKeys
import zues.app.policy.Policy
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.time.Clock
import java.time.Instant
import java.util.Date
import java.util.UUID

private const val REFUSAL_REALM = "https://id.example.test/realms/domuvai"

/** Refusals to serve over HTTP with sign-in configured: the real policy and service decide, the table is mocked (PM-GOV-009). */
@WebMvcTest(
    RefusalController::class,
    properties = ["domuvai.auth.issuer-uri=$REFUSAL_REALM", "domuvai.auth.audience=domuvai-api", "domuvai.auth.mode=", "domuvai.auth.admins=operator"],
)
@Import(WhoAsks::class, RefusalToServe::class, MandateRoles::class, AskedEntrance::class, Policy::class, Administrators::class)
class RefusalWebTest {

    companion object {
        val issuer: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    }

    @TestConfiguration
    class Fixed {
        /** The roles are read in the asked entrance's own transaction ([AskedEntrance]); the store is mocked, so the transaction is nothing. */
        @Bean fun transactions(): PlatformTransactionManager = object : PlatformTransactionManager {
            override fun getTransaction(definition: TransactionDefinition?): TransactionStatus = SimpleTransactionStatus()
            override fun commit(status: TransactionStatus) = Unit
            override fun rollback(status: TransactionStatus) = Unit
        }
        @Bean fun keys() = IssuerKeys { NimbusJwtDecoder.withPublicKey(issuer.public as RSAPublicKey).build() }
        @Bean fun clock(): Clock = Clock.systemUTC()
    }

    @Autowired lateinit var mvc: MockMvc
    @MockitoBean lateinit var store: RefusalStore
    @MockitoBean lateinit var mandates: MandateStore
    @MockitoBean lateinit var acts: MandateActLog
    @MockitoBean lateinit var logins: Logins

    private val entrance = UUID.randomUUID()
    private val url = "/api/identity/entrances/$entrance/mandates/refusals"
    private fun body(reason: String?) =
        """{"partyId":"${UUID.randomUUID()}","on":"2026-01-10","protocolRef":"Протокол № 3"${reason?.let { ""","reason":"$it"""" } ?: ""}}"""
    private fun token(subject: String) = SignedJWT(
        JWSHeader(JWSAlgorithm.RS256),
        JWTClaimsSet.Builder().subject(subject).issuer(REFUSAL_REALM).audience("domuvai-api").expirationTime(Date.from(Instant.now().plusSeconds(300))).build(),
    ).apply { sign(RSASSASigner(issuer.private)) }.serialize()
    private fun send(body: String, subject: String = "operator") =
        mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(body).header(HttpHeaders.AUTHORIZATION, "Bearer ${token(subject)}"))

    @Test
    fun `PM-GOV-009 a refusal with no reason code, or one that is not a statutory ground, is a 400 in words naming the rule — nothing is stored`() {
        for (reason in listOf(null, "BUSY", "")) {
            send(body(reason)).andExpect(status().isBadRequest).andExpect(jsonPath("$.rule").value("PM-GOV-009"))
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("LASTING_ILLNESS")))
        }
        verify(store, never()).add(any(), any(), anyOrNull())
        send(body("PROLONGED_ABSENCE")).andExpect(status().isOk).andExpect(jsonPath("$.reason").value("PROLONGED_ABSENCE")).andExpect(jsonPath("$.on").value("2026-01-10"))
        send(body("LASTING_ILLNESS"), subject = "login-of-nobody").andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001"))
        mvc.perform(get(url).header(HttpHeaders.AUTHORIZATION, "Bearer ${token("operator")}")).andExpect(status().isOk)
        mvc.perform(get(url).header(HttpHeaders.AUTHORIZATION, "Bearer ${token("login-of-nobody")}")).andExpect(status().isForbidden)
    }
}
