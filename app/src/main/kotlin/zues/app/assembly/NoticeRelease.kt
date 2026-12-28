package zues.app.assembly

import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.annotation.Id
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.WhoAsks
import zues.app.policy.Asking
import zues.kernel.toSofiaDate
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID

/** The document kind an agent drafts for this module to release (ADR-016 §2.4): the assembly's notice. */
const val NOTICE_KIND = "assembly.notice"

/** An agent's stored draft as this module reads it (ADR-016 §2.4 step 2): the exact text, its hash, and its basis stamp. */
data class NoticeDraft(
    val id: UUID, val entranceId: UUID, val targetKind: String, val capability: String, val content: String, val contentHash: String,
    val basis: String, val basisHash: String, val lawVersion: String, val engineVersion: String, val proposedAt: Instant,
)

/**
 * The agent's drafts, read through its published proposals in the asker's scope — answered by `agent`, so this module
 * depends on no agent type: agent already reads money, which reads assembly, and the modules allow no cycle (ADR-003).
 */
interface NoticeDrafts {
    fun find(proposalId: UUID): NoticeDraft?

    /** The entrance's drafts that cite [sourceId], a record of its own, in their grounding (PM-AI-005). */
    fun citing(entranceId: UUID, sourceId: UUID): List<NoticeDraft>
}

/**
 * A person's release of an agent-drafted notice (Rule: PM-AI-002; ADR-016 §2.4 step 4): who, when, the office held at
 * that moment, the proposal and the hash it was drafted with, and the exact content approved — the edited text when
 * the person corrected it, so [proposedHash] and [contentHash] differ. Added, never changed.
 */
@Table("notice_release")
data class NoticeRelease(
    @Id val id: UUID,
    val entranceId: UUID,
    val assemblyId: UUID,
    val proposalId: UUID,
    val proposedHash: String,
    /** The exact text approved; stored only sealed (PM-SEC-010), as is [statedAgenda]. */
    val content: String?,
    val contentHash: String,
    val releasedBy: UUID,
    val loginIssuer: String,
    val loginSubject: String,
    val roleHeld: String,
    val releasedAt: Instant,
    /** What the released notice states, as the records stood at the release: a posting of it states exactly this (PM-GA-006). */
    val statedScheduledAt: Instant,
    val statedPlace: String,
    val statedAgenda: String?,
    val basis: String,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val contentSealed: ByteArray? = null,
    val statedAgendaSealed: ByteArray? = null,
    val statedAgendaHash: ByteArray? = null,
    /** Whether [proposedHash] and [contentHash] are keyed under the entrance's key (PM-SEC-010); false on a row from before. */
    val hashKeyed: Boolean = false,
) {
    /**
     * Whether this release states the assembly as it stands — the meeting it was released for, not one it was moved to or
     * re-agendaed into. [agenda] is [statedAgenda] as opened.
     */
    fun states(assembly: Assembly, items: List<AgendaItem>, agenda: String?): Boolean =
        statedScheduledAt == assembly.scheduledAt && statedPlace == assembly.place &&
            agenda == agendaText(items) && roleHeld == assembly.convenedAs
}

interface NoticeReleaseRepository : ListCrudRepository<NoticeRelease, UUID> {
    fun existsByProposalId(proposalId: UUID): Boolean
    fun findByAssemblyId(assemblyId: UUID): List<NoticeRelease>
}

/**
 * Raised with the release, in its transaction (the outbox): how the agent learns the outcome (ADR-016 §2.4 step 5),
 * the releasing person's sign-in with it, for the agent's evidence of the interaction (PM-AI-007). [proposedHash] and
 * [contentHash] are the release's as stored: keyed under the entrance's key when [hashKeyed] (PM-SEC-010, #1411), so the
 * outbox keeps no hash a guessed text could confirm once the key is destroyed; equal only when released as drafted.
 * An event raised before carries the plain SHA-256 of both texts, and no [hashKeyed].
 */
data class NoticeReleased(
    val releaseId: UUID, val entranceId: UUID, val assemblyId: UUID, val proposalId: UUID,
    val proposedHash: String, val contentHash: String, val releasedAt: Instant,
    val releasedByIssuer: String, val releasedBySubject: String,
    val hashKeyed: Boolean = false,
)

/** [content] is the person's edited text; none releases the draft as the agent wrote it. */
data class ReleaseNoticeRequest(val proposalId: UUID, val content: String? = null)

data class NoticeDraftView(val proposalId: UUID, val content: String, val contentHash: String)

data class NoticeReleaseView(
    val id: UUID, val proposalId: UUID, val proposedHash: String, val contentHash: String,
    val releasedBy: UUID, val roleHeld: String, val releasedAt: Instant,
)

/** One draft of the assembly's list; [missing] is what the text as drafted lacks against the assembly as it stands. */
data class ListedNoticeDraft(
    val proposalId: UUID, val proposedAt: Instant, val passedValidation: Boolean, val missing: List<String>, val release: NoticeReleaseView?,
)

private fun NoticeRelease.view() = NoticeReleaseView(id, proposalId, proposedHash, contentHash, releasedBy, roleHeld, releasedAt)

/** A draft that lacks what a notice must state: it is not offered for release, and [missing] says why, in Bulgarian. */
class NoticeDraftIncomplete(val missing: List<String>) : IllegalStateException("the draft lacks: ${missing.joinToString("; ")} (PM-AI-010)")

/** The agent's capability that drafts a notice (agent's registry, ADR-016 §2.3). */
private const val DRAFTED_BY = "DRAFT_NOTICE"
private val SOFIA: ZoneId = ZoneId.of("Europe/Sofia")
private val BG_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")
private val BG_HOUR: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val LATIN = Regex("[A-Za-z]")
private val CYRILLIC = Regex("\\p{IsCyrillic}")

/** Who convened it, as the notice names them: the office the assembly was convened in. */
private val CONVENOR_WORDS = mapOf(
    ConvenorOffice.MB.name to Regex("управител\\p{L}*\\s+съвет", RegexOption.IGNORE_CASE),
    ConvenorOffice.BM.name to Regex("управител", RegexOption.IGNORE_CASE),
    ConvenorOffice.CTL.name to Regex("контрол", RegexOption.IGNORE_CASE),
)

/**
 * The notice's mandatory fields (Rule: PM-AI-010), as the posting act already requires them (PM-GA-004, PM-GA-006,
 * PM-GA-007): the date and hour of the meeting in Sofia, its place, every agenda item, and the convenor — in Bulgarian.
 * Each lack is named; none is a notice that may be offered. Text from the records (the place, the items) is the
 * records' own, so the convenor and language tests read what is left: no Latin letter, and Cyrillic there is.
 */
// Rule: PM-AI-010
// Rule: PM-GA-006
internal fun noticeLacks(text: String, assembly: Assembly, items: List<AgendaItem>): List<String> {
    val at = assembly.scheduledAt.atZone(SOFIA)
    val day = LocalDate.parse(toSofiaDate(assembly.scheduledAt)).format(BG_DATE)
    val lacks = mutableListOf<String>()
    if (day !in text) lacks += "датата на събранието ($day)"
    if (at.format(BG_HOUR) !in text) lacks += "часът на събранието (${at.format(BG_HOUR)})"
    if (assembly.place !in text) lacks += "мястото на събранието (${assembly.place})"
    if (items.isEmpty()) lacks += "дневният ред"
    val lines = text.lines().map { it.trim() }.toSet()
    val agendaLines = items.sortedBy { it.ordinal }.map { it to "${it.ordinal}. ${it.words}" }   // as the posting act renders it (agendaText)
    agendaLines.filter { (_, line) -> line !in lines }.forEach { (it, _) -> lacks += "точка ${it.ordinal} от дневния ред (${it.words})" }
    val own = listOf(assembly.place).fold(text.lines().filterNot { it.trim() in agendaLines.map { (_, l) -> l } }.joinToString("\n")) { left, quoted -> left.replace(quoted, " ") }
    if (CONVENOR_WORDS[assembly.convenedAs]?.containsMatchIn(own) != true) lacks += "кой свиква събранието"   // not an item's word
    if (LATIN.containsMatchIn(own) || !CYRILLIC.containsMatchIn(own)) lacks += "текст на български език"
    return lacks
}

internal fun sha256Of(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

/**
 * The release of an agent-drafted notice (ADR-016 §2.4 steps 2–4): through the notice's own act — the one who runs the
 * assembly in the office it was convened in, the CONVENE_ASSEMBLY line, no new one — the draft read through the
 * agent's published proposals ([NoticeDrafts]), in the asker's scope. A draft that lacks a mandatory field is never offered; the
 * release keeps who, when, the office and the exact content. The released notice is then posted as any other (PM-GA-004).
 */
@Service
class NoticeReleases(
    private val acts: AssemblyActs,
    private val assemblies: AssemblyRepository,
    private val agenda: AgendaItemRepository,
    private val rows: AssemblyRows,
    private val proposals: NoticeDrafts,
    private val releases: NoticeReleaseRepository,
    private val events: ApplicationEventPublisher,
    private val clock: Clock,
) {
    /** The release screen: the draft, only once it states everything a notice must. */
    // Rule: PM-AI-010
    // Rule: PM-AI-002
    @Transactional(readOnly = true)
    fun draft(who: Asking, entranceId: UUID, assemblyId: UUID, proposalId: UUID): NoticeDraftView {
        acts.releaser(who, entranceId, assemblyId)
        val (proposal) = offered(entranceId, assemblyId, proposalId, null, locked = false)
        return NoticeDraftView(proposal.id, proposal.content, proposal.contentHash)
    }

    /**
     * The assembly's notice drafts, newest first: those that cite it in their grounding, and those released for it.
     * A draft that cites no record of this assembly is not listed. Read whether or not the notice is posted.
     */
    // Rule: PM-AI-002
    // Rule: PM-AI-010
    @Transactional(readOnly = true)
    fun drafts(who: Asking, entranceId: UUID, assemblyId: UUID): List<ListedNoticeDraft> {
        acts.releaser(who, entranceId, assemblyId)
        val assembly = assemblies.findById(assemblyId).orElseThrow()
        val items = agenda.findByAssemblyIdOrderByOrdinal(assemblyId).map(rows::opened)
        val released = releases.findByAssemblyId(assemblyId).filter { it.entranceId == entranceId }.associateBy { it.proposalId }
        val cited = proposals.citing(entranceId, assemblyId)
        val uncited = (released.keys - cited.map { it.id }.toSet()).mapNotNull { proposals.find(it) }
        return (cited + uncited)
            .filter { it.entranceId == entranceId && it.targetKind == NOTICE_KIND && it.capability == DRAFTED_BY }
            .sortedByDescending { it.proposedAt }
            .map {
                val lacks = noticeLacks(it.content, assembly, items)
                ListedNoticeDraft(it.id, it.proposedAt, lacks.isEmpty(), lacks, released[it.id]?.view())
            }
    }

    // Rule: PM-AI-002
    // Rule: PM-AI-010
    // Rule: PM-SEC-004
    @Transactional
    fun release(who: Asking, entranceId: UUID, assemblyId: UUID, request: ReleaseNoticeRequest): NoticeRelease {
        val (by, office) = acts.releaser(who, entranceId, assemblyId)
        val (proposal, assembly, items) = offered(entranceId, assemblyId, request.proposalId, request.content, locked = true)
        val content = request.content ?: proposal.content
        val release = NoticeRelease(
            UUID.randomUUID(), entranceId, assemblyId, proposal.id, proposal.contentHash, content, sha256Of(content),
            by.party, by.loginIssuer, by.loginSubject, office.name, clock.instant().truncatedTo(ChronoUnit.MICROS),
            assembly.scheduledAt, assembly.place, agendaText(items),
            proposal.basis, proposal.basisHash, proposal.lawVersion, proposal.engineVersion,
        )
        check(!releases.existsByProposalId(proposal.id)) { "this draft is already released" }
        val stored = rows.insert(release)
        // Rule: PM-SEC-010 — the event carries the hashes as stored, keyed, never the texts' plain SHA-256 (#1411)
        events.publishEvent(NoticeReleased(release.id, entranceId, assemblyId, proposal.id, stored.proposedHash, stored.contentHash, release.releasedAt,
            release.loginIssuer, release.loginSubject, stored.hashKeyed))
        return stored
    }

    private fun offered(entranceId: UUID, assemblyId: UUID, proposalId: UUID, edited: String?, locked: Boolean): Triple<NoticeDraft, Assembly, List<AgendaItem>> {
        val assembly = (if (locked) assemblies.lock(assemblyId, entranceId) else assemblies.findById(assemblyId).orElse(null))
            ?.takeIf { it.entranceId == entranceId } ?: throw NoSuchElementException("no assembly $assemblyId in entrance $entranceId")
        check(assembly.status == AssemblyStatus.DRAFT.name) { "the notice of this assembly is already posted; it is ${assembly.status}" }
        val proposal = proposals.find(proposalId)?.takeIf { it.entranceId == entranceId }
            ?: throw NoSuchElementException("no draft $proposalId in entrance $entranceId")
        require(proposal.targetKind == NOTICE_KIND && proposal.capability == DRAFTED_BY) { "draft $proposalId is not a notice" }
        require(edited == null || edited.isNotBlank()) { "an edited notice has text" }
        val items = agenda.findByAssemblyIdOrderByOrdinal(assemblyId).map(rows::opened)
        val lacks = noticeLacks(edited ?: proposal.content, assembly, items)
        if (lacks.isNotEmpty()) throw NoticeDraftIncomplete(lacks)
        return Triple(proposal, assembly, items)
    }
}

/** The release of an agent-drafted notice, beside the notice's other acts. */
@RestController
@RequestMapping("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}")
class NoticeReleaseController(private val releases: NoticeReleases, private val who: WhoAsks) {

    // Rule: PM-AI-002
    // Rule: PM-AI-010
    @GetMapping("/notice-drafts")
    fun drafts(@PathVariable entranceId: UUID, @PathVariable assemblyId: UUID, signedIn: JwtAuthenticationToken?): List<ListedNoticeDraft> =
        releases.drafts(who.of(signedIn), entranceId, assemblyId)

    // Rule: PM-AI-010
    // Rule: PM-AI-002
    @GetMapping("/notice-drafts/{proposalId}")
    fun draft(@PathVariable entranceId: UUID, @PathVariable assemblyId: UUID, @PathVariable proposalId: UUID, signedIn: JwtAuthenticationToken?): NoticeDraftView =
        releases.draft(who.of(signedIn), entranceId, assemblyId, proposalId)

    // Rule: PM-AI-002
    // Rule: PM-AI-010
    @PostMapping("/notice-releases")
    @ResponseStatus(HttpStatus.CREATED)
    fun release(
        @PathVariable entranceId: UUID, @PathVariable assemblyId: UUID, @RequestBody request: ReleaseNoticeRequest, signedIn: JwtAuthenticationToken?,
    ): NoticeReleaseView = releases.release(who.of(signedIn), entranceId, assemblyId, request).view()

    @ExceptionHandler(ActRefused::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onRefused(e: ActRefused): Map<String, String> = mapOf("error" to (e.message ?: "not allowed"), "rule" to e.ruleId)

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))

    /** A draft that lacks a mandatory field → 422, naming each lack (PM-AI-010). */
    @ExceptionHandler(NoticeDraftIncomplete::class)
    @ResponseStatus(HttpStatus.UNPROCESSABLE_ENTITY)
    fun onIncomplete(e: NoticeDraftIncomplete): Map<String, Any> = mapOf("error" to (e.message ?: "incomplete"), "rule" to "PM-AI-010", "missing" to e.missing)

    /** Already posted, or the draft already released → 409. */
    @ExceptionHandler(IllegalStateException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: IllegalStateException): Map<String, String> = mapOf("error" to (e.message ?: "conflict"))
}
