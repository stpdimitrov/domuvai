package zues.app.assembly

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * What a passed decision shows of itself and of its announcement, as [GaDecisions.announcement] answers it (Rule:
 * PM-DEBT-004): the enforcement packet under чл. 410 ГПК carries the decision and evidence that it was announced. Read
 * from what assembly recorded, never re-derived; the packet decides what it refuses (DEBT-03b).
 *
 * A decision taken at a sitting answers the agenda item's text, its [tally] as recorded — its absentee merge's, once
 * merged (PM-VOTE-013) — the sitting's day in Sofia and the protocol's posting ([posting]), none until one is entered.
 * A paper decision answers from its recorded protocol: its text, its date and [protocolRef]; it claims no tally, and its
 * [posting] is its protocol's recorded posting (PM-GA-020), none until one is entered. Either answers the term it states
 * as stored with it ([statedTerm], PM-GA-025) — a paper decision's from its latest correction — so a charge it set falls
 * due on that day (PM-DEBT-001).
 */
data class DecisionAnnouncement(
    /** The canonical id (PM-VOTE-013): a sitting decision's own under either of its ids, a paper decision's own. */
    val decisionId: String,
    val text: String,
    /** The day the decision was taken: its sitting's day in Sofia, or its paper protocol's date. */
    val takenOn: LocalDate,
    /** The tally as recorded; none on a paper decision, whose tally is on the paper. */
    val tally: RecordedTally?,
    /** The paper protocol's reference; none on a decision taken at a sitting. */
    val protocolRef: String?,
    /** The recorded act of posting the protocol (PM-GA-020, PM-GA-023); none where none is recorded. */
    val posting: PostingAct?,
    /** The calendar date the decision states as its term (Rule: PM-GA-025); none where it states none. */
    val statedTerm: LocalDate? = null,
)

/**
 * A decision's tally as it was stored — at its close, or at its absentee merge ([merged]) — with the majority it was
 * counted against and the hash of the basis it can be recomputed from (PM-VOTE-016). Ideal parts in percent, exact.
 */
data class RecordedTally(
    val majorityRuleId: String,
    val denominator: String,
    val comparison: String,
    val thresholdPct: BigDecimal,
    val represented: BigDecimal,
    val forParts: BigDecimal,
    val againstParts: BigDecimal,
    val abstainParts: BigDecimal,
    val merged: Boolean,
    val basisHash: String,
)

/**
 * The recorded act of posting a protocol — an assembly's or a paper decision's (PM-GA-020, PM-GA-023): the day, the
 * place — none on a sitting's posting entered before the place was asked — the party who recorded it and when.
 */
data class PostingAct(val postedOn: LocalDate, val place: String?, val recordedBy: UUID, val recordedAt: Instant)
