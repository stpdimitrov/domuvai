package zues.app.assembly

import org.springframework.dao.DuplicateKeyException
import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.jdbc.repository.query.Query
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
import zues.kernel.KeyDecision
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * The day a paper decision's protocol was posted, and the visible, publicly accessible place it was posted at (Rule:
 * PM-GA-020): the notice that the minutes were drawn up, which starts the time to seek annulment — as a sitting's
 * [ProtocolPosting] does. The posting act is the delivery; no electronic message stands for it (Rule: PM-SYS-013).
 * Once per paper decision; never edited.
 */
@Table("paper_protocol_posting")
data class PaperProtocolPosting(
    @Id val id: UUID,
    val entranceId: UUID,
    val paperDecisionId: UUID,
    val postedOn: LocalDate,
    val place: String,
    val postedBy: UUID,
    val loginIssuer: String,
    val loginSubject: String,
    val recordedAt: Instant,
    /** The keyed request that entered it (Rule: PM-SYS-014). */
    val requestKeyId: UUID,
)

interface PaperProtocolPostingRepository : ListCrudRepository<PaperProtocolPosting, UUID> {
    fun findByPaperDecisionId(paperDecisionId: UUID): PaperProtocolPosting?
    fun findByRequestKeyId(requestKeyId: UUID): PaperProtocolPosting?

    /** The paper decision, its row locked until the transaction ends — two postings of it take turns. */
    @Query("SELECT * FROM assembly.paper_decision WHERE id = :id AND entrance_id = :entranceId FOR UPDATE")
    fun lockDecision(id: UUID, entranceId: UUID): PaperDecision?
}

/**
 * Entering the day a paper decision's protocol was posted, and where (PM-GA-020; none, or a blank place, is a
 * [NoticeWithoutPlace], said once the policy has been asked) — the record of the posting act, never an electronic
 * message (PM-SYS-013). Asked of the policy as a sitting's protocol posting is (RECORD_VOTE); a paper decision has no
 * assembly whose runner would narrow that to an office, so the party must also be one the policy lets convene an
 * assembly today (CONVENE_ASSEMBLY: the manager, the board, the controller) — the strictest reading, both refused under
 * RECORD_VOTE's rule. Once, on a day from the protocol's date to today in Sofia. Entered under an `Idempotency-Key`
 * (PM-SYS-014): the same request again stores nothing more and is answered with the posting it first made; the same key
 * for another request or operation is an [IdempotencyKeyReused]. The appeal deadline is [annulmentCloses]: the law's
 * GA_ANNULMENT_DAYS through the one deadline utility, as for a sitting. The posting is the decision's announcement: it
 * opens the decision's execution task in its transaction (PM-GA-025), as a sitting's posting does.
 */
@Service
class PaperProtocolPostings(
    private val acting: Acting,
    private val reads: AssemblyReads,
    private val postings: PaperProtocolPostingRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val keys: VoteRequestKeys,
    private val executions: ExecutionTasks,
    private val clock: Clock,
) {
    // Rule: PM-GA-020
    // Rule: PM-SYS-013
    // Rule: PM-SEC-001
    // Rule: PM-SYS-014
    // Rule: PM-GA-025
    @Transactional
    fun record(who: Asking, entranceId: UUID, paperDecisionId: UUID, key: String, postedOn: LocalDate, place: String?): PaperProtocolPosting {
        val by = acting.actor(who, Action.RECORD_VOTE, entranceId)
        try { acting.actor(who, Action.CONVENE_ASSEMBLY, entranceId) } catch (e: ActRefused) { throw ActRefused(Action.RECORD_VOTE.governedBy) }
        val idempotencyKey = VoteRequestKeys.keyOf(key)   // a blank key is a 400, said once the policy has been asked
        val where = noticePlace(place)                     // so is a posting that names no place
        val decision = postings.lockDecision(paperDecisionId, entranceId)
            ?: throw NoSuchElementException("no paper decision $paperDecisionId in entrance $entranceId")
        val asked = VoteRequestKeys.hash(paperDecisionId, by.party, postedOn, where)
        when (val decided = keys.decide(entranceId, idempotencyKey, VoteRequestKeys.POST_PAPER_PROTOCOL, asked)) {   // decided under the decision's lock
            is KeyDecision.Replay -> return checkNotNull(postings.findByRequestKeyId(UUID.fromString(decided.resultId))) { "the key's posting is kept" }
            KeyDecision.Reused -> throw IdempotencyKeyReused("Idempotency-Key $key was used for another request (PM-SYS-014)")
            KeyDecision.Apply -> Unit
        }
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        check(postedOn in decision.protocolDate..today) { "the protocol is posted from its date, ${decision.protocolDate}, to today, $today" }
        check(postings.findByPaperDecisionId(paperDecisionId) == null) { "the protocol's posting is entered: it is entered once (PM-GA-020)" }
        val made = keys.keep(entranceId, idempotencyKey, VoteRequestKeys.POST_PAPER_PROTOCOL, asked)   // kept with the posting, in this transaction
        return try {
            aggregates.insert(
                PaperProtocolPosting(UUID.randomUUID(), entranceId, paperDecisionId, postedOn, where, by.party, by.loginIssuer, by.loginSubject, clock.instant().truncatedTo(ChronoUnit.MICROS), made),
            ).also { executions.open(it) }   // the announcement: the decision's execution task, in this transaction (PM-GA-025)
        } catch (e: DuplicateKeyException) {
            throw IllegalStateException("the protocol's posting is entered: it is entered once (PM-GA-020)", e)
        }
    }

    /** The posting as entered, for anyone who reads the entrance's assemblies — the notice is posted publicly. None entered, or another entrance's: a 404. */
    // Rule: PM-GA-020
    // Rule: PM-SEC-001
    @Transactional(readOnly = true)
    fun read(who: Asking, entranceId: UUID, paperDecisionId: UUID): PaperProtocolPosting {
        reads.require(entranceId, who)
        return postings.findByPaperDecisionId(paperDecisionId)?.takeIf { it.entranceId == entranceId }
            ?: throw NoSuchElementException("no protocol posting is entered for paper decision $paperDecisionId in entrance $entranceId")
    }
}

/**
 * The posting of a paper decision's protocol (PM-GA-020): entered once by the manager, the board or the controller,
 * answered with the last day to seek annulment; read back by anyone who reads the entrance's assemblies.
 */
@RestController
@RequestMapping("/api/assembly/entrances/{entranceId}/paper-decisions/{paperDecisionId}/protocol-posting")
class PaperProtocolPostingController(private val postings: PaperProtocolPostings, private val who: WhoAsks) {

    // Rule: PM-GA-020
    // Rule: PM-SYS-013
    // Rule: PM-SEC-001
    // Rule: PM-SYS-014
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun record(
        @PathVariable entranceId: UUID, @PathVariable paperDecisionId: UUID, @RequestBody request: PostProtocol,
        @RequestHeader("Idempotency-Key") idempotencyKey: String, signedIn: JwtAuthenticationToken?,
    ): ProtocolPostingView = view(postings.record(who.of(signedIn), entranceId, paperDecisionId, idempotencyKey, request.postedOn, request.place))

    // Rule: PM-GA-020
    // Rule: PM-SEC-001
    @GetMapping
    fun read(@PathVariable entranceId: UUID, @PathVariable paperDecisionId: UUID, signedIn: JwtAuthenticationToken?): ProtocolPostingView =
        view(postings.read(who.of(signedIn), entranceId, paperDecisionId))

    // Rule: PM-GA-020
    private fun view(posting: PaperProtocolPosting) =
        ProtocolPostingView(posting.id, posting.postedOn, posting.place, annulmentCloses(posting.postedOn.toString()))

    @ExceptionHandler(ActRefused::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onRefused(e: ActRefused): Map<String, String> = mapOf("error" to (e.message ?: "not allowed"), "rule" to e.ruleId)

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** A day outside the protocol's date to today, or already entered → 409. */
    @ExceptionHandler(IllegalStateException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: IllegalStateException): Map<String, String> = mapOf("error" to (e.message ?: "conflict"))

    /** The Idempotency-Key was used for another request (PM-SYS-014) → 409. */
    @ExceptionHandler(IdempotencyKeyReused::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onReused(e: IdempotencyKeyReused): Map<String, String> = mapOf("error" to (e.message ?: "conflict"))

    /** A blank Idempotency-Key → 400 (PM-SYS-014). */
    @ExceptionHandler(BlankIdempotencyKey::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: BlankIdempotencyKey): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))

    /** A posting that names no place → 400, naming the rule (PM-GA-020). */
    @ExceptionHandler(NoticeWithoutPlace::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onNoPlace(e: NoticeWithoutPlace): Map<String, String> = mapOf("error" to (e.message ?: "no place"), "rule" to "PM-GA-020")
}
