package zues.app.compliance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.dao.DuplicateKeyException
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.app.evidence.Documents
import zues.app.evidence.StoredDocument
import zues.app.identity_org.AssociationFounders
import zues.app.identity_org.AssociationReading
import zues.app.identity_org.FoundedAssociation
import zues.app.identity_org.FoundersHolding
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Policy
import zues.app.policy.Role
import zues.app.policy.RoleSource
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** An association's yearly declaration over an in-memory store (PM-REG-012). */
class AssociationActivityTest {

    private val entrance = UUID.randomUUID()
    private val board = Asking(null, UUID.randomUUID())
    private val manager = Asking(null, UUID.randomUUID())
    private val controller = Asking(null, UUID.randomUUID())
    private var form = "ASSOCIATION"
    private var foundedOn: LocalDate? = null
    private val document = UUID.randomUUID()
    private val answers = mutableListOf<AssociationActivity>()
    private val raised = mutableListOf<AssociationReportTask>()
    private val today = LocalDate.parse("2027-03-01")
    private val at = Instant.parse("2027-03-01T08:00:00Z")

    private val declarations = mock<AssociationActivityRepository>()
    private val tasks = mock<AssociationReportTaskRepository>()
    private val documents = mock<Documents>()
    private val aggregates = mock<JdbcAggregateTemplate>()
    private val policy = Policy(listOf(RoleSource { who, entranceId, _ ->
        when (who.party) {
            board.party -> setOf(Held(Role.MB, entranceId))
            manager.party -> setOf(Held(Role.BM, entranceId))
            controller.party -> setOf(Held(Role.CTL, entranceId))
            else -> emptySet()
        }
    }))

    init {
        whenever(declarations.findByEntranceId(any())).thenAnswer { answers.toList() }
        whenever(tasks.findByEntranceId(any())).thenAnswer { raised.toList() }
        whenever(documents.find(any(), any())).thenAnswer { a -> if (a.arguments[1] == document) mock<StoredDocument>() else null }
        whenever(aggregates.insert(any<Any>())).thenAnswer { a ->
            when (val row = a.arguments[0]) {
                is AssociationActivity -> answers += row
            }
            a.arguments[0]
        }
        whenever(tasks.insertIfAbsent(any(), any(), any(), any(), any(), any(), any(), any())).thenAnswer { a ->
            val year = a.arguments[2] as Int
            if (raised.any { it.activityYear == year }) 0 else {
                raised += AssociationReportTask(
                    a.arguments[0] as UUID, a.arguments[1] as UUID, year, a.arguments[3] as String, a.arguments[4] as String,
                    a.arguments[5] as String, a.arguments[6] as String, (a.arguments[7] as Timestamp).toInstant(),
                )
                1
            }
        }
    }

    private val activities = activitiesAt(at)

    private fun activitiesAt(instant: Instant) = AssociationActivities(
        declarations, tasks,
        AssociationFounders { _, _, _ -> FoundersHolding(form, emptyMap(), emptyList()) },
        mock<AssociationReading> {
            on { foundedBy(any(), any()) }.thenAnswer { foundedOn?.let { on -> mock<FoundedAssociation> { on { agreedOn }.thenReturn(on) } } }
        },
        documents, policy, aggregates, Clock.fixed(instant, ZoneOffset.UTC),
    )

    private fun answer(beyond: Boolean, year: Int = 2026) = DeclareActivity(year, beyond, document)

    @Test
    fun `PM-REG-012 an association that declares only чл 25 ал 1 activity owes no report for the year`() {
        val year = activities.declare(entrance, answer(false), board)
        assertThat(year.status).isEqualTo(ActivityStatus.EXEMPT)
        assertThat(year.task).isNull()
        assertThat(year.declaration!!.basis).contains("exempt under чл. 25 ал. 6", "evidence document $document", "as MB")
        assertThat(year.declaration!!.basisHash).isEqualTo(ComplianceSweep.sha256(year.declaration!!.basis))
        assertThat(activities.sweep(entrance, today, at)).isZero()
        assertThat(raised).isEmpty()
    }

    @Test
    fun `PM-REG-012 a yes raises the task once`() {
        val year = activities.declare(entrance, answer(true), board)
        assertThat(year.status).isEqualTo(ActivityStatus.REPORT_MAY_BE_OWED)
        assertThat(year.task!!.basis).contains("ask the accountant", "2026", "no due day")
        assertThat(activities.sweep(entrance, today, at)).isZero()
        assertThat(raised).hasSize(1)
        assertThatThrownBy { activities.declare(entrance, answer(false), board) }.hasMessageContaining("already answered")
    }

    @Test
    fun `PM-REG-012 an unanswered past year raises the task once, and a later no closes it`() {
        foundedOn = LocalDate.parse("2025-06-01")
        assertThat(activities.sweep(entrance, today, at)).isEqualTo(2)
        assertThat(raised.map { it.activityYear }).containsExactly(2025, 2026)
        assertThat(activities.sweep(entrance, today, at)).isZero()
        assertThat(activities.declare(entrance, answer(false), board).status).isEqualTo(ActivityStatus.EXEMPT)
        assertThat(activities.of(entrance, manager).map { Triple(it.year, it.status, it.task != null) }).containsExactly(
            Triple(2026, ActivityStatus.EXEMPT, false), Triple(2025, ActivityStatus.REPORT_MAY_BE_OWED, true),
        )
    }

    @Test
    fun `PM-REG-012 with no agreement on record only the last ended year is asked`() {
        form = "GA+ASSOCIATION"
        assertThat(activities.sweep(entrance, today, at)).isEqualTo(1)
        assertThat(raised.single().activityYear).isEqualTo(2026)
    }

    @Test
    fun `PM-REG-012 the sole manager answers as the board of one`() {
        assertThat(activities.declare(entrance, answer(false), manager).declaration!!.basis).contains("as BM")
    }

    @Test
    fun `PM-REG-012 a year has ended once it has ended in Sofia, not in UTC`() {
        val late = activitiesAt(Instant.parse("2026-12-31T22:30:00Z"))                       // 00:30 on 1 January 2027 in Sofia
        assertThat(late.declare(entrance, answer(false), board).status).isEqualTo(ActivityStatus.EXEMPT)
    }

    @Test
    fun `PM-REG-012 an answer that lost the race is refused as a known duplicate is`() {
        whenever(aggregates.insert(any<Any>())).thenThrow(RuntimeException(DuplicateKeyException("association_activity_once")))
        assertThatThrownBy { activities.declare(entrance, answer(true), board) }
            .isInstanceOf(ActivityRefused::class.java).hasMessageContaining("already answered")
        assertThat(raised).isEmpty()
    }

    @Test
    fun `PM-REG-012 a non-association raises nothing and is not declared`() {
        form = "GA"
        assertThat(activities.sweep(entrance, today, at)).isZero()
        assertThatThrownBy { activities.declare(entrance, answer(true), board) }.isInstanceOf(ActivityRefused::class.java)
        assertThat(raised).isEmpty()
    }

    @Test
    fun `PM-REG-012 only the board or the sole manager answers, for an ended year since the founding, with a stored document`() {
        assertThatThrownBy { activities.declare(entrance, answer(false), controller) }.isInstanceOf(ActivityForbidden::class.java)
        assertThatThrownBy { activities.declare(entrance, answer(false, 2027), board) }.hasMessageContaining("has not ended")
        foundedOn = LocalDate.parse("2026-01-01")
        assertThatThrownBy { activities.declare(entrance, answer(false, 2025), board) }.hasMessageContaining("not founded")
        assertThatThrownBy { activities.declare(entrance, DeclareActivity(2026, false, UUID.randomUUID()), board) }.hasMessageContaining("no document")
        assertThat(answers).isEmpty()
    }
}
