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
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.WhoAsks
import zues.app.policy.Asking
import zues.kernel.KeyDecision
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** The convenience channels a notice is also sent through (Rule: PM-GA-008). None of them is the notice's delivery (PM-SYS-013). */
enum class NoticeChannel { EMAIL, PORTAL, SMS }

/**
 * An electronic send of an assembly's notice, recorded beside the posting act it accompanies (Rules: PM-GA-008, PM-SYS-007):
 * the channel, when it went, to how many, and who recorded it. Delivery evidence only — the posting act is the delivery,
 * and a send never changes the assembly's state. Append-only.
 */
@Table("notice_send")
data class NoticeSend(
    @Id val id: UUID,
    val entranceId: UUID,
    val assemblyId: UUID,
    val noticePostingId: UUID,
    val channel: String,
    val sentAt: Instant,
    val recipientCount: Int,
    val recordedBy: UUID,
    val loginIssuer: String,
    val loginSubject: String,
    val recordedAt: Instant,
    /** The keyed request that entered it (Rule: PM-SYS-014). */
    val requestKeyId: UUID,
)

interface NoticeSendRepository : ListCrudRepository<NoticeSend, UUID> {
    fun findByRequestKeyId(requestKeyId: UUID): NoticeSend?
    fun findByNoticePostingIdOrderBySentAtAscIdAsc(noticePostingId: UUID): List<NoticeSend>
}

data class RecordNoticeSendRequest(val channel: String, val sentAt: Instant, val recipientCount: Int)

data class NoticeSendView(val id: UUID, val channel: String, val sentAt: Instant, val recipientCount: Int, val recordedBy: UUID)

/** How the notice reached the entrance: the posting act first — the delivery — and the electronic sends beside it as evidence. */
data class NoticeDeliveryView(val posting: NoticePostingView, val electronicSends: List<NoticeSendView>)

/**
 * Recording an electronic send of the notice (PM-GA-008): only once the notice's posting act exists, by whoever may
 * record that act — the one running the assembly (the same policy line, no new one). A send with no posting act is a
 * 409 and the assembly stays `DRAFT`; a send never moves the assembly (PM-SYS-013). Under an `Idempotency-Key`
 * (PM-SYS-014): the same request again stores nothing more and is answered with the send it first made.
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
) {
    // Rule: PM-GA-008
    // Rule: PM-SYS-007
    // Rule: PM-SEC-001
    @Transactional
    fun record(who: Asking, entranceId: UUID, assemblyId: UUID, key: String, request: RecordNoticeSendRequest): NoticeSend =
        recordAs(acts.runner(who, entranceId, assemblyId), entranceId, assemblyId, key, request)

    // Rule: PM-GA-008
    // Rule: PM-SYS-007
    // Rule: PM-SYS-013
    // Rule: PM-SYS-014
    @Transactional
    fun recordAs(by: Actor, entranceId: UUID, assemblyId: UUID, key: String, request: RecordNoticeSendRequest): NoticeSend {
        val idempotencyKey = VoteRequestKeys.keyOf(key)
        val channel = NoticeChannel.entries.firstOrNull { it.name == request.channel }
            ?: throw IllegalArgumentException("a notice is also sent by EMAIL, PORTAL or SMS (PM-GA-008), not by \"${request.channel}\"")
        require(request.recipientCount > 0) { "a send reached somebody: its recipient count is at least one" }
        val assembly = assemblies.lock(assemblyId, entranceId) ?: throw NoSuchElementException("no assembly $assemblyId in entrance $entranceId")
        val asked = VoteRequestKeys.hash(assemblyId, by.party, channel.name, request.sentAt, request.recipientCount)
        when (val decided = keys.decide(entranceId, idempotencyKey, VoteRequestKeys.RECORD_NOTICE_SEND, asked)) {   // decided under the assembly's lock
            is KeyDecision.Replay -> return checkNotNull(sends.findByRequestKeyId(UUID.fromString(decided.resultId))) { "the key's send is kept" }
            KeyDecision.Reused -> throw IdempotencyKeyReused("Idempotency-Key $key was used for another request (PM-SYS-014)")
            KeyDecision.Apply -> Unit
        }
        val posting = assembly.noticePostingId?.let { postings.findById(it).orElse(null) }
            ?: throw IllegalStateException("the notice is not posted: an electronic send goes beside the posting act, never instead of it (PM-GA-008)")
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        require(!request.sentAt.isAfter(now)) { "a send recorded is one that has happened, not one to come" }
        check(!request.sentAt.isBefore(posting.postedAt)) {
            "the notice was posted at ${posting.postedAt}: a send before it went instead of the posting, not beside it (PM-GA-008)"
        }
        val made = keys.keep(entranceId, idempotencyKey, VoteRequestKeys.RECORD_NOTICE_SEND, asked)   // kept with the send, in this transaction
        return aggregates.insert(
            NoticeSend(UUID.randomUUID(), entranceId, assemblyId, posting.id, channel.name, request.sentAt, request.recipientCount, by.party, by.loginIssuer, by.loginSubject, now, made),
        )   // the assembly is not saved: a send moves nothing (PM-SYS-013)
    }

    /** The assembly's posting act and the sends beside it — none while the notice is not posted. */
    // Rule: PM-SYS-007
    @Transactional(readOnly = true)
    fun delivery(assembly: Assembly): Pair<NoticePosting, List<NoticeSend>>? =
        assembly.noticePostingId?.let { postings.findById(it).orElse(null) }
            ?.let { it to sends.findByNoticePostingIdOrderBySentAtAscIdAsc(it.id) }
}

/** Electronic sends of an assembly's notice, recorded as evidence beside its posting act (PM-GA-008, PM-SYS-007). */
@RestController
@RequestMapping("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/notice-sends")
class NoticeSendController(private val sends: NoticeSends, private val who: WhoAsks) {

    // Rule: PM-GA-008
    // Rule: PM-SYS-007
    // Rule: PM-SEC-001
    // Rule: PM-SYS-014
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun record(
        @PathVariable entranceId: UUID, @PathVariable assemblyId: UUID, @RequestBody request: RecordNoticeSendRequest,
        @RequestHeader("Idempotency-Key") idempotencyKey: String, signedIn: JwtAuthenticationToken?,
    ): NoticeSendView = sends.record(who.of(signedIn), entranceId, assemblyId, idempotencyKey, request).let(::view)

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
    NoticePostingView(p.id, p.postedAt, p.convenorPartyId, p.coSignatoryPartyId, p.photoHash, p.statedScheduledAt, p.statedPlace, p.statedAgenda)
