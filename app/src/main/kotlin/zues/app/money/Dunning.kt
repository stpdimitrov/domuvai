package zues.app.money

import org.springframework.data.annotation.Id
import org.springframework.data.annotation.ReadOnlyProperty
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.assembly.GaDecisions
import zues.app.evidence.Documents
import zues.app.registry.Units
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** The stages of dunning, in the order the rule names them (Rule: PM-DEBT-009). */
enum class DunningStage { REMINDER, FORMAL_NOTICE, DECISION, ART_410 }

/** A recorded dunning step (Rule: PM-DEBT-009) — immutable; `recordedAt` is the database's timestamp. */
@Table("dunning_step")
data class DunningStepRow(
    @Id val id: UUID,
    val entranceId: UUID,
    val unitId: UUID,
    val step: String,
    val stepDate: LocalDate,
    val decisionId: String?,
    val documentId: UUID?,
    val basis: JsonbValue,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val idempotencyKey: String,
    val recordedBy: UUID?,
    @ReadOnlyProperty val recordedAt: Instant? = null,
)

interface DunningStepRepository : ListCrudRepository<DunningStepRow, UUID> {
    fun findByEntranceIdAndIdempotencyKey(entranceId: UUID, idempotencyKey: String): DunningStepRow?
    fun findByUnitId(unitId: UUID): List<DunningStepRow>
    fun findByEntranceId(entranceId: UUID): List<DunningStepRow>
}

/** A step to record: the unit, the stage, the day it was done, and its evidence — the decision for DECISION, a stored document otherwise. */
data class RecordDunningStepRequest(val unitId: UUID, val step: DunningStage, val stepDate: String, val decisionId: String? = null, val documentId: UUID? = null)

/** One step of a unit's escalation history (Rule: PM-DEBT-009): what, on which day, on what evidence, recorded when and by whom. */
data class DunningStepView(
    val stepId: UUID, val unitId: UUID, val step: DunningStage, val stepDate: String,
    val decisionId: String?, val documentId: UUID?, val recordedBy: UUID?, val recordedAt: Instant?,
) {
    companion object {
        fun of(r: DunningStepRow) = DunningStepView(
            r.id, r.unitId, DunningStage.valueOf(r.step), r.stepDate.toString(), r.decisionId, r.documentId, r.recordedBy, r.recordedAt,
        )
    }
}

/** A step out of order, or for a unit that owes nothing on its day — a 409. */
class DunningOutOfOrder(message: String) : RuntimeException(message)

/**
 * The escalation of a unit's debt (Rule: PM-DEBT-009). An escalation chases one run of debt: it starts after the last day
 * the unit owed nothing (by value date) and ends when it next owes nothing — a debt paid off ends its dunning, and a new
 * debt is reminded again from the start.
 */
object Escalation {
    /** The last day by [on] at whose end the unit owed nothing — null when it has owed since its first posting. */
    fun clearedOn(receivables: List<PostingRow>, on: LocalDate): LocalDate? {
        var owed = 0L
        var cleared: LocalDate? = null
        receivables.filter { !it.valueDate.isAfter(on) }.groupBy { it.valueDate }.toSortedMap().forEach { (day, ps) ->
            owed += ps.sumOf { it.amountMinor }
            if (owed <= 0) cleared = day
        }
        return cleared
    }

    /** What the unit owed at the end of [on]. */
    fun owedOn(receivables: List<PostingRow>, on: LocalDate): Long = receivables.filter { !it.valueDate.isAfter(on) }.sumOf { it.amountMinor }

    /** The steps of the escalation running on [on], in order — those dated after the unit last owed nothing. */
    fun current(steps: List<DunningStepRow>, receivables: List<PostingRow>, on: LocalDate): List<DunningStepRow> {
        val cleared = clearedOn(receivables, on)
        return steps.filter { !it.stepDate.isAfter(on) && (cleared == null || it.stepDate.isAfter(cleared)) }
            .sortedWith(compareBy<DunningStepRow> { it.stepDate }.thenBy { DunningStage.valueOf(it.step).ordinal })
    }
}

/**
 * Records dunning steps (Rule: PM-DEBT-009): reminder → formal notice → decision → чл. 410, each evidenced and dated. A
 * step is refused unless the unit owes on its day and the step before it is on record in the same escalation, on or
 * before that day; a stage may be repeated (a second reminder) but never skipped. A DECISION cites a passed GA decision
 * of the entrance; every other step a document the evidence module stores for the entrance. No waiting period between
 * steps: the rule names none.
 */
@Service
class DunningService(
    private val steps: DunningStepRepository,
    private val postings: PostingRepository,
    private val units: Units,
    private val decisions: GaDecisions,
    private val documents: Documents,
    private val aggregates: JdbcAggregateTemplate,
    private val jdbc: JdbcTemplate,
    private val clock: Clock,
) {
    // Rule: PM-DEBT-009
    @Transactional
    fun record(entranceId: UUID, idempotencyKey: String, request: RecordDunningStepRequest, recordedBy: UUID?): DunningStepView {
        require(idempotencyKey.isNotBlank()) { "an Idempotency-Key is required" }
        // The unit's payments take the same lock: a step is judged on the debt as it stands.
        jdbc.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?, 0))", Int::class.java, request.unitId.toString())

        steps.findByEntranceIdAndIdempotencyKey(entranceId, idempotencyKey)?.let { prior ->
            if (prior.unitId != request.unitId || prior.step != request.step.name || prior.stepDate.toString() != request.stepDate ||
                prior.decisionId != request.decisionId || prior.documentId != request.documentId
            ) throw IdempotencyKeyReused("Idempotency-Key $idempotencyKey was used for a different dunning step")
            return DunningStepView.of(prior)
        }

        val day = LocalDate.parse(request.stepDate)
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        require(!day.isAfter(today)) { "a dunning step cannot be dated after today ($today)" }
        if (units.forEntrance(entranceId, day).none { it.unitId == request.unitId }) {
            throw NoSuchElementException("unit ${request.unitId} is not in entrance $entranceId")
        }
        evidenced(entranceId, request)

        val receivables = postings.findByUnitIdAndAccount(request.unitId, Ledger.RECEIVABLE)
        val owed = Escalation.owedOn(receivables, day)
        if (owed <= 0) throw DunningOutOfOrder("unit ${request.unitId} owes nothing on $day: there is no debt to chase (PM-DEBT-009)")
        val running = Escalation.current(steps.findByUnitId(request.unitId).filter { it.entranceId == entranceId }, receivables, day)
        val before = if (request.step.ordinal == 0) null else DunningStage.entries[request.step.ordinal - 1]
        val prior = before?.let { stage ->
            running.firstOrNull { it.step == stage.name }
                ?: throw DunningOutOfOrder("no ${stage.name} is on record for unit ${request.unitId}'s debt by $day: ${request.step.name} cannot come first (PM-DEBT-009)")
        }

        val basis = BasisJson.canonical(
            sortedMapOf(
                "rule" to "PM-DEBT-009",
                "step" to request.step.name,
                "stepDate" to day.toString(),
                "decisionId" to request.decisionId,
                "documentId" to request.documentId?.toString(),
                "priorStep" to prior?.id?.toString(),
                "owedMinor" to owed,
                "escalationSince" to Escalation.clearedOn(receivables, day)?.toString(),
            ),
        )
        val row = DunningStepRow(
            UUID.randomUUID(), entranceId, request.unitId, request.step.name, day, request.decisionId, request.documentId,
            JsonbValue(basis), BasisJson.hash(basis), CATALOGUE_VERSION, ENGINE_VERSION, idempotencyKey, recordedBy,
        )
        aggregates.insert(row)
        return DunningStepView.of(steps.findById(row.id).orElse(row))   // with the database's timestamp
    }

    /** A unit's complete escalation history, every escalation it has had, in order (Rule: PM-DEBT-009). */
    // Rule: PM-DEBT-009
    @Transactional(readOnly = true)
    fun history(entranceId: UUID, unitId: UUID): List<DunningStepView> =
        steps.findByUnitId(unitId).filter { it.entranceId == entranceId }
            .sortedWith(compareBy<DunningStepRow> { it.stepDate }.thenBy { DunningStage.valueOf(it.step).ordinal }.thenBy { it.recordedAt })
            .map(DunningStepView::of)

    // Rule: PM-DEBT-009 — each step evidenced: the decision for DECISION, a stored document of the entrance otherwise.
    private fun evidenced(entranceId: UUID, request: RecordDunningStepRequest) {
        if (request.step == DunningStage.DECISION) {
            val decisionId = requireNotNull(request.decisionId?.takeIf { it.isNotBlank() }) { "a DECISION step cites the GA decision (PM-DEBT-009)" }
            require(decisions.passed(entranceId, decisionId)) { "no passed GA decision of this entrance is $decisionId (PM-DEBT-009)" }
        } else {
            require(request.decisionId == null) { "only a DECISION step cites a decision" }
        }
        request.documentId?.let { require(documents.find(entranceId, it) != null) { "no document $it is stored for this entrance (PM-DEBT-009)" } }
        require(request.step == DunningStage.DECISION || request.documentId != null) {
            "a ${request.step.name} is evidenced by a stored document: documentId is required (PM-DEBT-009)"
        }
    }
}
