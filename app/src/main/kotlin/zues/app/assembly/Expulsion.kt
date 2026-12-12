package zues.app.assembly

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.evidence.Documents
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.kernel.KeyDecision
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/** The acts that execute a passed expulsion (чл. 38 ал. 3 ЗУЕС), in their order: the written warning, then the court filing. */
enum class ExpulsionStepKind { WARNING, FILING }

/** The item type of an expulsion (Rule: PM-VOTE-006) — the one whose decision is executed by these acts. */
internal const val EXPULSION_ITEM = "EXPULSION"

/**
 * One act executing a passed expulsion [decisionId] (the sitting's decision): a WARNING under чл. 45 ал. 2 ЗС given on
 * [actedOn] to [warnedPartyId] — the person the decision names — evidenced by the stored [documentId] whose content is
 * [documentHash]; or a FILING with the [court] on [actedOn] under [caseReference], attaching the warning [warningId].
 * Never edited. [basis] says how it was admitted, [basisHash] its SHA-256.
 */
@Table("expulsion_step")
data class ExpulsionStep(
    @Id val id: UUID,
    val entranceId: UUID,
    val decisionId: UUID,
    val kind: ExpulsionStepKind,
    val actedOn: LocalDate,
    val warnedPartyId: UUID?,
    val documentId: UUID?,
    val documentHash: String?,
    val court: String?,
    val caseReference: String?,
    val warningId: UUID?,
    val basis: String,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val enteredBy: UUID,
    val loginIssuer: String,
    val loginSubject: String,
    val recordedAt: Instant,
    val requestKeyId: UUID,
)

interface ExpulsionStepRepository : ListCrudRepository<ExpulsionStep, UUID> {
    fun findByDecisionId(decisionId: UUID): List<ExpulsionStep>
    fun findByRequestKeyId(requestKeyId: UUID): ExpulsionStep?
}

/**
 * Why a [kind] act on [on] may not be recorded against a decision of [itemType] taken on [decidedOn], with [earlier] acts
 * on record — none when it may. Only a passed EXPULSION decision is executed so ([itemType] is none for one not passed);
 * each act once, none before the decision; a filing only once the written warning is on record, on or after its day — so
 * the warning is there to attach. No waiting period between the two: no rule states one.
 */
// Rule: PM-DEBT-005
// Rule: PM-VOTE-006
fun expulsionStepRefused(itemType: String?, kind: ExpulsionStepKind, on: LocalDate, decidedOn: LocalDate, earlier: List<ExpulsionStep>): String? {
    if (itemType != EXPULSION_ITEM) return "only a passed EXPULSION decision is executed by a written warning and a court filing (PM-DEBT-005)"
    if (on < decidedOn) return "the ${kind.name} comes after the decision, taken on $decidedOn (PM-DEBT-005)"
    if (earlier.any { it.kind == kind }) return "the ${kind.name} of this expulsion is on record: it is recorded once (PM-DEBT-005)"
    if (kind == ExpulsionStepKind.FILING) {
        val warning = earlier.firstOrNull { it.kind == ExpulsionStepKind.WARNING }
            ?: return "no written warning under чл. 45 ал. 2 ЗС is on record: the court filing comes after it, with it attached (PM-DEBT-005)"
        if (on < warning.actedOn) return "the court filing comes on or after the written warning, given on ${warning.actedOn} (PM-DEBT-005)"
    }
    return null
}

/** The written warning, as recorded: the day it was given, to whom, and the stored document. */
data class RecordExpulsionWarning(val givenOn: LocalDate, val documentId: UUID?)

/** The court filing, as recorded: the day it was filed, the court and the case reference. */
data class RecordExpulsionFiling(val filedOn: LocalDate, val court: String?, val caseReference: String?)

data class ExpulsionWarningView(val id: UUID, val givenOn: LocalDate, val warnedPartyId: UUID, val documentId: UUID, val documentHash: String, val basisHash: String)

/** A filing as read, with the written warning it attaches. */
data class ExpulsionFilingView(val id: UUID, val filedOn: LocalDate, val court: String, val caseReference: String, val warning: ExpulsionWarningView, val basisHash: String)

/** Where an expulsion's execution stands: the decision, the person it names, its warning and its filing, if recorded. */
data class ExpulsionView(val decisionId: UUID, val respondentPartyId: UUID, val warning: ExpulsionWarningView?, val filing: ExpulsionFilingView?)

/** An act refused for its decision or its order — a 409 naming PM-DEBT-005. */
class ExpulsionOutOfOrder(message: String) : IllegalStateException(message)

/** A warning naming no stored document of the entrance, a filing naming no court or case reference — a 400. */
class ExpulsionStepIncomplete(message: String) : IllegalArgumentException(message)

private fun ExpulsionStep.warningView() =
    ExpulsionWarningView(id, actedOn, checkNotNull(warnedPartyId), checkNotNull(documentId), checkNotNull(documentHash), basisHash)

/**
 * The expulsion workflow (Rule: PM-DEBT-005): on a passed EXPULSION decision — tallied with the respondent's ideal parts
 * out of both sides (PM-VOTE-006) — the written warning, then the court filing with the warning attached. Recorded by
 * whoever runs the decision's assembly, as its execution tasks' court acts are (RECORD_VOTE), under an `Idempotency-Key`
 * (PM-SYS-014); read by anyone who reads the entrance's assemblies.
 */
@Service
class Expulsions(
    private val acting: Acting,
    private val acts: AssemblyActs,
    private val reads: AssemblyReads,
    private val assemblies: AssemblyRepository,
    private val decisions: DecisionRepository,
    private val merged: MergedDecisionRepository,
    private val paper: PaperDecisionRepository,
    private val agenda: AgendaItemRepository,
    private val gaDecisions: GaDecisions,
    private val steps: ExpulsionStepRepository,
    private val documents: Documents,
    private val aggregates: JdbcAggregateTemplate,
    private val keys: VoteRequestKeys,
    private val clock: Clock,
) {
    // Rule: PM-DEBT-005
    // Rule: PM-SEC-001
    // Rule: PM-SYS-014
    @Transactional
    fun warn(who: Asking, entranceId: UUID, decisionId: UUID, key: String, request: RecordExpulsionWarning): ExpulsionWarningView {
        acting.actor(who, Action.RECORD_VOTE, entranceId)   // the policy before the request is judged
        val documentId = request.documentId ?: throw ExpulsionStepIncomplete("the written warning is evidenced by a stored document: name it (PM-DEBT-005)")
        return record(who, entranceId, decisionId, key, ExpulsionStepKind.WARNING, request.givenOn, documentId, null, null) { taken, respondent, _ ->
            val document = documents.find(entranceId, documentId) ?: throw ExpulsionStepIncomplete("no document $documentId is stored for this entrance (PM-DEBT-005)")
            val basis = "PM-DEBT-005: written warning under чл. 45 ал. 2 ЗС on ${request.givenOn} to $respondent, executing the expulsion ${taken.id} " +
                "(${taken.majorityRuleId}, ${taken.outcome}); document $documentId sha256 ${document.contentHash}"
            Triple(basis, document.contentHash, null)
        }.warningView()
    }

    // Rule: PM-DEBT-005
    // Rule: PM-SEC-001
    // Rule: PM-SYS-014
    @Transactional
    fun file(who: Asking, entranceId: UUID, decisionId: UUID, key: String, request: RecordExpulsionFiling): ExpulsionFilingView {
        acting.actor(who, Action.RECORD_VOTE, entranceId)   // the policy before the request is judged
        val court = request.court?.trim()?.takeIf { it.isNotEmpty() } ?: throw ExpulsionStepIncomplete("name the court (PM-DEBT-005)")
        val case = request.caseReference?.trim()?.takeIf { it.isNotEmpty() } ?: throw ExpulsionStepIncomplete("name the case reference (PM-DEBT-005)")
        val filing = record(who, entranceId, decisionId, key, ExpulsionStepKind.FILING, request.filedOn, null, court, case) { taken, _, warning ->
            val w = checkNotNull(warning)
            val basis = "PM-DEBT-005: court filing on ${request.filedOn} with $court, case $case, executing the expulsion ${taken.id}; " +
                "attached: the written warning ${w.id} of ${w.actedOn}, document ${w.documentId} sha256 ${w.documentHash}"
            Triple(basis, null, w)
        }
        return filingView(filing, steps.findById(checkNotNull(filing.warningId)).orElseThrow())
    }

    /** The expulsion's warning and filing as recorded — the filing with the warning it attaches. */
    // Rule: PM-DEBT-005
    // Rule: PM-SEC-001
    @Transactional(readOnly = true)
    fun of(who: Asking, entranceId: UUID, decisionId: UUID): ExpulsionView {
        reads.require(entranceId, who)
        val taken = taken(entranceId, decisionId)
        val respondent = agenda.findById(taken.agendaItemId).orElseThrow().respondentPartyId
            ?: throw NoSuchElementException("decision $decisionId is not an expulsion")
        val recorded = steps.findByDecisionId(taken.id)
        val warning = recorded.firstOrNull { it.kind == ExpulsionStepKind.WARNING }
        val filing = recorded.firstOrNull { it.kind == ExpulsionStepKind.FILING }
        return ExpulsionView(taken.id, respondent, warning?.warningView(), filing?.let { filingView(it, checkNotNull(warning)) })
    }

    private fun filingView(f: ExpulsionStep, warning: ExpulsionStep) =
        ExpulsionFilingView(f.id, f.actedOn, checkNotNull(f.court), checkNotNull(f.caseReference), warning.warningView(), f.basisHash)

    /** The sitting's decision [decisionId] names — itself, or the one its absentee merge supersedes — in the entrance. */
    private fun taken(entranceId: UUID, decisionId: UUID): Decision =
        decisions.findById(merged.findById(decisionId).orElse(null)?.supersedes ?: decisionId).orElse(null)?.takeIf { it.entranceId == entranceId }
            ?: if (paper.findById(decisionId).filter { it.entranceId == entranceId }.isPresent) throw ExpulsionOutOfOrder("a paper decision names no expulsion (PM-DEBT-005)")
            else throw NoSuchElementException("no decision $decisionId in entrance $entranceId")

    /**
     * Records a [kind] act on [on]: the policy first, then the decision and whoever runs its assembly, the key, the order
     * ([expulsionStepRefused]) and no day after today; [admit] gives the basis, the warning's document hash and, for a
     * filing, the warning it attaches.
     */
    private fun record(
        who: Asking, entranceId: UUID, decisionId: UUID, key: String, kind: ExpulsionStepKind, on: LocalDate, documentId: UUID?, court: String?, case: String?,
        admit: (Decision, UUID, ExpulsionStep?) -> Triple<String, String?, ExpulsionStep?>,
    ): ExpulsionStep {
        acting.actor(who, Action.RECORD_VOTE, entranceId)   // the policy first: a stranger learns nothing of the decision
        val taken = taken(entranceId, decisionId)
        val by = acts.runBy(who, entranceId, taken.assemblyId, Action.RECORD_VOTE)
        val idempotencyKey = VoteRequestKeys.keyOf(key)
        assemblies.lock(taken.assemblyId, entranceId) ?: throw NoSuchElementException("no assembly ${taken.assemblyId} in entrance $entranceId")
        val hash = VoteRequestKeys.hash(taken.id, by.party, kind, on, documentId, court, case)
        when (val decided = keys.decide(entranceId, idempotencyKey, VoteRequestKeys.RECORD_EXPULSION_STEP, hash)) {
            is KeyDecision.Replay -> return checkNotNull(steps.findByRequestKeyId(UUID.fromString(decided.resultId))) { "the key's act is kept" }
            KeyDecision.Reused -> throw IdempotencyKeyReused("Idempotency-Key $key was used for another request (PM-SYS-014)")
            KeyDecision.Apply -> Unit
        }
        val earlier = steps.findByDecisionId(taken.id)
        expulsionStepRefused(gaDecisions.itemType(entranceId, taken.id.toString()), kind, on, LocalDate.parse(toSofiaDate(taken.decidedAt)), earlier)
            ?.let { throw ExpulsionOutOfOrder(it) }
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        if (on > today) throw ExpulsionOutOfOrder("an act is recorded once it happened: $on is after today, $today (PM-DEBT-005)")
        val respondent = checkNotNull(agenda.findById(taken.agendaItemId).orElseThrow().respondentPartyId) { "an expulsion names the person it concerns (PM-VOTE-006)" }
        val (basis, documentHash, warning) = admit(taken, respondent, earlier.firstOrNull { it.kind == ExpulsionStepKind.WARNING })
        val due = dueWithBasis(on.toString(), basis)   // the basis hash and the catalogue and engine versions, as an execution task keeps them
        val made = keys.keep(entranceId, idempotencyKey, VoteRequestKeys.RECORD_EXPULSION_STEP, hash)
        return aggregates.insert(
            ExpulsionStep(
                UUID.randomUUID(), entranceId, taken.id, kind, on,
                respondent.takeIf { kind == ExpulsionStepKind.WARNING }, documentId, documentHash, court, case, warning?.id,
                due.basis, due.basisHash, due.lawVersion, due.engineVersion, by.party, by.loginIssuer, by.loginSubject,
                clock.instant().truncatedTo(ChronoUnit.MICROS), made,
            ),
        )
    }
}
