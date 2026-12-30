package zues.app.assembly

import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import zues.app.evidence.QesValidationUnavailable
import zues.app.identity_org.WhoAsks
import zues.app.policy.Asking
import java.util.UUID

/** How the ballot endpoint answers a QES it cannot validate or refuses, the service stubbed. */
class AbsenteeBallotWebTest {
    private val ballots = mock<AbsenteeBallotService>()
    private val who = mock<WhoAsks> { on { of(anyOrNull()) } doReturn Asking(null, null) }
    private val mvc = MockMvcBuilders.standaloneSetup(AbsenteeBallotController(ballots, mock(), who)).build()
    private val path = "/api/assembly/entrances/${UUID.randomUUID()}/assemblies/${UUID.randomUUID()}/agenda/${UUID.randomUUID()}/absentee-ballots"
    private val body = """{"ownerPartyId":"${UUID.randomUUID()}","choice":"FOR","signature":"QES","documentRef":"б 1","documentSha256":"${"ab".repeat(32)}","receivedOn":"2026-11-02","qes":{"signature":"c2lnbmVk","nameMatchConfirmed":true}}"""
    private fun enter() = mvc.perform(post(path).header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON).content(body))

    @Test
    fun `PM-GA-018 a QES ballot with no signature provider configured is a 503 naming the rule - nothing pretended valid`() {
        whenever(ballots.enter(any(), any(), any(), any(), any(), any())).thenThrow(QesValidationUnavailable())
        enter().andExpect(status().isServiceUnavailable).andExpect(jsonPath("$.rule").value("PM-GA-018"))
    }

    @Test
    fun `PM-GA-018 a QES the validation refuses is a 409 naming the rule`() {
        whenever(ballots.enter(any(), any(), any(), any(), any(), any())).thenThrow(QesRefused("the certificate's name is not the owner's name of record"))
        enter().andExpect(status().isConflict).andExpect(jsonPath("$.rule").value("PM-GA-018"))
    }

    private fun validation() = mvc.perform(
        post("$path/validation").contentType(MediaType.APPLICATION_JSON)
            .content("""{"ownerPartyId":"${UUID.randomUUID()}","choice":"FOR","documentSha256":"${"ab".repeat(32)}","receivedOn":"2026-11-02","qesSignature":"c2lnbmVk"}"""),
    )

    @Test
    fun `PM-GA-018 a validation with no signature provider configured is the record call's 503`() {
        whenever(ballots.validate(any(), any(), any(), any(), any())).thenThrow(QesValidationUnavailable())
        validation().andExpect(status().isServiceUnavailable).andExpect(jsonPath("$.rule").value("PM-GA-018"))
            .andExpect(jsonPath("$.error").value(QesValidationUnavailable().message!!))
    }

    @Test
    fun `PM-GA-018 a validation by a role the policy refuses is a 403 naming the rule`() {
        whenever(ballots.validate(any(), any(), any(), any(), any())).thenThrow(ActRefused("PM-SEC-001"))
        validation().andExpect(status().isForbidden).andExpect(jsonPath("$.rule").value("PM-SEC-001"))
    }
}
