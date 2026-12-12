package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** The order of the acts that execute a passed expulsion: GA decision → written warning → court filing. */
class ExpulsionTest {

    private val decision = UUID.randomUUID()
    private val decidedOn = LocalDate.parse("2026-12-01")
    private fun on(day: String) = LocalDate.parse(day)

    private fun step(kind: ExpulsionStepKind, day: String, warning: UUID? = null) = ExpulsionStep(
        UUID.randomUUID(), UUID.randomUUID(), decision, kind, on(day),
        UUID.randomUUID().takeIf { kind == ExpulsionStepKind.WARNING }, UUID.randomUUID().takeIf { kind == ExpulsionStepKind.WARNING },
        "ab".repeat(32).takeIf { kind == ExpulsionStepKind.WARNING },
        "Районен съд София".takeIf { kind == ExpulsionStepKind.FILING }, "123/2026".takeIf { kind == ExpulsionStepKind.FILING }, warning,
        "basis", "00".repeat(32), "1.3", "0.9.0", UUID.randomUUID(), "iss", "sub", Instant.parse("2026-12-05T09:00:00Z"), UUID.randomUUID(),
    )

    private fun refused(kind: ExpulsionStepKind, day: String, earlier: List<ExpulsionStep> = emptyList(), itemType: String? = "EXPULSION") =
        expulsionStepRefused(itemType, kind, on(day), decidedOn, earlier)

    @Test
    fun `PM-DEBT-005 a court filing before the written warning is refused - the warning is what it attaches`() {
        assertThat(refused(ExpulsionStepKind.FILING, "2026-12-10")).contains("no written warning").contains("PM-DEBT-005")
        val warning = step(ExpulsionStepKind.WARNING, "2026-12-08")
        assertThat(refused(ExpulsionStepKind.FILING, "2026-12-07", listOf(warning))).contains("on or after the written warning").contains("PM-DEBT-005")
    }

    @Test
    fun `PM-DEBT-005 the full order is accepted - decision, then warning, then filing - each once, none before the decision`() {
        assertThat(refused(ExpulsionStepKind.WARNING, "2026-11-30")).contains("after the decision")
        assertThat(refused(ExpulsionStepKind.WARNING, "2026-12-01")).isNull()          // on the decision's day
        val warning = step(ExpulsionStepKind.WARNING, "2026-12-03")
        assertThat(refused(ExpulsionStepKind.WARNING, "2026-12-04", listOf(warning))).contains("recorded once")
        assertThat(refused(ExpulsionStepKind.FILING, "2026-12-03", listOf(warning))).isNull()   // no waiting period: no rule states one
        val filing = step(ExpulsionStepKind.FILING, "2026-12-03", warning.id)
        assertThat(refused(ExpulsionStepKind.FILING, "2026-12-09", listOf(warning, filing))).contains("recorded once")
    }

    @Test
    fun `PM-DEBT-005 a decision that is not a passed expulsion is refused a warning and a filing`() {
        for (kind in ExpulsionStepKind.entries) {
            assertThat(refused(kind, "2026-12-03", itemType = "GENERAL")).contains("only a passed EXPULSION decision").contains("PM-DEBT-005")
            assertThat(refused(kind, "2026-12-03", itemType = null)).contains("only a passed EXPULSION decision")   // not passed: no item type
        }
    }
}
