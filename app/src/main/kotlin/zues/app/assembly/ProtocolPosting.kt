package zues.app.assembly

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.kernel.CivilDate
import zues.kernel.KeyDecision
import zues.kernel.toSofiaDate
import zues.law.numberOn
import zues.law.statutoryDeadline
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * The day an assembly's protocol was posted under чл. 16 ал. 7 (Rule: PM-GA-023): the owners received its decisions
 * that day, and the time to seek their annulment runs from it. The posting is also the notice that the minutes were
 * drawn up, and [place] is the visible, publicly accessible place it was posted at (Rule: PM-GA-020) — none on a posting
 * entered before the place was asked. Once per assembly; never edited.
 */
@Table("protocol_posting")
data class ProtocolPosting(
    @Id val id: UUID,
    val entranceId: UUID,
    val assemblyId: UUID,
    val postedOn: LocalDate,
    val postedBy: UUID,
    val loginIssuer: String,
    val loginSubject: String,
    val recordedAt: Instant,
    /** The keyed request that entered it (Rule: PM-SYS-014); none on a posting entered before the write took a key. */
    val requestKeyId: UUID? = null,
    /** Where the notice was posted (PM-GA-020); none on a posting entered before the place was asked. */
    val place: String? = null,
)

/** A posting that does not name the place its notice was posted at: a 400 naming PM-GA-020. */
class NoticeWithoutPlace(message: String) : IllegalArgumentException(message)

/** The place a new posting names, trimmed; none, or only blanks, is a [NoticeWithoutPlace]. */
// Rule: PM-GA-020
fun noticePlace(place: String?): String =
    place?.trim()?.takeIf { it.isNotEmpty() }
        ?: throw NoticeWithoutPlace("the notice that the minutes were drawn up is posted at a visible, publicly accessible place: name it (PM-GA-020)")

/**
 * The last day an owner may seek annulment of the assembly's decisions, counted from the day the notice was posted
 * ([postedOn], its Sofia day): the law's GA_ANNULMENT_DAYS, in force on that day, through the one deadline utility.
 */
// Rule: PM-GA-020
// Rule: PM-GA-023
// Rule: PM-SYS-005
fun annulmentCloses(postedOn: CivilDate): CivilDate =
    statutoryDeadline(postedOn, numberOn("GA_ANNULMENT_DAYS", postedOn).toInt(), postedOn)

interface ProtocolPostingRepository : ListCrudRepository<ProtocolPosting, UUID> {
    fun findByAssemblyId(assemblyId: UUID): ProtocolPosting?
    fun findByRequestKeyId(requestKeyId: UUID): ProtocolPosting?
}

/**
 * Where a decision stands on [today]: PROVISIONAL while absent owners may still vote — the 7 days after its sitting
 * (PM-VOTE-013, PM-GA-017) — or while an owner may still seek its annulment — the 30 days after the protocol was
 * posted (PM-GA-023); FINAL from the day after both closed. A protocol is posted no earlier than its sitting, so the
 * time to seek annulment always outlasts the absentee window. A protocol not yet posted starts no countdown: the decision stays PROVISIONAL. Each window's last day is the one deadline utility's (PM-SYS-005), under the law in
 * force on the day of the decision. The decision's day is its sitting's: an item is closed on the sitting's day only.
 * An item tagged for absentee ballots ([eligible]) is FINAL only once they are merged ([mergedOn], after day 7): on the
 * later of the day after the 30 days and the merge's day (the owner's, 2026-10-25); unmerged, it has no final day.
 */
data class Standing(val status: String, val absenteeCloses: CivilDate, val annulmentCloses: CivilDate?, val finalOn: CivilDate?)

// Rule: PM-VOTE-013
// Rule: PM-GA-017
// Rule: PM-GA-023
fun standing(decidedOn: CivilDate, protocolPostedOn: CivilDate?, today: CivilDate, eligible: Boolean = false, mergedOn: CivilDate? = null): Standing {
    require(protocolPostedOn == null || protocolPostedOn >= decidedOn) { "a protocol is posted no earlier than its sitting, $decidedOn" }
    val absentee = statutoryDeadline(decidedOn, numberOn("GA_ABSENTEE_DAYS", decidedOn).toInt(), decidedOn)
    require(mergedOn == null || (eligible && mergedOn > absentee)) { "absentee ballots are merged on an eligible item, after day 7, $absentee" }
    val annulment = protocolPostedOn?.let { statutoryDeadline(it, numberOn("GA_ANNULMENT_DAYS", decidedOn).toInt(), decidedOn) }
    val afterAnnulment = annulment?.let { LocalDate.parse(it).plusDays(1).toString() }
    val finalOn = if (!eligible) afterAnnulment else afterAnnulment?.let { after -> mergedOn?.let { maxOf(after, it) } }
    return Standing(if (finalOn != null && today >= finalOn) "FINAL" else "PROVISIONAL", absentee, annulment, finalOn)
}

/**
 * Entering the day the protocol was posted, and where — by whoever runs the assembly, as they record its votes
 * (RECORD_VOTE), once, for an assembly whose sitting opened, on a day from that sitting's to today, at a place named
 * (PM-GA-020; none, or a blank one, is a [NoticeWithoutPlace], said once the policy has been asked). Entered under an `Idempotency-Key`
 * (PM-SYS-014): the same request under the same key stores nothing more and is answered with the posting it first made;
 * the same key for another request or operation is an [IdempotencyKeyReused]. Posting it announces the decisions: each
 * adopted one gets its execution task (PM-GA-025) — a replay, answered with the first posting, opens none.
 */
@Service
class ProtocolPostingService(
    private val acts: AssemblyActs,
    private val assemblies: AssemblyRepository,
    private val sittings: SittingRepository,
    private val postings: ProtocolPostingRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val keys: VoteRequestKeys,
    private val executions: ExecutionTasks,
    private val clock: Clock,
    private val reads: AssemblyReads,
) {
    /**
     * The posting as entered, for anyone who reads the entrance's assemblies — the notice is posted publicly — asked
     * before anything is read. A protocol not yet posted, or an assembly not of this entrance, is a 404.
     */
    // Rule: PM-GA-020
    // Rule: PM-GA-023
    // Rule: PM-SEC-001
    @Transactional(readOnly = true)
    fun read(who: Asking, entranceId: UUID, assemblyId: UUID): ProtocolPosting {
        reads.require(entranceId, who)
        return postings.findByAssemblyId(assemblyId)?.takeIf { it.entranceId == entranceId }
            ?: throw NoSuchElementException("no protocol posting is entered for assembly $assemblyId in entrance $entranceId")
    }

    // Rule: PM-GA-020
    // Rule: PM-GA-025
    // Rule: PM-GA-023
    // Rule: PM-SEC-001
    // Rule: PM-SYS-014
    @Transactional
    fun record(who: Asking, entranceId: UUID, assemblyId: UUID, key: String, postedOn: LocalDate, place: String?): ProtocolPosting {
        val by = acts.runBy(who, entranceId, assemblyId, Action.RECORD_VOTE)
        val idempotencyKey = VoteRequestKeys.keyOf(key)   // a blank key is a 400, said once the policy has been asked
        val where = noticePlace(place)                     // so is a posting that names no place
        assemblies.lock(assemblyId, entranceId) ?: throw NoSuchElementException("no assembly $assemblyId in entrance $entranceId")
        val asked = VoteRequestKeys.hash(assemblyId, by.party, postedOn, where)
        when (val decided = keys.decide(entranceId, idempotencyKey, VoteRequestKeys.POST_PROTOCOL, asked)) {   // decided under the assembly's lock
            is KeyDecision.Replay -> return checkNotNull(postings.findByRequestKeyId(UUID.fromString(decided.resultId))) { "the key's posting is kept" }
            KeyDecision.Reused -> throw IdempotencyKeyReused("Idempotency-Key $key was used for another request (PM-SYS-014)")
            KeyDecision.Apply -> Unit
        }
        val sitting = sittings.findByAssemblyIdOrderBySessionNo(assemblyId).singleOrNull { it.quorumMet }
            ?: throw IllegalStateException("no sitting of this assembly opened: it has no protocol to post")
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        check(postedOn in sitting.weighedOn..today) { "the protocol is posted from the sitting's day, ${sitting.weighedOn}, to today, $today" }
        check(postings.findByAssemblyId(assemblyId) == null) { "the protocol's posting is entered: it is entered once (PM-GA-023)" }
        val made = keys.keep(entranceId, idempotencyKey, VoteRequestKeys.POST_PROTOCOL, asked)   // kept with the posting, in this transaction
        val posting = aggregates.insert(
            ProtocolPosting(UUID.randomUUID(), entranceId, assemblyId, postedOn, by.party, by.loginIssuer, by.loginSubject, clock.instant().truncatedTo(ChronoUnit.MICROS), made, where),
        )
        executions.open(posting)   // the announcement: each adopted decision's execution task, in this transaction (PM-GA-025)
        return posting
    }
}
