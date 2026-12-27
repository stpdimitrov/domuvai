package zues.app.compliance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.app.evidence.Documents
import zues.app.evidence.StoredDocument
import org.springframework.context.ApplicationEventPublisher
import zues.kernel.PreconditionNotMet
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** The evidence slot of a municipal filing, over an in-memory store (PM-REG-008). */
class MunicipalFilingTest {

    private val entrance = UUID.randomUUID()
    private val chair = UUID.randomUUID()
    private val stored = mutableListOf<StatutoryTask>()
    private val metRows = mutableListOf<StatutoryTaskMet>()
    private val acks = mutableListOf<FilingAcknowledgement>()
    private val lodgedRows = mutableListOf<FilingLodged>()
    private val published = mutableListOf<DeviationTaken>()
    private val storedDocs = mutableSetOf<UUID>()

    private val tasks = mock<StatutoryTaskRepository>()
    private val met = mock<StatutoryTaskMetRepository>()
    private val acknowledgements = mock<FilingAcknowledgementRepository>()
    private val lodgings = mock<FilingLodgedRepository>()
    private val gate = DeviationGate(ApplicationEventPublisher { published += it as DeviationTaken })
    private val documents = mock<Documents>()
    private val aggregates = mock<JdbcAggregateTemplate>()

    init {
        whenever(tasks.findById(any())).thenAnswer { a -> stored.firstOrNull { it.id == a.arguments[0] } }
        whenever(tasks.findByEntranceIdAndRuleId(any(), any())).thenAnswer { a -> stored.filter { it.entranceId == a.arguments[0] && it.ruleId == a.arguments[1] } }
        whenever(met.findAllById(any())).thenAnswer { a -> val ids = (a.arguments[0] as Iterable<*>).toSet(); metRows.filter { it.taskId in ids } }
        whenever(acknowledgements.findByTaskIdIn(any())).thenAnswer { a -> val ids = (a.arguments[0] as Collection<*>).toSet(); acks.filter { it.taskId in ids } }
        whenever(lodgings.findByTaskIdIn(any())).thenAnswer { a -> val ids = (a.arguments[0] as Collection<*>).toSet(); lodgedRows.filter { it.taskId in ids } }
        whenever(documents.find(any(), any())).thenAnswer { a -> if (a.arguments[1] in storedDocs) mock<StoredDocument>() else null }
        whenever(aggregates.insert(any<Any>())).thenAnswer { a ->
            when (val row = a.arguments[0]) {
                is FilingAcknowledgement -> acks += row
                is StatutoryTaskMet -> metRows += row
                is FilingLodged -> lodgedRows += row
            }
            a.arguments[0]
        }
    }

    private val filings = MunicipalFilings(tasks, met, acknowledgements, lodgings, documents, aggregates, gate, Clock.fixed(Instant.parse("2026-04-20T08:00:00Z"), ZoneOffset.UTC))

    private fun filingTask(rule: String = "PM-REG-001"): StatutoryTask {
        val t = ComplianceSweep.filingTask(entrance, LocalDate.parse("2026-03-15"), if (rule == "PM-REG-001") 0 else 1, LocalDate.parse("2026-03-16"), Instant.EPOCH)!!
        stored += t
        return t
    }

    private fun status(task: StatutoryTask, on: String) = filings.of(entrance, LocalDate.parse(on)).single { it.task.id == task.id }

    @Test
    fun `PM-REG-008 a filing is FILED only with an acknowledgement reference or upload`() {
        val task = filingTask()
        listOf(AcknowledgeFiling(acknowledgedOn = LocalDate.parse("2026-04-10")), AcknowledgeFiling("   ", null, LocalDate.parse("2026-04-10"))).forEach { bare ->
            assertThatThrownBy { filings.acknowledge(entrance, task.id, bare, chair) }.isInstanceOf(FilingRefused::class.java).hasMessageContaining("PM-REG-008")
        }
        val unknownDoc = UUID.randomUUID()
        assertThatThrownBy { filings.acknowledge(entrance, task.id, AcknowledgeFiling(null, unknownDoc, LocalDate.parse("2026-04-10")), chair) }
            .isInstanceOf(FilingRefused::class.java).hasMessageContaining("no document")
        assertThat(acks).isEmpty()
        assertThat(metRows).isEmpty()
        assertThat(status(task, "2026-04-20").status).isEqualTo(FilingStatus.OVERDUE)

        val ack = filings.acknowledge(entrance, task.id, AcknowledgeFiling(" СО-94-00-123 ", null, LocalDate.parse("2026-04-10")), chair)
        assertThat(ack.authorityRef).isEqualTo("СО-94-00-123")
        assertThat(ack.recordedBy).isEqualTo(chair)
        assertThat(metRows.single().metOn).isEqualTo(LocalDate.parse("2026-04-10"))
        assertThat(metRows.single().basis).contains("reference СО-94-00-123", ack.id.toString())
        assertThat(status(task, "2026-04-09").status).isEqualTo(FilingStatus.DUE)
        assertThat(status(task, "2026-04-10").status).isEqualTo(FilingStatus.FILED)
        assertThat(status(task, "2026-04-10").acknowledgement).isEqualTo(ack)
        assertThatThrownBy { filings.acknowledge(entrance, task.id, AcknowledgeFiling("again", null, LocalDate.parse("2026-04-11")), chair) }
            .isInstanceOf(FilingRefused::class.java).hasMessageContaining("already FILED")
    }

    @Test
    fun `PM-REG-008 an uploaded acknowledgement files a change, and its day must lie between the election and today`() {
        val task = filingTask("PM-REG-002")
        val doc = UUID.randomUUID().also { storedDocs += it }
        listOf("2026-03-14", "2026-04-21").forEach { day ->
            assertThatThrownBy { filings.acknowledge(entrance, task.id, AcknowledgeFiling(null, doc, LocalDate.parse(day)), chair) }.isInstanceOf(FilingRefused::class.java)
        }
        filings.acknowledge(entrance, task.id, AcknowledgeFiling(null, doc, LocalDate.parse("2026-03-20")), chair)
        assertThat(status(task, "2026-04-20").status).isEqualTo(FilingStatus.FILED)
        assertThat(acks.single().documentId).isEqualTo(doc)
    }

    @Test
    fun `PM-REG-008 no acknowledgement is taken for another entrance's task or for a task that is no filing`() {
        val task = filingTask()
        assertThatThrownBy { filings.acknowledge(UUID.randomUUID(), task.id, AcknowledgeFiling("ref", null, LocalDate.parse("2026-04-10")), chair) }.isInstanceOf(FilingRefused::class.java)
        val other = task.copy(id = UUID.randomUUID(), ruleId = "PM-GA-001").also { stored += it }
        assertThatThrownBy { filings.acknowledge(entrance, other.id, AcknowledgeFiling("ref", null, LocalDate.parse("2026-04-10")), chair) }.isInstanceOf(FilingRefused::class.java)
        assertThat(acks).isEmpty()
    }

    @Test
    fun `PM-REG-008 a filing lodged without its acknowledgement and without a deviation is refused`() {
        val task = filingTask()
        listOf(LodgeFiling(LocalDate.parse("2026-04-10")), LodgeFiling(LocalDate.parse("2026-04-10"), "late-upload", "  ")).forEach { bare ->
            assertThatThrownBy { filings.lodge(entrance, task.id, bare, chair) }.isInstanceOf(PreconditionNotMet::class.java).hasMessageContaining("PM-SYS-006")
        }
        assertThat(lodgedRows).isEmpty()
        assertThat(published).isEmpty()
        assertThat(status(task, "2026-04-20").status).isEqualTo(FilingStatus.OVERDUE)
    }

    @Test
    fun `PM-SYS-006 a filing lodged under a late-upload deviation is FILED_ACK_PENDING until its acknowledgement files it`() {
        val task = filingTask()
        val filedOn = task.dueOn.minusDays(1)
        val lodged = filings.lodge(entrance, task.id, LodgeFiling(filedOn, " late-upload ", "the stamped copy is still at the municipality"), chair)
        val taken = published.single()
        assertThat(taken.deviation.precondition).isEqualTo(PaperworkPrecondition.LATE_UPLOAD.code)
        assertThat(taken.deviation.reason).isEqualTo("the stamped copy is still at the municipality")
        assertThat(taken.recordedBy).isEqualTo(chair)
        assertThat(taken.module to taken.act).isEqualTo("compliance" to "file-acknowledgement-to-follow")
        assertThat(taken.actId).isEqualTo(lodged.id)
        assertThat(lodged.deviationId).isEqualTo(taken.deviationId)
        assertThat(lodged.basisHash).isEqualTo(ComplianceSweep.sha256(lodged.basis))
        assertThat(status(task, filedOn.minusDays(1).toString()).status).isEqualTo(FilingStatus.DUE)
        // As served: FILED_ACK_PENDING up to its due day, OVERDUE past it — never FILED — and the day lodged said with it.
        fun served(on: LocalDate) = filingTaskList(filings.of(entrance, on)) { null }.single { it.taskId == task.id }
        assertThat(served(task.dueOn).status).isEqualTo(FilingStatus.FILED_ACK_PENDING)
        assertThat(served(task.dueOn).lodgedOn).isEqualTo(filedOn)
        assertThat(served(task.dueOn.plusDays(1)).status).isEqualTo(FilingStatus.OVERDUE)
        assertThat(served(task.dueOn.plusDays(1)).lodgedOn).isEqualTo(filedOn)
        assertThat(status(task, task.dueOn.toString()).acknowledgement).isNull()
        assertThat(metRows).isEmpty()                                                           // no task met: the sweep and the penalty register see it open
        assertThatThrownBy { filings.lodge(entrance, task.id, LodgeFiling(LocalDate.parse("2026-04-11"), "late-upload", "again"), chair) }
            .isInstanceOf(FilingRefused::class.java).hasMessageContaining("already lodged")

        assertThatThrownBy { filings.acknowledge(entrance, task.id, AcknowledgeFiling("СО-94-00-123", null, filedOn.minusDays(1)), chair) }
            .isInstanceOf(FilingRefused::class.java).hasMessageContaining("precedes the filing")
        filings.acknowledge(entrance, task.id, AcknowledgeFiling("СО-94-00-123", null, filedOn), chair)
        assertThat(status(task, "2026-04-20").status).isEqualTo(FilingStatus.FILED)
        assertThat(served(LocalDate.parse("2026-04-20")).lodgedOn).isNull()
        assertThat(published).containsExactly(taken)                                             // the deviation stays on record
        assertThat(lodgedRows).containsExactly(lodged)
    }

    @Test
    fun `PM-SYS-006 a deviation from any precondition but late-upload is refused and nothing is written`() {
        val task = filingTask()
        assertThatThrownBy { filings.lodge(entrance, task.id, LodgeFiling(LocalDate.parse("2026-04-10"), "quorum", "half the owners came"), chair) }
            .isInstanceOf(DeviationRefused::class.java)
        assertThatThrownBy { filings.lodge(entrance, task.id, LodgeFiling(LocalDate.parse("2026-04-10"), "missing-photo-evidence", "no photo"), chair) }
            .isInstanceOf(PreconditionNotMet::class.java)
        assertThatThrownBy { filings.lodge(entrance, task.id, LodgeFiling(LocalDate.parse("2026-04-21"), "late-upload", "lodged tomorrow"), chair) }
            .isInstanceOf(FilingRefused::class.java)
        assertThat(lodgedRows).isEmpty()
        assertThat(published).isEmpty()
        assertThat(status(task, "2026-04-20").status).isEqualTo(FilingStatus.OVERDUE)
    }
}
