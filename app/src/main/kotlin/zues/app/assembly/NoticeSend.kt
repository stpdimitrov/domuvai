package zues.app.assembly

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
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
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.WhoAsks
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.kernel.IdempotencyKey
import zues.kernel.KeyDecision
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/** The convenience channels a notice is also sent through (Rule: PM-GA-008). None of them is the notice's delivery (PM-SYS-013). */
enum class NoticeChannel { EMAIL, PORTAL, SMS }

/**
 * The notices the assembly posts, each delivered by its own posting act (Rules: PM-PMC-018, PM-SYS-007): the assembly's
 * notice (PM-GA-007), its protocol's posting (PM-GA-020) — the announcement of its decisions — and a paper decision's
 * protocol posting, that decision's announcement.
 */
enum class NoticeKind { NOTICE, PROTOCOL, PAPER_PROTOCOL }

/**
 * An electronic send of an assembly's notice, recorded beside the posting act it accompanies (Rules: PM-GA-008, PM-SYS-007):
 * the channel, when it went, to how many, and who recorded it. Delivery evidence only — the posting act is the delivery,
 * and a send never changes the assembly's state. Append-only.
 */
@Table("notice_send")
data class NoticeSend(
    @Id val id: UUID,
    val entranceId: UUID,
    /** None on a paper decision's protocol: it has no assembly. */
    val assemblyId: UUID?,
    /** The posting act it accompanies — exactly one of the three, by [noticeKind] (PM-PMC-018). */
    val noticePostingId: UUID?,
    val channel: String,
    val sentAt: Instant,
    val recipientCount: Int,
    val recordedBy: UUID,
    val loginIssuer: String,
    val loginSubject: String,
    val recordedAt: Instant,
    /** The keyed request that entered it (Rule: PM-SYS-014). */
    val requestKeyId: UUID,
    val noticeKind: String = NoticeKind.NOTICE.name,
    val protocolPostingId: UUID? = null,
    val paperProtocolPostingId: UUID? = null,
)

interface NoticeSendRepository : ListCrudRepository<NoticeSend, UUID> {
    fun findByRequestKeyId(requestKeyId: UUID): NoticeSend?
    fun findByNoticePostingIdOrderBySentAtAscIdAsc(noticePostingId: UUID): List<NoticeSend>
    fun findByProtocolPostingIdOrderBySentAtAscIdAsc(protocolPostingId: UUID): List<NoticeSend>
    fun findByPaperProtocolPostingIdOrderBySentAtAscIdAsc(paperProtocolPostingId: UUID): List<NoticeSend>
}

/** [notice]: which of the assembly's notices was sent — NOTICE (the default) or PROTOCOL (PM-PMC-018). */
data class RecordNoticeSendRequest(val channel: String, val sentAt: Instant, val recipientCount: Int, val notice: String? = null)

data class NoticeSendView(val id: UUID, val channel: String, val sentAt: Instant, val recipientCount: Int, val recordedBy: UUID)

/** How the notice reached the entrance: the posting act first — the delivery — and the electronic sends beside it as evidence. */
data class NoticeDeliveryView(val posting: NoticePostingView, val electronicSends: List<NoticeSendView>)

/**
 * One notice's delivery record (PM-PMC-018, PM-SYS-007): its posting act — the delivery: its id, its day in Sofia, the
 * instant where one is recorded (the assembly's notice), the place where one is named (a protocol's), who posted it —
 * and the electronic sends beside it. [inForce] is false on a notice the assembly voided by a later change; its record stays.
 */
data class NoticeDeliveryRecord(
    val notice: String,
    val postingId: UUID,
    val postedOn: LocalDate,
    val postedAt: Instant?,
    val place: String?,
    val postedBy: UUID,
    val inForce: Boolean,
    val electronicSends: List<NoticeSendView>,
)

/**
 * Recording an electronic send of a notice (PM-GA-008, PM-PMC-018): only once that notice's posting act exists, by
 * whoever may record that act — the assembly's notice by the one running the assembly, its protocol by whoever runs it
 * as they post it (RECORD_VOTE), a paper decision's protocol by whoever may post that (RECORD_VOTE and CONVENE_ASSEMBLY)
 * — the same policy lines, no new one. A send with no posting act is a 409 and the assembly stays `DRAFT`; a send
 * never moves anything (PM-SYS-013). Under an `Idempotency-Key` (PM-SYS-014): the same request again stores nothing
 * more and is answered with the send it first made.
 */
@Service
class NoticeSends(
    private val acts: AssemblyActs,
    private val assemblies: AssemblyRepository,
    private val postings: NoticePostingRepository,
    private val sends: NoticeSendRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val keys: VoteRequestKeys,
    private val clock: Clock,
    private val protocols: ProtocolPostingRepository,
    private val paperProtocols: PaperProtocolPostingRepository,
    private val acting: Acting,
    private val reads: AssemblyReads,
) {
    // Rule: PM-GA-008
    // Rule: PM-SYS-007
    // Rule: PM-PMC-018
    // Rule: PM-SEC-001
    @Transactional
    fun record(who: Asking, entranceId: UUID, assemblyId: UUID, key: String, request: RecordNoticeSendRequest): NoticeSend {
        val by = if (request.notice == NoticeKind.PROTOCOL.name) acts.runBy(who, entranceId, assemblyId, Action.RECORD_VOTE)
        else acts.runner(who, entranceId, assemblyId)
        return recordAs(by, entranceId, assemblyId, key, request)
    }

    // Rule: PM-GA-008
    // Rule: PM-SYS-007
    // Rule: PM-SYS-013
    // Rule: PM-SYS-014
    // Rule: PM-PMC-018
    @Transactional
    fun recordAs(by: Actor, entranceId: UUID, assemblyId: UUID, key: String, request: RecordNoticeSendRequest): NoticeSend {
        val kind = when (request.notice) {
            null, NoticeKind.NOTICE.name -> NoticeKind.NOTICE
            NoticeKind.PROTOCOL.name -> NoticeKind.PROTOCOL
            else -> throw IllegalArgumentException("an assembly sends its NOTICE or its PROTOCOL (PM-PMC-018), not \"${request.notice}\"")
        }
        val (idempotencyKey, channel) = asked(key, request)
        val assembly = assemblies.lock(assemblyId, entranceId) ?: throw NoSuchElementException("no assembly $assemblyId in entrance $entranceId")
        // the assembly's notice keeps GA-08's request hash, so a key it took replays as before
        val asked = if (kind == NoticeKind.NOTICE) VoteRequestKeys.hash(assemblyId, by.party, channel.name, request.sentAt, request.recipientCount)
        else VoteRequestKeys.hash(assemblyId, by.party, channel.name, request.sentAt, request.recipientCount, kind.name)
        replayed(entranceId, idempotencyKey, key, asked)?.let { return it }   // decided under the assembly's lock
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val send = NoticeSend(UUID.randomUUID(), entranceId, assemblyId, null, channel.name, request.sentAt, request.recipientCount, by.party, by.loginIssuer, by.loginSubject, now, UUID(0, 0), kind.name)
        val beside = when (kind) {
            NoticeKind.NOTICE -> {
                val posting = assembly.noticePostingId?.let { postings.findById(it).orElse(null) }
                    ?: throw IllegalStateException("the notice is not posted: an electronic send goes beside the posting act, never instead of it (PM-GA-008)")
                sentAfter(request.sentAt, now)
                check(!request.sentAt.isBefore(posting.postedAt)) {
                    "the notice was posted at ${posting.postedAt}: a send before it went instead of the posting, not beside it (PM-GA-008)"
                }
                send.copy(noticePostingId = posting.id)
            }
            else -> {
                val posting = protocols.findByAssemblyId(assemblyId)?.takeIf { it.entranceId == entranceId }
                    ?: throw IllegalStateException("the protocol is not posted: an electronic send goes beside its posting act, never instead of it (PM-SYS-007)")
                sentAfter(request.sentAt, now)
                postedBefore(posting.postedOn, request.sentAt)
                send.copy(protocolPostingId = posting.id)
            }
        }
        return keep(entranceId, idempotencyKey, asked, beside)   // the assembly is not saved: a send moves nothing (PM-SYS-013)
    }

    /** A send of a paper decision's protocol, beside its recorded posting (PM-PMC-018) — by whoever may post that protocol. */
    // Rule: PM-SYS-007
    // Rule: PM-SYS-013
    // Rule: PM-SYS-014
    // Rule: PM-PMC-018
    // Rule: PM-SEC-001
    @Transactional
    fun recordPaper(who: Asking, entranceId: UUID, paperDecisionId: UUID, key: String, request: RecordNoticeSendRequest): NoticeSend {
        val by = acting.actor(who, Action.RECORD_VOTE, entranceId)
        try { acting.actor(who, Action.CONVENE_ASSEMBLY, entranceId) } catch (e: ActRefused) { throw ActRefused(Action.RECORD_VOTE.governedBy) }
        require(request.notice == null || request.notice == NoticeKind.PAPER_PROTOCOL.name) { "a paper decision sends its PAPER_PROTOCOL (PM-PMC-018)" }
        val (idempotencyKey, channel) = asked(key, request)
        paperProtocols.lockDecision(paperDecisionId, entranceId) ?: throw NoSuchElementException("no paper decision $paperDecisionId in entrance $entranceId")
        val asked = VoteRequestKeys.hash(paperDecisionId, by.party, channel.name, request.sentAt, request.recipientCount, NoticeKind.PAPER_PROTOCOL.name)
        replayed(entranceId, idempotencyKey, key, asked)?.let { return it }   // decided under the decision's lock
        val posting = paperProtocols.findByPaperDecisionId(paperDecisionId)
            ?: throw IllegalStateException("the protocol is not posted: an electronic send goes beside its posting act, never instead of it (PM-SYS-007)")
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        sentAfter(request.sentAt, now)
        postedBefore(posting.postedOn, request.sentAt)
        return keep(entranceId, idempotencyKey, asked, NoticeSend(
            UUID.randomUUID(), entranceId, null, null, channel.name, request.sentAt, request.recipientCount, by.party, by.loginIssuer, by.loginSubject, now,
            UUID(0, 0), NoticeKind.PAPER_PROTOCOL.name, paperProtocolPostingId = posting.id,
        ))
    }

    /** The assembly's posting act and the sends beside it — none while the notice is not posted. */
    // Rule: PM-SYS-007
    @Transactional(readOnly = true)
    fun delivery(assembly: Assembly): Pair<NoticePosting, List<NoticeSend>>? =
        assembly.noticePostingId?.let { postings.findById(it).orElse(null) }
            ?.let { it to sends.findByNoticePostingIdOrderBySentAtAscIdAsc(it.id) }

    /**
     * The assembly's send history (PM-PMC-018): every notice it posted — each posting of its notice, a voided one too,
     * then its protocol's — with the sends beside each. For anyone who reads the entrance's assemblies.
     */
    // Rule: PM-PMC-018
    // Rule: PM-SYS-007
    // Rule: PM-SEC-001
    @Transactional(readOnly = true)
    fun history(who: Asking, entranceId: UUID, assemblyId: UUID): List<NoticeDeliveryRecord> {
        reads.require(entranceId, who)
        val assembly = assemblies.findById(assemblyId).filter { it.entranceId == entranceId }
            .orElseThrow { NoSuchElementException("no assembly $assemblyId in entrance $entranceId") }
        val notices = postings.findByAssemblyIdOrderByPostedAtAscIdAsc(assemblyId).map { p ->
            NoticeDeliveryRecord(NoticeKind.NOTICE.name, p.id, LocalDate.parse(toSofiaDate(p.postedAt)), p.postedAt, null, p.convenorPartyId,
                p.id == assembly.noticePostingId, sends.findByNoticePostingIdOrderBySentAtAscIdAsc(p.id).map(::view))
        }
        val protocol = protocols.findByAssemblyId(assemblyId)?.takeIf { it.entranceId == entranceId }?.let { p ->
            NoticeDeliveryRecord(NoticeKind.PROTOCOL.name, p.id, p.postedOn, null, p.place, p.postedBy, true,
                sends.findByProtocolPostingIdOrderBySentAtAscIdAsc(p.id).map(::view))
        }
        return notices + listOfNotNull(protocol)
    }

    /** A paper decision's send history (PM-PMC-018): its protocol's posting and the sends beside it — none while it is not posted. */
    // Rule: PM-PMC-018
    // Rule: PM-SYS-007
    // Rule: PM-SEC-001
    @Transactional(readOnly = true)
    fun paperHistory(who: Asking, entranceId: UUID, paperDecisionId: UUID): List<NoticeDeliveryRecord> {
        reads.require(entranceId, who)
        return listOfNotNull(paperProtocols.findByPaperDecisionId(paperDecisionId)?.takeIf { it.entranceId == entranceId }?.let { p ->
            NoticeDeliveryRecord(NoticeKind.PAPER_PROTOCOL.name, p.id, p.postedOn, null, p.place, p.postedBy, true,
                sends.findByPaperProtocolPostingIdOrderBySentAtAscIdAsc(p.id).map(::view))
        })
    }

    private fun asked(key: String, request: RecordNoticeSendRequest): Pair<IdempotencyKey, NoticeChannel> {
        val idempotencyKey = VoteRequestKeys.keyOf(key)
        val channel = NoticeChannel.entries.firstOrNull { it.name == request.channel }
            ?: throw IllegalArgumentException("a notice is also sent by EMAIL, PORTAL or SMS (PM-GA-008), not by \"${request.channel}\"")
        require(request.recipientCount > 0) { "a send reached somebody: its recipient count is at least one" }
        return idempotencyKey to channel
    }

    private fun replayed(entranceId: UUID, idempotencyKey: IdempotencyKey, key: String, asked: String): NoticeSend? =
        when (val decided = keys.decide(entranceId, idempotencyKey, VoteRequestKeys.RECORD_NOTICE_SEND, asked)) {
            is KeyDecision.Replay -> checkNotNull(sends.findByRequestKeyId(UUID.fromString(decided.resultId))) { "the key's send is kept" }
            KeyDecision.Reused -> throw IdempotencyKeyReused("Idempotency-Key $key was used for another request (PM-SYS-014)")
            KeyDecision.Apply -> null
        }

    private fun sentAfter(sentAt: Instant, now: Instant) = require(!sentAt.isAfter(now)) { "a send recorded is one that has happened, not one to come" }

    /** A protocol's posting is recorded by its day: a send on a Sofia day before it went instead of the posting. */
    private fun postedBefore(postedOn: LocalDate, sentAt: Instant) = check(LocalDate.parse(toSofiaDate(sentAt)) >= postedOn) {
        "the protocol was posted on $postedOn: a send before it went instead of the posting, not beside it (PM-SYS-007)"
    }

    private fun keep(entranceId: UUID, idempotencyKey: IdempotencyKey, asked: String, send: NoticeSend): NoticeSend {
        val made = keys.keep(entranceId, idempotencyKey, VoteRequestKeys.RECORD_NOTICE_SEND, asked)   // kept with the send, in this transaction
        return aggregates.insert(send.copy(requestKeyId = made))
    }
}

/** Electronic sends of an assembly's notice, recorded as evidence beside its posting act (PM-GA-008, PM-SYS-007). */
@RestController
@RequestMapping("/api/assembly/entrances/{entranceId}")
class NoticeSendController(private val sends: NoticeSends, private val who: WhoAsks) {

    // Rule: PM-GA-008
    // Rule: PM-SYS-007
    // Rule: PM-PMC-018
    // Rule: PM-SEC-001
    // Rule: PM-SYS-014
    @PostMapping("/assemblies/{assemblyId}/notice-sends")
    @ResponseStatus(HttpStatus.CREATED)
    fun record(
        @PathVariable entranceId: UUID, @PathVariable assemblyId: UUID, @RequestBody request: RecordNoticeSendRequest,
        @RequestHeader("Idempotency-Key") idempotencyKey: String, signedIn: JwtAuthenticationToken?,
    ): NoticeSendView = sends.record(who.of(signedIn), entranceId, assemblyId, idempotencyKey, request).let(::view)

    // Rule: PM-PMC-018
    // Rule: PM-SYS-007
    // Rule: PM-SEC-001
    @GetMapping("/assemblies/{assemblyId}/notice-deliveries")
    fun history(@PathVariable entranceId: UUID, @PathVariable assemblyId: UUID, signedIn: JwtAuthenticationToken?): List<NoticeDeliveryRecord> =
        sends.history(who.of(signedIn), entranceId, assemblyId)

    // Rule: PM-PMC-018
    // Rule: PM-SYS-007
    // Rule: PM-SEC-001
    // Rule: PM-SYS-014
    @PostMapping("/paper-decisions/{paperDecisionId}/notice-sends")
    @ResponseStatus(HttpStatus.CREATED)
    fun recordPaper(
        @PathVariable entranceId: UUID, @PathVariable paperDecisionId: UUID, @RequestBody request: RecordNoticeSendRequest,
        @RequestHeader("Idempotency-Key") idempotencyKey: String, signedIn: JwtAuthenticationToken?,
    ): NoticeSendView = sends.recordPaper(who.of(signedIn), entranceId, paperDecisionId, idempotencyKey, request).let(::view)

    // Rule: PM-PMC-018
    // Rule: PM-SYS-007
    // Rule: PM-SEC-001
    @GetMapping("/paper-decisions/{paperDecisionId}/notice-deliveries")
    fun paperHistory(@PathVariable entranceId: UUID, @PathVariable paperDecisionId: UUID, signedIn: JwtAuthenticationToken?): List<NoticeDeliveryRecord> =
        sends.paperHistory(who.of(signedIn), entranceId, paperDecisionId)

    @ExceptionHandler(ActRefused::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onRefused(e: ActRefused): Map<String, String> = mapOf("error" to (e.message ?: "not allowed"), "rule" to e.ruleId)

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** An unknown channel, nobody reached, a send to come, a blank Idempotency-Key → 400. */
    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))

    /** No posting act yet, a send before it, or the key used for another request → 409. */
    @ExceptionHandler(IllegalStateException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: IllegalStateException): Map<String, String> = mapOf("error" to (e.message ?: "conflict"))
}

// Rule: PM-SYS-007
internal fun view(s: NoticeSend) = NoticeSendView(s.id, s.channel, s.sentAt, s.recipientCount, s.recordedBy)

// Rule: PM-GA-007
internal fun view(p: NoticePosting) =
    NoticePostingView(p.id, p.postedAt, p.convenorPartyId, p.coSignatoryPartyId, p.photoHash, p.statedScheduledAt, p.statedPlace, checkNotNull(p.statedAgenda))
