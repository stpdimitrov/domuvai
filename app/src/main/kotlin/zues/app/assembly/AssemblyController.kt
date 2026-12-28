package zues.app.assembly

import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.WhoAsks
import zues.law.MajorityRule
import java.time.Instant
import java.util.UUID

/**
 * [absenteeEligible]: the item accepts absent owners' ballots after its sitting (PM-GA-017) — the drafter's call, false unless said.
 * [respondentPartyId]: the person an expulsion concerns (PM-VOTE-006) — required on an EXPULSION, refused on any other type.
 * [necessaryReason]: why a works item (MAJOR_REPAIR, MAJOR_RENEWAL) is a necessary and urgent expense (PM-VOTE-008), in words —
 * the convenor's mark; such an item cannot be closed rejected. Refused on any other type.
 */
data class AddAgendaItemRequest(
    val text: String, val itemType: String, val absenteeEligible: Boolean? = null, val respondentPartyId: UUID? = null, val necessaryReason: String? = null,
)

/** The majority an item was bound to, with the rule and the article it comes from (PM-VOTE-004). */
data class MajorityView(
    val id: String,
    val rule: String,
    val thresholdPct: String,
    val comparison: String,
    val denominator: String,
    val source: String,
    val verified: Boolean,
)

/** [noticeVoided]: the item was added after the notice was posted, so the assembly is a draft again (PM-GA-006). */
data class AgendaItemAdded(
    val id: UUID,
    val ordinal: Int,
    val text: String,
    val itemType: String,
    val majority: MajorityView,
    val noticeVoided: Boolean,
    val absenteeEligible: Boolean,
    val respondentPartyId: UUID? = null,
    val necessaryReason: String? = null,
)

data class RemoveAgendaItemRequest(val reason: String)

data class RescheduleRequest(val scheduledAt: Instant, val place: String)

/** The posting act as certified: when, the photograph's SHA-256, and the owner who signed beside the convenor — who is the one signed in. */
/** [releaseId]: the release of the agent-drafted notice posted (PM-AI-002) — none for a notice a person wrote. */
data class RecordPostingRequest(val postedAt: Instant, val coSignatoryPartyId: UUID, val photoHash: String, val releaseId: UUID? = null)

data class NoticePostingView(
    val id: UUID,
    val postedAt: Instant,
    val convenorPartyId: UUID,
    val coSignatoryPartyId: UUID,
    val photoHash: String,
    val statedScheduledAt: Instant,
    val statedPlace: String,
    val statedAgenda: String,
)

/** [necessaryReason]: the item is marked necessary and urgent (PM-VOTE-008), and why — a rejection of it is refused at the close. */
data class AgendaItemView(
    val id: UUID, val ordinal: Int, val text: String, val itemType: String, val majorityRuleId: String, val absenteeEligible: Boolean,
    val respondentPartyId: UUID? = null, val necessaryReason: String? = null,
    /** CONTROLLER_REPORT where the agenda template put it (PM-GOV-007): taken off only with a reason. */
    val templateRef: String? = null,
    val citedReportId: UUID? = null,
)

data class AssemblyView(
    val id: UUID,
    val entranceId: UUID,
    val convenedBy: UUID,
    val convenedAs: String,
    val scheduledAt: Instant,
    val place: String,
    val mode: String,
    val status: String,
    val urgent: Boolean,
    val urgencyReason: String?,
    val noticePostedAt: Instant?,
    val agenda: List<AgendaItemView>,
    /** The body that decides at it, GENERAL_ASSEMBLY or ASSOCIATION (PM-GOV-014). */
    val decidingBody: String,
    /** The last day to draw up the minutes (PM-GA-019) — none until a sitting opened, or where the law holds no period for its day. */
    val minutesDueOn: String? = null,
    /** That day has passed and the protocol is not posted — its posting stands for the minutes drawn up. None with no due day. */
    val minutesOverdue: Boolean? = null,
    /** The protocol was posted after that day. None with no due day. */
    val minutesLate: Boolean? = null,
    /** The posting act — the notice's delivery — and the electronic sends beside it (PM-SYS-007); none while not posted, and on the writes. */
    val notice: NoticeDeliveryView? = null,
    /** The template items taken off the agenda, each with its reason (PM-GOV-007); on the read only. */
    val removedItems: List<RemovedAgendaItem> = emptyList(),
    /** An ordinary assembly's last Sofia day to post its notice and still meet as scheduled (PM-GA-004); none once posted, and for an urgent one. */
    val latestNoticeDay: String? = null,
    /** An urgent assembly's last instant to post its notice and still meet as scheduled (PM-GA-005); none once posted, and for an ordinary one. */
    val latestNoticeAt: Instant? = null,
)

/** One assembly in an entrance's list: which it is, where it stands, when it meets, in what capacity it was convened, and which body decides at it (PM-GOV-014). */
data class AssemblySummaryView(val id: UUID, val status: String, val scheduledAt: Instant, val convenedAs: String, val decidingBody: String)

/**
 * Convening a general assembly, its agenda and its notice (PM-GA-002, PM-GA-004 … PM-GA-007, PM-VOTE-004). Who acts is
 * the party the sign-in is tied to — never a field of the request — and the policy says whether they may (PM-SEC-001):
 * anybody else is a 403 naming the rule. An assembly is read by anyone holding a role in its entrance, and by nobody
 * else. A body that cannot be read is a 400 for anyone.
 */
@RestController
@RequestMapping("/api/assembly/entrances/{entranceId}/assemblies")
class AssemblyController(
    private val acts: AssemblyActs,
    private val assemblies: AssemblyService,
    private val minutes: MinutesReading,
    private val reads: AssemblyReads,
    private val sends: NoticeSends,
    private val who: WhoAsks,
    private val template: AgendaTemplate,
    private val rows: AssemblyRows,
) {

    // Rule: PM-GA-002
    // Rule: PM-SEC-001
    // Rule: PM-GOV-014
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun convene(@PathVariable entranceId: UUID, @RequestBody request: ConveneRequest, signedIn: JwtAuthenticationToken?): AssemblyView =
        view(acts.convene(who.of(signedIn), entranceId, request), emptyList())

    // Rule: PM-SEC-001
    // Rule: PM-GA-017
    // Rule: PM-VOTE-006
    // Rule: PM-VOTE-008
    @PostMapping("/{assemblyId}/agenda")
    @ResponseStatus(HttpStatus.CREATED)
    fun addAgendaItem(
        @PathVariable entranceId: UUID, @PathVariable assemblyId: UUID, @RequestBody request: AddAgendaItemRequest, signedIn: JwtAuthenticationToken?,
    ): AgendaItemAdded =
        acts.addAgendaItem(who.of(signedIn), entranceId, assemblyId, request.text, request.itemType, request.absenteeEligible ?: false, request.respondentPartyId, request.necessaryReason)
            .let { (item, majority, noticeVoided) ->
                AgendaItemAdded(item.id, item.ordinal, item.words, item.itemType, view(majority), noticeVoided, item.absenteeEligible, item.respondentPartyId, necessary(item))
        }

    // Rule: PM-GOV-007
    // Rule: PM-SEC-001
    @PostMapping("/{assemblyId}/agenda/{itemId}/removal")
    @ResponseStatus(HttpStatus.CREATED)
    fun removeAgendaItem(
        @PathVariable entranceId: UUID, @PathVariable assemblyId: UUID, @PathVariable itemId: UUID, @RequestBody request: RemoveAgendaItemRequest,
        signedIn: JwtAuthenticationToken?,
    ): RemovedAgendaItem = acts.removeAgendaItem(who.of(signedIn), entranceId, assemblyId, itemId, request.reason)

    // Rule: PM-SEC-001
    @PostMapping("/{assemblyId}/schedule")
    fun reschedule(
        @PathVariable entranceId: UUID, @PathVariable assemblyId: UUID, @RequestBody request: RescheduleRequest, signedIn: JwtAuthenticationToken?,
    ): AssemblyView =
        acts.reschedule(who.of(signedIn), entranceId, assemblyId, request.scheduledAt, request.place)
            .let { view(it, assemblies.read(entranceId, assemblyId).second) }

    // Rule: PM-GA-007
    // Rule: PM-SEC-001
    @PostMapping("/{assemblyId}/notice-posting")
    @ResponseStatus(HttpStatus.CREATED)
    fun recordPosting(
        @PathVariable entranceId: UUID, @PathVariable assemblyId: UUID, @RequestBody request: RecordPostingRequest, signedIn: JwtAuthenticationToken?,
    ): NoticePostingView =
        view(acts.recordPosting(who.of(signedIn), entranceId, assemblyId, request.postedAt, request.coSignatoryPartyId, request.photoHash, request.releaseId))

    /** An entrance's assemblies, the one meeting latest first: enough to find one and open it — for anyone holding a role in it. */
    // Rule: PM-GA-002
    // Rule: PM-SEC-001
    @GetMapping
    fun list(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<AssemblySummaryView> {
        reads.require(entranceId, who.of(signedIn))
        return assemblies.list(entranceId).map { AssemblySummaryView(it.id, it.status, it.scheduledAt, it.convenedAs, it.decidingBody) }
    }

    /** The assembly, its agenda, where its minutes stand today, and how its notice was delivered: the posting act first, the electronic sends beside it. */
    // Rule: PM-SEC-001
    // Rule: PM-GA-019
    // Rule: PM-SYS-007
    @GetMapping("/{assemblyId}")
    fun read(@PathVariable entranceId: UUID, @PathVariable assemblyId: UUID, signedIn: JwtAuthenticationToken?): AssemblyView {
        reads.require(entranceId, who.of(signedIn))
        return assemblies.read(entranceId, assemblyId).let { (assembly, agenda) ->
            view(assembly, agenda, minutes.of(assembly.id))
                .copy(
                    notice = sends.delivery(assembly)?.let { (posting, sent) -> NoticeDeliveryView(view(rows.opened(posting)), sent.map(::view)) },
                    removedItems = template.removedFrom(assembly.id),
                )
        }
    }

    /** [minutes]: none on the writes — an assembly convened or moved has not met. */
    // Rule: PM-GA-019
    // Rule: PM-GA-004
    // Rule: PM-GA-005
    private fun view(a: Assembly, agenda: List<AgendaItem>, minutes: Minutes? = null) = AssemblyView(
        a.id, a.entranceId, a.convenedBy, a.convenedAs, a.scheduledAt, a.place, a.mode, a.status, a.urgent, rows.open(a.entranceId, URGENCY_REASON, a.urgencyReasonSealed, a.urgencyReason), a.noticePostedAt,
        agenda.map { AgendaItemView(it.id, it.ordinal, it.words, it.itemType, it.majorityRuleId, it.absenteeEligible, it.respondentPartyId, necessary(it), it.templateRef, it.citedReportId) },
        a.decidingBody, minutes?.dueOn, minutes?.overdue, minutes?.late,
        latestNoticeDay = if (unposted(a) && !a.urgent) latestNoticeDay(a.scheduledAt) else null,
        latestNoticeAt = if (unposted(a) && a.urgent) latestNoticeAt(a.scheduledAt) else null,
    )

    // Rule: PM-SEC-010 — opened under the row's own entrance; a row not yet sealed is read as it stands
    private fun necessary(item: AgendaItem) = rows.open(item.entranceId, NECESSARY_REASON, item.necessaryReasonSealed, item.necessaryReason)

    private fun unposted(a: Assembly) = a.noticePostedAt == null && a.status == AssemblyStatus.DRAFT.name

    private fun view(m: MajorityRule) =
        MajorityView(m.id, m.rule, m.thresholdPct, m.comparison.name, m.denominator.name, m.source, m.verified)

    /** The policy refuses, the assembly is not theirs to run, or nobody a record could name is asking. */
    @ExceptionHandler(ActRefused::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onRefused(e: ActRefused): Map<String, String> = mapOf("error" to (e.message ?: "not allowed"), "rule" to e.ruleId)

    /** A capacity that may not convene, an unknown mode or item type, a missing justification. */
    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid request"))

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** The assembly is not in a state that allows it: already noticed, no agenda, or the notice came too late. */
    @ExceptionHandler(IllegalStateException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: IllegalStateException): Map<String, String> = mapOf("error" to (e.message ?: "conflict"))

    /** The item's majority waits on counsel: the request is understood and cannot be carried out. */
    @ExceptionHandler(MajorityPending::class)
    @ResponseStatus(HttpStatus.UNPROCESSABLE_ENTITY)
    fun onPending(e: MajorityPending): Map<String, String> = mapOf("error" to (e.message ?: "majority not confirmed"))
}
