package zues.app.assembly

import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.WhoAsks
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.kernel.toSofiaDate
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * The invitation to an assembly as it was posted at the entrance (Rule: PM-GA-004, PM-GA-006): the day it was posted
 * and what it stated — date and hour, place, the full agenda. Nothing of the posting act's signatories or photograph.
 */
data class PostedInvitation(val assemblyId: UUID, val postedAt: Instant, val scheduledAt: Instant, val place: String, val agenda: String)

/** One decision as the posted protocol announces it: the agenda item's place and text, whether it was adopted, its day and the term it states (PM-GA-025). */
data class AnnouncedDecision(val ordinal: Int, val text: String, val adopted: Boolean, val takenOn: LocalDate, val statedTerm: LocalDate?)

/** The notice that an assembly's protocol was posted (Rule: PM-GA-020, PM-GA-023): the day, the place, and the decisions it announced. */
data class PostedProtocol(val assemblyId: UUID, val postedOn: LocalDate, val place: String?, val decisions: List<AnnouncedDecision>)

/** What is posted at an entrance for everyone who lives there, newest assembly first. */
data class PostedNoticesView(val invitations: List<PostedInvitation>, val protocols: List<PostedProtocol>)

/**
 * The notices the law has posted at the entrance, read by everyone holding a role in it — an occupant too
 * ([Action.READ_POSTED_NOTICES], the owner's decision of 2026-12-26 21:28): only what was posted, never the register,
 * the proxies, the votes, a tally, a name or a unit's ideal parts, which stay [Action.READ_ASSEMBLY]'s and narrower.
 * Asked of the policy before anything is read. Each invitation is the assembly's notice in force — a voided one is not
 * on the board any more; a protocol is listed once its posting is entered.
 */
@Service
class PostedNotices(
    private val reads: AssemblyReads,
    private val assemblies: AssemblyRepository,
    private val notices: NoticePostingRepository,
    private val protocols: ProtocolPostingRepository,
    private val decisions: DecisionRepository,
    private val merged: MergedDecisionRepository,
    private val agenda: AgendaItemRepository,
) {
    // Rule: PM-SEC-001
    // Rule: PM-SEC-002
    // Rule: PM-GA-004
    // Rule: PM-GA-006
    // Rule: PM-GA-020
    @Transactional(readOnly = true)
    fun of(who: Asking, entranceId: UUID): PostedNoticesView {
        reads.require(entranceId, who, Action.READ_POSTED_NOTICES)
        val held = assemblies.findByEntranceIdOrderByScheduledAtDescIdAsc(entranceId)
        val invitations = held.mapNotNull { a ->
            a.noticePostingId?.let { notices.findById(it).orElse(null) }?.takeIf { it.entranceId == entranceId }
                ?.let { PostedInvitation(a.id, it.postedAt, it.statedScheduledAt, it.statedPlace, it.statedAgenda) }
        }
        val posted = held.mapNotNull { a ->
            protocols.findByAssemblyId(a.id)?.takeIf { it.entranceId == entranceId }
                ?.let { PostedProtocol(a.id, it.postedOn, it.place, announced(a.id)) }
        }
        return PostedNoticesView(invitations, posted)
    }

    /** The assembly's decisions in agenda order, each adopted as it stands — its absentee merge's outcome once merged (PM-VOTE-013). */
    // Rule: PM-GA-020
    // Rule: PM-VOTE-013
    private fun announced(assemblyId: UUID): List<AnnouncedDecision> {
        val items = agenda.findByAssemblyIdOrderByOrdinal(assemblyId).associateBy { it.id }
        return decisions.findByAssemblyId(assemblyId).mapNotNull { d ->
            val item = items[d.agendaItemId] ?: return@mapNotNull null
            val outcome = merged.findBySupersedes(d.id)?.outcome ?: d.outcome
            AnnouncedDecision(item.ordinal, item.text, outcome == "PASSED", LocalDate.parse(toSofiaDate(d.decidedAt)), d.statedTerm)
        }.sortedBy { it.ordinal }
    }
}

/**
 * The notices posted at the entrance (PM-GA-004, PM-GA-020): for its owners, users, occupants and offices, as the
 * sign-in says who is asking; anybody else is a 403 naming the rule.
 */
@RestController
class PostedNoticesController(private val notices: PostedNotices, private val who: WhoAsks) {

    // Rule: PM-SEC-001
    // Rule: PM-SEC-002
    // Rule: PM-GA-020
    @GetMapping("/api/assembly/entrances/{entranceId}/posted-notices")
    fun read(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): PostedNoticesView = notices.of(who.of(signedIn), entranceId)

    @ExceptionHandler(ActRefused::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onRefused(e: ActRefused): Map<String, String> = mapOf("error" to (e.message ?: "not allowed"), "rule" to e.ruleId)
}
