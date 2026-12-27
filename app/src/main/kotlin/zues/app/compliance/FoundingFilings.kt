package zues.app.compliance

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.Repository
import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.evidence.Documents
import zues.app.identity_org.AssociationReading
import zues.app.identity_org.WhoAsks
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/** The three evidenced steps of an association's filing, in the order they happen (Rule: PM-GOV-012). */
enum class FoundingStep { REGISTER_FILED, CERTIFICATE_RECEIVED, BULSTAT_APPLIED }

/** A step on record with the document in evidence, who recorded it and when; insert-only (PM-SEC-004). */
@Table("founding_filing")
data class FoundingFiling(
    @Id val id: UUID,
    val entranceId: UUID,
    val step: FoundingStep,
    val happenedOn: LocalDate,
    val documentId: UUID,
    val recordedBy: UUID,
    val recordedAt: Instant,
    val basis: String,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
)

interface FoundingFilingRepository : Repository<FoundingFiling, UUID> {
    fun findByEntranceId(entranceId: UUID): List<FoundingFiling>
}

/** What the chair records: the step, the day it happened and a document already stored for the entrance. */
data class RecordFoundingStep(val step: FoundingStep? = null, val happenedOn: LocalDate? = null, val documentId: UUID? = null)

/**
 * The steps on record, in the order they happen, and the one that comes next: null once all three are recorded or where
 * no association is founded. [nextDueOn] and [nextDueBasis] are null where the next step has no term of its own (the
 * certificate is the authority's to issue) or no task is owed (BULSTAT already registered, or no term in force).
 */
data class FoundingFilingsOnDay(val steps: List<FoundingFiling>, val nextStep: FoundingStep?, val nextDueOn: LocalDate?, val nextDueBasis: String?)

/** Recording the step was refused, and why → 400. */
class FoundingStepRefused(message: String) : RuntimeException(message)

/** The caller may not record or read it → 403 naming the rule. */
class FoundingStepForbidden(
    val ruleId: String,
    message: String = "the founding's filing is recorded by the entrance's manager or board (PM-GOV-012)",
) : RuntimeException(message)

/**
 * The evidence of an association's filing after its founding meeting (Rule: PM-GOV-012). Each step is recorded once, in
 * order, with a document stored for the entrance. The filing for entry in the register meets the first task; receiving the
 * certificate raises the BULSTAT task, counted from that day; the BULSTAT application meets it.
 */
@Service
class FoundingFilings(
    private val records: FoundingFilingRepository,
    private val tasks: StatutoryTaskRepository,
    private val met: StatutoryTaskMetRepository,
    private val associations: AssociationReading,
    private val documents: Documents,
    private val policy: Policy,
    private val aggregates: JdbcAggregateTemplate,
    private val clock: Clock,
) {

    // Rule: PM-GOV-012
    @Transactional
    fun record(entranceId: UUID, request: RecordFoundingStep, who: Asking): FoundingFiling {
        val at = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val today = LocalDate.parse(toSofiaDate(at))                                         // the legal today (PM-SYS-004)
        val decision = policy.decide(who, Action.FILE_FOUNDING_EVIDENCE, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed) throw FoundingStepForbidden(decision.ruleId)
        val association = associations.foundedBy(entranceId, today) ?: refuse("no founding meeting of an association is on record for this entrance")
        val step = request.step ?: refuse("the step is required")
        val on = request.happenedOn ?: refuse("the day it happened is required")
        val documentId = request.documentId ?: refuse("the step is recorded with the document in evidence")
        if (documents.find(entranceId, documentId) == null) refuse("no document $documentId is stored for this entrance")
        val done = records.findByEntranceId(entranceId).associateBy { it.step }
        if (step in done) refuse("$step is already on record")
        val earliest = when (step) {
            FoundingStep.REGISTER_FILED -> association.agreedOn
            else -> done[FoundingStep.entries[step.ordinal - 1]]?.happenedOn ?: refuse("${FoundingStep.entries[step.ordinal - 1]} is recorded first")
        }
        if (on.isAfter(today) || on.isBefore(earliest)) refuse("$on is outside $earliest to today, $today")
        val filer = requireNotNull(who.party) { "a role is held by a party" }
        val basis = "$step of the association ${association.agreementId} on $on, recorded by party $filer as ${decision.role} " +
            "(matrix v${decision.matrixVersion}); evidence document $documentId; recorded on $today"
        val record = aggregates.insert(
            FoundingFiling(UUID.randomUUID(), entranceId, step, on, documentId, filer, at, basis, ComplianceSweep.sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION),
        )
        when (step) {
            // The sweep may not have run since the meeting was recorded: the task it would have raised is raised here.
            FoundingStep.REGISTER_FILED -> meet(entranceId, ComplianceSweep.registerFilingTask(entranceId, association, today, at), record)
            FoundingStep.CERTIFICATE_RECEIVED -> ComplianceSweep.bulstatTask(entranceId, association.agreementId, on, today, at)?.let { raise(entranceId, it) }
            FoundingStep.BULSTAT_APPLIED -> meet(
                entranceId,
                ComplianceSweep.bulstatTask(entranceId, association.agreementId, done.getValue(FoundingStep.CERTIFICATE_RECEIVED).happenedOn, today, at),
                record,
            )
        }
        return record
    }

    /**
     * What is on record on today's Sofia day, for whoever reads the entrance's compliance calendar. The next due day is
     * the raised task's as stored, so it never differs from the calendar; before one is raised it is computed as the
     * sweep computes it, from the term in `law` in force on the day it counts from (PM-SYS-002).
     */
    // Rule: PM-GOV-012
    fun of(entranceId: UUID, who: Asking): FoundingFilingsOnDay {
        val at = clock.instant()
        val today = LocalDate.parse(toSofiaDate(at))                                         // the legal today (PM-SYS-004)
        val decision = policy.decide(who, Action.READ_OBLIGATIONS, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed) throw FoundingStepForbidden(decision.ruleId, "the founding's filing is read with the entrance's compliance calendar (PM-GOV-012)")
        val steps = records.findByEntranceId(entranceId).sortedBy { it.step }
        val association = associations.foundedBy(entranceId, today)
        val next = FoundingStep.entries.firstOrNull { step -> steps.none { it.step == step } }
        if (association == null || next == null) return FoundingFilingsOnDay(steps, null, null, null)
        val computed = when (next) {
            FoundingStep.REGISTER_FILED -> ComplianceSweep.registerFilingTask(entranceId, association, today, at)
            FoundingStep.CERTIFICATE_RECEIVED -> null
            FoundingStep.BULSTAT_APPLIED ->
                ComplianceSweep.bulstatTask(entranceId, association.agreementId, steps.single { it.step == FoundingStep.CERTIFICATE_RECEIVED }.happenedOn, today, at)
        }
        val raised = computed?.let { c -> tasks.findByEntranceIdAndRuleId(entranceId, c.ruleId).firstOrNull { it.subject == c.subject } }
        // As the sweep: an association already registered with BULSTAT is raised no new task.
        val due = raised ?: computed?.takeIf { association.bulstatRegisteredOn == null }
        return FoundingFilingsOnDay(steps, next, due?.dueOn, due?.basis)
    }

    /** The entrance's task of [task]'s subject as it stands on record, [task] itself where it has none. */
    private fun raise(entranceId: UUID, task: StatutoryTask): StatutoryTask =
        tasks.findByEntranceIdAndRuleId(entranceId, task.ruleId).firstOrNull { it.subject == task.subject } ?: aggregates.insert(task)

    // Rule: PM-GOV-012
    private fun meet(entranceId: UUID, task: StatutoryTask?, record: FoundingFiling) {
        val open = raise(entranceId, task ?: return)
        if (met.findAllById(listOf(open.id)).isNotEmpty()) return
        aggregates.insert(StatutoryTaskMet(open.id, record.happenedOn, "${record.basis} (record ${record.id})", record.recordedAt))
    }

    private fun refuse(why: String): Nothing = throw FoundingStepRefused("$why (PM-GOV-012)")
}

@RestController
class FoundingFilingController(private val filings: FoundingFilings, private val who: WhoAsks) {
    /** The recorded steps and the next one's due day; 403 to anyone but the manager, the board and the controller. */
    // Rule: PM-GOV-012
    @GetMapping("/api/compliance/entrances/{entranceId}/founding-filings")
    fun read(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): FoundingFilingsOnDay = filings.of(entranceId, who.of(signedIn))

    /** Records a step of the association's filing with its evidence; 403 to anyone but the manager or the board, 400 for an incomplete or out-of-order one. */
    // Rule: PM-GOV-012
    @PostMapping("/api/compliance/entrances/{entranceId}/founding-filings")
    @ResponseStatus(HttpStatus.CREATED)
    fun record(@PathVariable entranceId: UUID, @RequestBody request: RecordFoundingStep, signedIn: JwtAuthenticationToken?): FoundingFiling =
        filings.record(entranceId, request, who.of(signedIn))

    @ExceptionHandler(FoundingStepForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: FoundingStepForbidden): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId)

    @ExceptionHandler(FoundingStepRefused::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onRefused(e: FoundingStepRefused): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to "PM-GOV-012")
}
