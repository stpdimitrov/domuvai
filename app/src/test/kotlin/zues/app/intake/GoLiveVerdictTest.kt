package zues.app.intake

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.RETURNS_DEEP_STUBS
import org.mockito.Mockito.mock
import org.springframework.jdbc.core.simple.JdbcClient
import zues.app.identity_org.Deployment
import java.util.UUID

class GoLiveVerdictTest {

    private val jdbc = mock(JdbcClient::class.java, RETURNS_DEEP_STUBS)                       // no record: closed

    @Test
    fun `PM-FEE-014 a self-managed deployment reads as not gated`() {
        val entranceId = UUID.randomUUID()
        assertThat(GoLiveGate(jdbc, Deployment("SELF_MANAGED")).verdict(entranceId)).isEqualTo(GoLiveVerdict(false, false, null))
        assertThat(GoLiveGate(jdbc, Deployment("PROFESSIONAL")).verdict(entranceId)).isEqualTo(GoLiveVerdict(true, false, null))
    }
}
