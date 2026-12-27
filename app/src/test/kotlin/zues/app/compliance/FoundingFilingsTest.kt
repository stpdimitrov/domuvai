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
import zues.app.identity_org.AssociationReading
import zues.app.identity_org.FoundedAssociation
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Policy
import zues.app.policy.Role
import zues.app.policy.RoleSource
import zues.law.FOUNDING_FILING_TERM_DAYS
import zues.law.constantInForce
import zues.law.statutoryDeadline
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** The evidence of an association's filing over an in-memory store (PM-GOV-012). */
class FoundingFilingsTest {

    private val entrance = UUID.randomUUID()
    private val manager = Asking(null, UUID.randomUUID())
    private val owner = Asking(null, UUID.randomUUID())
    private val document = UUID.randomUUID()
    private val association = FoundedAssociation(UUID.randomUUID(), "Сдружение", LocalDate.parse("2026-11-02"), null)
    private val records = mutableListOf<FoundingFiling>()
    private val stored = mutableListOf<StatutoryTask>()
    private val metRows = mutableListOf<StatutoryTaskMet>()

    private val repository = mock<FoundingFilingRepository>()
    private val tasks = mock<StatutoryTaskRepository>()
    private val met = mock<StatutoryTaskMetRepository>()
    private val associations = mock<AssociationReading>()
    private val documents = mock<Documents>()
    private val aggregates = mock<JdbcAggregateTemplate>()
    private val policy = Policy(listOf(RoleSource { who, entranceId, _ -> when {
        who.party != manager.party -> setOf(Held(Role.OWN, entranceId))
        entranceId == entrance -> setOf(Held(Role.BM, entranceId))
        else -> emptySet()
    } }))

    init {
        whenever(repository.findByEntranceId(any())).thenAnswer { a -> records.filter { it.entranceId == a.arguments[0] } }
        whenever(tasks.findByEntranceIdAndRuleId(any(), any())).thenAnswer { a -> stored.filter { it.ruleId == a.arguments[1] } }
        whenever(met.findAllById(any())).thenAnswer { a -> val ids = (a.arguments[0] as Iterable<*>).toSet(); metRows.filter { it.taskId in ids } }
        whenever(associations.foundedBy(any(), any())).thenReturn(association)
        whenever(documents.find(any(), any())).thenAnswer { a -> if (a.arguments[1] == document) mock<StoredDocument>() else null }
        whenever(aggregates.insert(any<Any>())).thenAnswer { a ->
            when (val row = a.arguments[0]) {
                is FoundingFiling -> records += row
                is StatutoryTask -> stored += row
                is StatutoryTaskMet -> metRows += row
            }
            a.arguments[0]
        }
    }

    private val filings = FoundingFilings(repository, tasks, met, associations, documents, policy, aggregates, Clock.fixed(Instant.parse("2026-11-20T08:00:00Z"), ZoneOffset.UTC))

    private fun record(step: FoundingStep, on: String, doc: UUID? = document) =
        filings.record(entrance, RecordFoundingStep(step, LocalDate.parse(on), doc), manager)

    @Test
    fun `PM-GOV-012 the two chained tasks are each met on the day of their evidence, the BULSTAT one due seven days after the certificate`() {
        record(FoundingStep.REGISTER_FILED, "2026-11-10")
        val filing = stored.single()
        assertThat(filing.dueOn).isEqualTo(LocalDate.parse("2026-11-16"))
        assertThat(metRows.single().metOn).isEqualTo(LocalDate.parse("2026-11-10"))

        record(FoundingStep.CERTIFICATE_RECEIVED, "2026-11-12")
        val bulstat = stored.last()
        assertThat(bulstat.subject).startsWith("bulstat/")
        assertThat(bulstat.dueOn).isEqualTo(LocalDate.parse("2026-11-19"))
        assertThat(bulstat.basis).contains("FOUNDING_BULSTAT_TERM_DAYS 7", "unconfirmed")
        assertThat(metRows).hasSize(1)

        val applied = record(FoundingStep.BULSTAT_APPLIED, "2026-11-18")
        assertThat(applied.basisHash).isEqualTo(ComplianceSweep.sha256(applied.basis))
        assertThat(metRows.map { it.taskId }).containsExactly(filing.id, bulstat.id)
        assertThat(stored).hasSize(2)
    }

    @Test
    fun `PM-GOV-012 a step without its evidence document, out of order, repeated or dated outside the window is refused`() {
        listOf(
            { record(FoundingStep.REGISTER_FILED, "2026-11-10", null) },
            { record(FoundingStep.REGISTER_FILED, "2026-11-10", UUID.randomUUID()) },
            { record(FoundingStep.REGISTER_FILED, "2026-11-01") },
            { record(FoundingStep.REGISTER_FILED, "2026-11-21") },
            { record(FoundingStep.CERTIFICATE_RECEIVED, "2026-11-12") },
            { record(FoundingStep.BULSTAT_APPLIED, "2026-11-12") },
        ).forEach { assertThatThrownBy { it() }.isInstanceOf(FoundingStepRefused::class.java) }
        assertThat(records).isEmpty()
        record(FoundingStep.REGISTER_FILED, "2026-11-10")
        assertThatThrownBy { record(FoundingStep.REGISTER_FILED, "2026-11-11") }.isInstanceOf(FoundingStepRefused::class.java).hasMessageContaining("already on record")
    }

    @Test
    fun `PM-GOV-012 only the manager or the board records a step`() {
        assertThatThrownBy { filings.record(entrance, RecordFoundingStep(FoundingStep.REGISTER_FILED, LocalDate.parse("2026-11-10"), document), owner) }
            .isInstanceOf(FoundingStepForbidden::class.java)
    }

    @Test
    fun `PM-GOV-012 the recorded steps and the next step's due date are read back`() {
        record(FoundingStep.REGISTER_FILED, "2026-11-10")
        assertThat(filings.of(entrance, manager).nextStep).isEqualTo(FoundingStep.CERTIFICATE_RECEIVED)
        assertThat(filings.of(entrance, manager).nextDueOn).isNull()

        record(FoundingStep.CERTIFICATE_RECEIVED, "2026-11-12")
        val read = filings.of(entrance, manager)
        assertThat(read.steps).containsExactlyElementsOf(records)
        assertThat(read.nextStep).isEqualTo(FoundingStep.BULSTAT_APPLIED)
        assertThat(read.nextDueOn).isEqualTo(stored.last().dueOn)
        assertThat(read.nextDueBasis).isEqualTo(stored.last().basis)

        record(FoundingStep.BULSTAT_APPLIED, "2026-11-18")
        assertThat(filings.of(entrance, manager).steps.map { it.step }).containsExactly(*FoundingStep.entries.toTypedArray())
        assertThat(filings.of(entrance, manager).nextStep).isNull()
    }

    @Test
    fun `PM-GOV-012 the due date comes from the law module`() {
        val term = constantInForce(FOUNDING_FILING_TERM_DAYS, association.agreedOn.toString())!!
        val read = filings.of(entrance, manager)
        assertThat(read.nextStep).isEqualTo(FoundingStep.REGISTER_FILED)
        assertThat(read.nextDueOn).isEqualTo(
            LocalDate.parse(statutoryDeadline(association.agreedOn.toString(), term.value.toInt(), association.agreedOn.toString())),
        )
        assertThat(read.nextDueBasis).contains(term.code, "unconfirmed")
        assertThat(stored).isEmpty()                                                          // a read raises nothing
    }

    @Test
    fun `PM-GOV-012 another entrance cannot read them`() {
        record(FoundingStep.REGISTER_FILED, "2026-11-10")
        assertThatThrownBy { filings.of(UUID.randomUUID(), manager) }.isInstanceOf(FoundingStepForbidden::class.java)
        assertThatThrownBy { filings.of(entrance, owner) }.isInstanceOf(FoundingStepForbidden::class.java)
    }
}
