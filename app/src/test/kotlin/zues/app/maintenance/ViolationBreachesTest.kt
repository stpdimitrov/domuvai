package zues.app.maintenance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import zues.app.evidence.BREACH_KINDS_BG

/** The register's kinds as the constative protocol words them (Rule: PM-DOC-003). */
class ViolationBreachesTest {
    @Test
    fun `PM-DOC-003 every kind the violation register records has its Bulgarian words in the protocol`() {
        assertThat(BREACH_KINDS_BG.keys).containsExactlyInAnyOrderElementsOf(ViolationKind.entries.map { it.name })
    }
}
