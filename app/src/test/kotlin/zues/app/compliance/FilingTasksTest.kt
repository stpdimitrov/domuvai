package zues.app.compliance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import zues.app.identity_org.TermStart
import zues.app.identity_org.TermUnit
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** The list of an entrance's municipal filing tasks, from the tasks as they stand (PM-REG-001, PM-REG-002). */
class FilingTasksTest {

    private val entrance = UUID.randomUUID()

    private fun task(electedOn: String, inForceBefore: Int) =
        ComplianceSweep.filingTask(entrance, LocalDate.parse(electedOn), inForceBefore, LocalDate.parse(electedOn).plusDays(1), Instant.EPOCH)!!

    @Test
    fun `PM-REG-001 a filing task appears with its stored due date`() {
        val first = task("2026-03-15", 0)
        // A stored due day is served as stored, even one no term in force today would compute (no recomputation).
        val stored = first.copy(dueOn = LocalDate.parse("2026-04-01"))
        val listed = filingTaskList(listOf(FilingOnDay(stored, FilingStatus.DUE, null))) { false }.single()
        assertThat(listed.taskId).isEqualTo(stored.id)
        assertThat(listed.ruleId).isEqualTo("PM-REG-001")
        assertThat(listed.kind).isEqualTo(FilingKind.FIRST_FILING)
        assertThat(listed.electedOn).isEqualTo(LocalDate.parse("2026-03-15"))
        assertThat(listed.dueOn).isEqualTo(LocalDate.parse("2026-04-01"))
        assertThat(listed.status).isEqualTo(FilingStatus.DUE)
        assertThat(listed.packetComplete).isFalse()
        assertThat(listed.lastDay).isEqualTo(stored.dueOn)
        assertThat(listed.term!!.let { it.length to it.unit }).isEqualTo(1 to TermUnit.MONTHS)
        assertThat(listed.term!!.source).isNotBlank()
        assertThat(listed.term!!.confirmed).isFalse()
        assertThat(listed.coming!!.source).contains("чл. 21 ал. 1")
        assertThat(listed.coming!!.start).isEqualTo(TermStart.NOT_SET)
    }

    @Test
    fun `PM-REG-002 a change notice appears as its own task`() {
        val first = task("2026-01-10", 0)
        val change = task("2026-03-15", 1)
        val complete = mutableListOf<UUID>()
        val listed = filingTaskList(
            listOf(FilingOnDay(first, FilingStatus.FILED, null), FilingOnDay(change, FilingStatus.OVERDUE, null)),
        ) { complete += it.id; true }
        assertThat(listed.map { it.taskId }).containsExactly(change.id, first.id)               // open first
        assertThat(listed.map { it.kind }).containsExactly(FilingKind.CHANGE_NOTICE, FilingKind.FIRST_FILING)
        assertThat(listed[0].ruleId).isEqualTo("PM-REG-002")
        assertThat(listed[0].dueOn).isEqualTo(change.dueOn)
        assertThat(listed[0].packetComplete).isTrue()
        assertThat(listed[1].packetComplete).isNull()                                           // a FILED task's packet is not served
        assertThat(complete).containsExactly(change.id)                                          // nor judged
        assertThat(listed[0].term!!.let { it.length to it.unit }).isEqualTo(14 to TermUnit.DAYS)
        assertThat(listed[0].coming!!.let { it.length to it.unit }).isEqualTo(14 to TermUnit.DAYS)
    }
}
