package zues.app.assembly

import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.WhoAsks
import zues.app.policy.Action
import zues.app.policy.Asking
import java.math.BigDecimal
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** An item's decision: the majority applied, the tally on ideal parts, the result line, and the status. */
data class DecisionView(
    val id: UUID,
    val agendaItemId: UUID,
    val sessionNo: Int,
    val majorityRuleId: String,
    val denominator: String,
    val comparison: String,
    val thresholdPct: String,
    val represented: String,
    val tallyFor: String,
    val tallyAgainst: String,
    val tallyAbstain: String,
    val result: String,
    val outcome: String,
    /** PROVISIONAL or FINAL on today's legal date (PM-VOTE-013, PM-GA-023) — derived, the stored decision is never edited. */
    val status: String,
    /** The last day an absent owner may vote (PM-VOTE-013). */
    val absenteeCloses: String,
    /** The day the protocol was posted (чл. 16 ал. 7), and the last day to seek annulment — none until it is entered (PM-GA-023). */
    val protocolPostedOn: String?,
    val annulmentCloses: String?,
    /** The day the decision becomes FINAL — none until the protocol's posting is entered. */
    val finalOn: String?,
    val basisHash: String,
    val decidedAt: Instant,
    val closedBy: UUID,
    /** Once an eligible item's absentee ballots are merged (PM-VOTE-013): the provisional decision this one supersedes — the
     *  tally, represented share, result, outcome and basis hash above are then the merged decision's. None before. */
    val supersedes: UUID? = null,
    /** When, and by whom, the absentee ballots were merged — none before. */
    val mergedAt: Instant? = null,
    val mergedBy: UUID? = null,
    /** The fund spending mark entered as the item was closed (PM-FUND-006): its purpose and, if one was voted, its ceiling. */
    val spending: SpendingMark? = null,
    /** The remission mark entered as the item was closed (PM-DEBT-010): the units whose debt it remits, a ceiling each only where voted. */
    val remission: RemissionMark? = null,
    /** The standing authorisation entered as the item was closed (PM-VOTE-009): its cap and, where one was set, its last valid day. */
    val standingAuthorisation: StandingAuthorisation? = null,
    /** The body that took it, its assembly's: GENERAL_ASSEMBLY or ASSOCIATION (PM-GOV-014). */
    val decidingBody: String,
    /** The sitting decided to hold absentee voting on the item, as its minutes record (PM-GA-017): only then are ballots entered and merged. */
    val absenteeHeld: Boolean = false,
)

/**
 * Closing an item: the calendar date the decision states as its term, if it states one (PM-GA-025), and the fund
 * spending mark it carries, if it spends fund money (PM-FUND-006), and the remission mark, if it remits units' debt
 * (PM-DEBT-010), and the standing authorisation, if it authorises the board's urgent spending (PM-VOTE-009). No body states none of them.
 * [absenteeHeld]: the assembly decided at the sitting to hold absentee voting on this item, tagged for it, and the minutes
 * record it (PM-GA-017) — without it no absent owner's ballot is entered on the item.
 */
data class CloseItem(
    val statedTerm: LocalDate? = null,
    val spending: SpendingMark? = null,
    val remission: RemissionMark? = null,
    val standingAuthorisation: StandingAuthorisation? = null,
    val absenteeHeld: Boolean? = null,
)

/**
 * The day an assembly's protocol was posted (PM-GA-023), and the place its notice was posted at (PM-GA-020): a new
 * posting is refused without it. Optional in the schema only so a client that does not send it yet still compiles.
 */
data class PostProtocol(val postedOn: LocalDate, val place: String? = null)

/** A protocol's posting as entered: its day, its place (none on one entered before the place was asked), and the last day to seek annulment. */
data class ProtocolPostingView(val id: UUID, val postedOn: LocalDate, val place: String?, val annulmentCloses: String)

/** An item is closed by whoever runs the assembly — closing ends the vote record, so it is that record's line (RECORD_VOTE). */
@Service
class DecisionActs(
    private val acts: AssemblyActs,
    private val decisions: DecisionService,
    private val reads: AssemblyReads,
    private val agenda: AgendaItemRepository,
    private val assemblies: AssemblyRepository,
    private val stored: DecisionRepository,
    private val postings: ProtocolPostingRepository,
    private val merged: MergedDecisionRepository,
    private val remissionMarks: RemissionMarks,
    private val standingMarks: StandingAuthorisations,
    private val clock: Clock,
) {
    // Rule: PM-SEC-001
    // Rule: PM-SYS-014
    // Rule: PM-FUND-006
    // Rule: PM-DEBT-010
    // Rule: PM-VOTE-009
    // Rule: PM-GA-017
    @Transactional
    fun close(
        who: Asking, entranceId: UUID, assemblyId: UUID, itemId: UUID, key: String, statedTerm: LocalDate? = null, spending: SpendingMark? = null,
        remission: RemissionMark? = null, standing: StandingAuthorisation? = null, absenteeHeld: Boolean = false,
    ): Decision {
        val by = acts.runBy(who, entranceId, assemblyId, Action.RECORD_VOTE)
        return decisions.close(entranceId, assemblyId, itemId, key, by, statedTerm, spending, remission, standing, absenteeHeld)
    }

    /** The decision on [itemId], for anyone who reads the entrance's assemblies — asked before anything is read. None yet is a 404. */
    // Rule: PM-SEC-001
    // Rule: PM-SEC-002
    @Transactional(readOnly = true)
    fun read(who: Asking, entranceId: UUID, assemblyId: UUID, itemId: UUID): Decision {
        reads.require(entranceId, who)
        agenda.findById(itemId).filter { it.assemblyId == assemblyId && it.entranceId == entranceId }
            .orElseThrow { NoSuchElementException("no item $itemId on the agenda of assembly $assemblyId") }
        return stored.findByAgendaItemId(itemId) ?: throw NoSuchElementException("item $itemId is not closed: it has no decision yet")
    }

    /**
     * [decision] as it stands today: superseded by its merged decision once the absentee ballots are merged, and FINAL —
     * on an item whose sitting held absentee voting (PM-GA-017) — only then (PM-VOTE-013); the day its protocol was posted, if that is entered.
     */
    // Rule: PM-VOTE-013
    // Rule: PM-GA-023
    // Rule: PM-GOV-014
    fun view(decision: Decision): DecisionView {
        val posted = postings.findByAssemblyId(decision.assemblyId)?.postedOn
        val eligible = decision.absenteeHeld   // only where the sitting held absentee voting do ballots await their merge (PM-GA-017)
        val merge = if (eligible) merged.findBySupersedes(decision.id) else null
        val standing = standing(toSofiaDate(decision.decidedAt), posted?.toString(), toSofiaDate(clock.instant()), eligible, merge?.let { toSofiaDate(it.mergedAt) })
        fun BigDecimal.plain() = stripTrailingZeros().toPlainString()
        val (represented, tally, basis) = merge?.let { Triple(it.represented, listOf(it.tallyFor, it.tallyAgainst, it.tallyAbstain), it.basis) }
            ?: Triple(decision.represented, listOf(decision.tallyFor, decision.tallyAgainst, decision.tallyAbstain), decision.basis)
        return DecisionView(
            merge?.id ?: decision.id, decision.agendaItemId, decision.sessionNo, decision.majorityRuleId, decision.denominator, decision.comparison,
            decision.thresholdPct.plain(), represented.plain(), tally[0].plain(), tally[1].plain(), tally[2].plain(), basis.lines().first().substringAfter(": "),
            merge?.outcome ?: decision.outcome, standing.status, standing.absenteeCloses, posted?.toString(), standing.annulmentCloses, standing.finalOn,
            merge?.basisHash ?: decision.basisHash, decision.decidedAt, decision.closedBy, merge?.let { decision.id }, merge?.mergedAt, merge?.mergedBy,
            markOf(decision.spendingPurpose, decision.spendingCeilingMinor), remissionMarks.ofDecision(decision.id),
            standingMarks.ofDecision(decision.id), assemblies.findById(decision.assemblyId).orElseThrow().decidingBody, decision.absenteeHeld,
        )
    }
}

/**
 * The decision on an item of the agenda (PM-VOTE-011, PM-VOTE-016): closing the item tallies its votes in effect and
 * stores the decision; after it no vote on the item is taken (PM-VOTE-014). Closed by whoever runs the assembly, signed
 * in, and anybody else is a 403 naming the rule (PM-SEC-001). Read by anyone holding a role in the entrance: the result,
 * never how each owner voted (the votes' own read, PM-SEC-002). An item is closed under an `Idempotency-Key`
 * (PM-SYS-014): the same request sent again — an answer lost — stores nothing more and is answered with the decision it
 * first made; the same key for another request is a 409.
 */
@RestController
@RequestMapping("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/decision")
class DecisionController(private val acts: DecisionActs, private val who: WhoAsks) {

    // Rule: PM-VOTE-002
    // Rule: PM-VOTE-011
    // Rule: PM-VOTE-012
    // Rule: PM-VOTE-014
    // Rule: PM-VOTE-016
    // Rule: PM-SEC-001
    // Rule: PM-SYS-014
    // Rule: PM-GA-025
    // Rule: PM-FUND-006
    // Rule: PM-DEBT-010
    // Rule: PM-VOTE-009
    // Rule: PM-GA-017
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun close(
        @PathVariable entranceId: UUID, @PathVariable assemblyId: UUID, @PathVariable itemId: UUID,
        @RequestHeader("Idempotency-Key") idempotencyKey: String, signedIn: JwtAuthenticationToken?,
        @RequestBody(required = false) request: CloseItem?,
    ): DecisionView = acts.view(acts.close(who.of(signedIn), entranceId, assemblyId, itemId, idempotencyKey, request?.statedTerm, request?.spending, request?.remission, request?.standingAuthorisation, request?.absenteeHeld ?: false))

    // Rule: PM-VOTE-011
    // Rule: PM-VOTE-013
    // Rule: PM-VOTE-016
    // Rule: PM-GA-023
    // Rule: PM-SEC-001
    // Rule: PM-SEC-002
    @GetMapping
    fun read(@PathVariable entranceId: UUID, @PathVariable assemblyId: UUID, @PathVariable itemId: UUID, signedIn: JwtAuthenticationToken?): DecisionView =
        acts.view(acts.read(who.of(signedIn), entranceId, assemblyId, itemId))

    @ExceptionHandler(ActRefused::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onRefused(e: ActRefused): Map<String, String> = mapOf("error" to (e.message ?: "not allowed"), "rule" to e.ruleId)

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** Absentee voting held on an item not tagged for it, or a ballot or merge where the sitting held none (PM-GA-017). */
    @ExceptionHandler(AbsenteeNotHeld::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onNotHeld(e: AbsenteeNotHeld): Map<String, String> = mapOf("error" to (e.message ?: "conflict"), "rule" to "PM-GA-017")

    /** Not open, not the sitting's day, already closed, a vote from an owner the sitting did not weigh. */
    @ExceptionHandler(IllegalStateException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: IllegalStateException): Map<String, String> = mapOf("error" to (e.message ?: "conflict"))
    /** A blank Idempotency-Key → 400 (PM-SYS-014), a standing authorisation lapsing before the sitting's day (PM-VOTE-009); no other bad argument is mapped here. */
    @ExceptionHandler(BlankIdempotencyKey::class, LapsedAuthorisation::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: RuntimeException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}

/**
 * The absent owners' ballots on an item tagged for them, merged into its tally after day 7 (PM-VOTE-013, PM-GA-017): a
 * decision of its own, superseding the provisional one, read back as the item's decision. Entered once, by whoever runs
 * the assembly (PM-SEC-001); anybody else is a 403 naming the rule.
 */
@RestController
@RequestMapping("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/agenda/{itemId}/absentee-merge")
class AbsenteeMergeController(private val merges: AbsenteeMergeService, private val acts: DecisionActs, private val who: WhoAsks) {

    // Rule: PM-VOTE-013
    // Rule: PM-GA-017
    // Rule: PM-SEC-001
    // Rule: PM-SYS-014
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun merge(
        @PathVariable entranceId: UUID, @PathVariable assemblyId: UUID, @PathVariable itemId: UUID,
        @RequestHeader("Idempotency-Key") idempotencyKey: String, signedIn: JwtAuthenticationToken?,
    ): DecisionView = acts.view(merges.merge(who.of(signedIn), entranceId, assemblyId, itemId, idempotencyKey).first)

    @ExceptionHandler(ActRefused::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onRefused(e: ActRefused): Map<String, String> = mapOf("error" to (e.message ?: "not allowed"), "rule" to e.ruleId)

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** Absentee voting held on an item not tagged for it, or a ballot or merge where the sitting held none (PM-GA-017). */
    @ExceptionHandler(AbsenteeNotHeld::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onNotHeld(e: AbsenteeNotHeld): Map<String, String> = mapOf("error" to (e.message ?: "conflict"), "rule" to "PM-GA-017")

    /** An item not tagged or not closed, day 7 not over, already merged. */
    @ExceptionHandler(IllegalStateException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: IllegalStateException): Map<String, String> = mapOf("error" to (e.message ?: "conflict"))
    /** A blank Idempotency-Key → 400 (PM-SYS-014); no other bad argument is mapped here. */
    @ExceptionHandler(BlankIdempotencyKey::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: BlankIdempotencyKey): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}

/**
 * The day an assembly's protocol was posted under чл. 16 ал. 7 (PM-GA-023), and where: the posting is the notice that
 * the minutes were drawn up (PM-GA-020), and the time to seek annulment of its decisions runs from it — answered with
 * its last day. Entered once, by whoever runs the assembly (PM-SEC-001); anybody else is a 403 naming the rule. Read
 * back by anyone who reads the entrance's assemblies; until it is entered the read is a 404.
 */
@RestController
@RequestMapping("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/protocol-posting")
class ProtocolPostingController(private val postings: ProtocolPostingService, private val who: WhoAsks) {

    // Rule: PM-GA-020
    // Rule: PM-GA-023
    // Rule: PM-SEC-001
    // Rule: PM-SYS-014
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun record(
        @PathVariable entranceId: UUID, @PathVariable assemblyId: UUID, @RequestBody request: PostProtocol,
        @RequestHeader("Idempotency-Key") idempotencyKey: String, signedIn: JwtAuthenticationToken?,
    ): ProtocolPostingView =
        view(postings.record(who.of(signedIn), entranceId, assemblyId, idempotencyKey, request.postedOn, request.place))

    // Rule: PM-GA-020
    // Rule: PM-GA-023
    // Rule: PM-SEC-001
    @GetMapping
    fun read(@PathVariable entranceId: UUID, @PathVariable assemblyId: UUID, signedIn: JwtAuthenticationToken?): ProtocolPostingView =
        view(postings.read(who.of(signedIn), entranceId, assemblyId))

    // Rule: PM-GA-020
    // Rule: PM-GA-023
    private fun view(posting: ProtocolPosting) =
        ProtocolPostingView(posting.id, posting.postedOn, posting.place, annulmentCloses(posting.postedOn.toString()))

    @ExceptionHandler(ActRefused::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onRefused(e: ActRefused): Map<String, String> = mapOf("error" to (e.message ?: "not allowed"), "rule" to e.ruleId)

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** No sitting opened, a day outside the sitting's to today, already entered. */
    @ExceptionHandler(IllegalStateException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: IllegalStateException): Map<String, String> = mapOf("error" to (e.message ?: "conflict"))
    /** A blank Idempotency-Key → 400 (PM-SYS-014); no other bad argument is mapped here. */
    @ExceptionHandler(BlankIdempotencyKey::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: BlankIdempotencyKey): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))

    /** A posting that names no place → 400, naming the rule (PM-GA-020). */
    @ExceptionHandler(NoticeWithoutPlace::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onNoPlace(e: NoticeWithoutPlace): Map<String, String> = mapOf("error" to (e.message ?: "no place"), "rule" to "PM-GA-020")
}

/**
 * The entrance's execution tasks (PM-GA-025): one per decision adopted, opened as its protocol was posted, with the day
 * it is to be executed by and how that was reached. Read by anyone holding a role in the entrance (PM-SEC-001); anybody
 * else is a 403 naming the rule.
 */
@RestController
@RequestMapping("/api/assembly/entrances/{entranceId}/execution-tasks")
class ExecutionTaskController(private val tasks: ExecutionTasks, private val courtActs: CourtActs, private val who: WhoAsks) {

    // Rule: PM-GA-024
    // Rule: PM-GA-025
    // Rule: PM-SEC-001
    @GetMapping
    fun list(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<ExecutionTaskView> = tasks.of(who.of(signedIn), entranceId)

    /** A challenge filed, a stay ordered or a stay lifted, entered against the task (PM-GA-024), by whoever runs its assembly. */
    // Rule: PM-GA-024
    // Rule: PM-SEC-001
    // Rule: PM-SYS-014
    @PostMapping("/{taskId}/court-acts")
    @ResponseStatus(HttpStatus.CREATED)
    fun enter(
        @PathVariable entranceId: UUID, @PathVariable taskId: UUID, @RequestBody request: EnterCourtAct,
        @RequestHeader("Idempotency-Key") idempotencyKey: String, signedIn: JwtAuthenticationToken?,
    ): CourtActView = courtActs.enter(who.of(signedIn), entranceId, taskId, idempotencyKey, request).view()

    @ExceptionHandler(ActRefused::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onRefused(e: ActRefused): Map<String, String> = mapOf("error" to (e.message ?: "not allowed"), "rule" to e.ruleId)

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** A day after today, a stay lifted already or lifted before its order, a key reused. */
    @ExceptionHandler(IllegalStateException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: IllegalStateException): Map<String, String> = mapOf("error" to (e.message ?: "conflict"))

    /** A blank Idempotency-Key (PM-SYS-014), no court or case number, a lifting naming no stay (PM-GA-024) → 400. */
    @ExceptionHandler(BlankIdempotencyKey::class, CourtActIncomplete::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}
