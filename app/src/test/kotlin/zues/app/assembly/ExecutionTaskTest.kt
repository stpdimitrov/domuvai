package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import java.time.Clock
import java.time.ZoneOffset
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Which decisions an announcement obliges to be executed, and the task each one gets. */
class ExecutionTaskTest {

    private val entrance = UUID.randomUUID()
    private val assembly = UUID.randomUUID()
    private val at = Instant.parse("2026-10-01T09:00:00Z")

    private fun decision(outcome: String, statedTerm: LocalDate? = null) = Decision(
        UUID.randomUUID(), entrance, assembly, UUID.randomUUID(), 1, "GENERAL@2009-01-01", "REPRESENTED", "MORE_THAN", BigDecimal(50),
        BigDecimal(75), BigDecimal(50), BigDecimal(25), BigDecimal.ZERO, outcome, "PROVISIONAL", "basis", "hash", "v", "e", at,
        UUID.randomUUID(), "iss", "sub", statedTerm = statedTerm,
    )

    private fun merge(of: Decision, outcome: String) = MergedDecision(
        UUID.randomUUID(), entrance, assembly, of.agendaItemId, of.id, BigDecimal(100), BigDecimal(60), BigDecimal(40), BigDecimal.ZERO,
        outcome, "basis", "hash", "v", "e", at, UUID.randomUUID(), "iss", "sub",
    )

    private fun posting(on: String) =
        ProtocolPosting(UUID.randomUUID(), entrance, assembly, LocalDate.parse(on), UUID.randomUUID(), "iss", "sub", at, place = "the notice board")

    @Test
    fun `PM-GA-025 every decision adopted gets a task and a rejected item none - an item tagged for absentee ballots by its merged outcome only`() {
        val passed = decision("PASSED")
        val rejected = decision("NOT_PASSED")
        val unmerged = decision("PASSED")                          // eligible, not yet merged: not settled
        val mergedIn = decision("NOT_PASSED")                      // eligible, merged to PASSED
        val mergedOut = decision("PASSED")                         // eligible, merged to NOT_PASSED
        val eligible = setOf(unmerged, mergedIn, mergedOut).map { it.agendaItemId }.toSet()
        val merges = mapOf(mergedIn.id to merge(mergedIn, "PASSED"), mergedOut.id to merge(mergedOut, "NOT_PASSED"))
        assertThat(adopted(listOf(passed, rejected, unmerged, mergedIn, mergedOut), eligible, merges)).containsExactly(passed, mergedIn)
    }

    @Test
    fun `PM-GA-025 the task is due on the term the decision states, otherwise 14 days from the posting's day - with its basis and versions`() {
        val posted = posting("2026-10-01")
        val stated = executionTask(decision("PASSED", LocalDate.parse("2027-01-30")), posted, at)!!
        assertThat(stated.dueOn).isEqualTo(LocalDate.parse("2027-01-30"))
        val unstated = decision("PASSED")
        val task = executionTask(unstated, posted, at)!!
        val due = executionDue("2026-10-01", null)!!
        assertThat(task.dueOn).isEqualTo(LocalDate.parse("2026-10-15"))
        assertThat(listOf(task.basis, task.basisHash, task.lawVersion, task.engineVersion)).containsExactly(due.basis, due.basisHash, due.lawVersion, due.engineVersion)
        assertThat(listOf(task.entranceId, task.assemblyId, task.decisionId, task.postingId)).containsExactly(entrance, assembly, unstated.id, posted.id)
        assertThat(executionTask(unstated, posting("2026-09-02"), at)).isNull()     // no law in force that day: no day is invented
    }

    @Test
    fun `PM-GA-025 an act after the posting opens a task only for a decision still without one - never a second`() {
        val first = decision("PASSED")
        val later = decision("PASSED")
        val posted = posting("2026-10-01")
        val held = executionTask(first, posted, at)!!
        val aggregates = mock<JdbcAggregateTemplate> { on { insert(any<ExecutionTask>()) } doAnswer { it.getArgument(0) } }
        val tasks = ExecutionTasks(
            mock { on { findByAssemblyId(assembly) } doReturn listOf(first, later) },
            mock { on { findByAssemblyIdOrderByOrdinal(assembly) } doReturn emptyList() },
            mock(), mock(),
            mock { on { findByAssemblyId(assembly) } doReturn listOf(held) },
            mock(), mock(), aggregates, mock(), Clock.fixed(at, ZoneOffset.UTC), RowsOnAggregates(aggregates)
        )
        assertThat(tasks.open(posted).map { it.decisionId }).containsExactly(later.id)
        val inserted = argumentCaptor<ExecutionTask>()
        verify(aggregates, times(1)).insert(inserted.capture())
        assertThat(inserted.firstValue.decisionId).isEqualTo(later.id)
    }

    private fun paper(statedTerm: LocalDate? = null) = PaperDecision(
        UUID.randomUUID(), entrance, "Ремонт на покрива", LocalDate.parse("2026-09-20"), "Протокол № 3", "шкаф", "Иван Иванов", "basis", "hash", "v", "e",
        "iss", "sub", at, statedTerm = statedTerm,
    )

    private fun paperPosting(of: PaperDecision, on: String) =
        PaperProtocolPosting(UUID.randomUUID(), entrance, of.id, LocalDate.parse(on), "the notice board", UUID.randomUUID(), "iss", "sub", at, UUID.randomUUID())

    @Test
    fun `PM-GA-025 a paper decision's task is due on the term it states, otherwise 14 days from its posting's day - under its own id, naming no assembly`() {
        val stating = paper(LocalDate.parse("2027-01-30"))
        assertThat(executionTask(stating, paperPosting(stating, "2026-10-01"), at)!!.dueOn).isEqualTo(LocalDate.parse("2027-01-30"))
        val silent = paper()
        val posted = paperPosting(silent, "2026-10-01")
        val task = executionTask(silent, posted, at)!!
        val due = executionDue("2026-10-01", null)!!
        assertThat(task.dueOn).isEqualTo(LocalDate.parse("2026-10-15"))
        assertThat(listOf(task.basis, task.basisHash, task.lawVersion, task.engineVersion)).containsExactly(due.basis, due.basisHash, due.lawVersion, due.engineVersion)
        assertThat(listOf(task.entranceId, task.paperDecisionId, task.paperPostingId)).containsExactly(entrance, silent.id, posted.id)
        assertThat(listOf(task.assemblyId, task.decisionId, task.postingId)).containsOnlyNulls()
        assertThat(executionTask(silent, paperPosting(silent, "2026-09-02"), at)).isNull()   // no law in force that day: no day is invented
    }

    @Test
    fun `PM-GA-025 a paper decision's posting opens its task once - a request repeated for it opens none`() {
        val decided = paper()
        val posted = paperPosting(decided, "2026-10-01")
        val aggregates = mock<JdbcAggregateTemplate> { on { insert(any<ExecutionTask>()) } doAnswer { it.getArgument(0) } }
        val held = mutableListOf<ExecutionTask>()
        val tasks = ExecutionTasks(
            mock(), mock(), mock(),
            mock { on { findById(decided.id) } doReturn java.util.Optional.of(decided) },
            mock { on { findByPaperDecisionId(decided.id) } doAnswer { held.singleOrNull() } },
            mock(), mock(), aggregates, mock(), Clock.fixed(at, ZoneOffset.UTC), RowsOnAggregates(aggregates)
        )
        val opened = tasks.open(posted)!!.also { held += it }
        assertThat(opened.paperDecisionId).isEqualTo(decided.id)
        assertThat(tasks.open(posted)).isNull()
        verify(aggregates, times(1)).insert(any<ExecutionTask>())
    }
}
