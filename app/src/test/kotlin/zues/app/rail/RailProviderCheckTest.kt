package zues.app.rail

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.mock.env.MockEnvironment

/** The condition of ADR-007's acceptance: only the sandbox starts, until counsel's answer is recorded. */
class RailProviderCheckTest {

    @Test
    fun `PM-AI-008 absent or sandbox starts the sandbox, which reaches no bank`() {
        assertThat(RailProviderCheck("").enforce()).isInstanceOf(SandboxRailProvider::class.java)
        assertThat(RailProviderCheck(" sandbox ").enforce().name).isEqualTo("sandbox")
        assertThat(RailProviderConfig().railProvider(MockEnvironment())).isInstanceOf(SandboxRailProvider::class.java)
    }

    @Test
    fun `PM-FUND-004 any other provider stops the start, naming ADR-007 and the missing counsel answer`() {
        listOf("live", "SANDBOX", "psd2-partner", "none").forEach { value ->
            assertThatThrownBy { RailProviderCheck(value).enforce() }.describedAs(value)
                .isInstanceOf(LiveRailRefused::class.java).hasMessageContaining("ADR-007").hasMessageContaining("counsel")
        }
        val env = MockEnvironment().withProperty("domuvai.rail.provider", "live")
        assertThatThrownBy { RailProviderConfig().railProvider(env) }.isInstanceOf(LiveRailRefused::class.java)
    }
}
