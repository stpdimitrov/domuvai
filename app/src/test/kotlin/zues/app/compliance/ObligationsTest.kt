package zues.app.compliance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import zues.app.policy.Role
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class ObligationsTest {

    private val entrance = UUID.randomUUID()
    private val due = LocalDate.parse("2026-12-01")

    private fun task(rule: String = "PM-GA-001") =
        StatutoryTask(UUID.randomUUID(), entrance, rule, "2026", due, "b", "h", "v", "e", Instant.EPOCH)

    private fun record(task: StatutoryTask, owner: Role? = null, document: UUID? = null) =
        ObligationRecord(UUID.randomUUID(), entrance, task.id, owner, document, UUID.randomUUID(), Instant.EPOCH, "b", "h", "v", "e")

    @Test
    fun `PM-MNT-006 an obligation nobody reassigned is the manager's, the board's where one stands, the controller's for the cashbox audit`() {
        assertThat(defaultOwner("PM-GA-001", setOf(Role.BM, Role.CTL))).isEqualTo(Role.BM)
        assertThat(defaultOwner("PM-GA-001", setOf(Role.MB, Role.CTL))).isEqualTo(Role.MB)
        assertThat(defaultOwner("PM-GA-001", emptySet())).isEqualTo(Role.BM)
        assertThat(defaultOwner(ComplianceSweep.GOV_CASHBOX, setOf(Role.MB))).isEqualTo(Role.CTL)
    }

    @Test
    fun `PM-MNT-006 an obligation carries its due day and the latest owner and evidence document recorded for it`() {
        val task = task()
        val first = UUID.randomUUID()
        val onDay = stateOn(task, null, due.plusDays(1))
        val bare = obligation(onDay, listOf(record(task(), Role.CSH, first)), setOf(Role.BM))     // another task's record
        assertThat(listOf(bare.dueOn, bare.state, bare.owner, bare.evidenceDocumentId)).containsExactly(due, TaskState.OVERDUE, Role.BM, null)

        val records = listOf(record(task, Role.CTL), record(task, document = first), record(task, Role.CSH))
        val kept = obligation(onDay, records, setOf(Role.BM))
        assertThat(kept.owner).isEqualTo(Role.CSH)
        assertThat(kept.evidenceDocumentId).isEqualTo(first)
    }
}
