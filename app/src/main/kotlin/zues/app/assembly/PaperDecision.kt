package zues.app.assembly

import org.springframework.dao.DuplicateKeyException
import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.kernel.IdempotencyKey
import zues.kernel.KeyDecision
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Marks the stated term in a paper record's request hash (PM-GA-025), so a record stating none hashes as before. */
internal const val TERM = "term"

/** Marks the named deciding body in a paper record's request hash (PM-GOV-014), so a record naming none hashes as before. */
internal const val BODY = "body"

/** Marks the record a correction supersedes in its request hash (DEC-02), so a record correcting none hashes as before. */
internal const val SUPERSEDES = "supersedes"

/** A decision to record, as its protocol gives it. Each field may be missing: what is missing is said only to the administrator. */
data class RecordPaperDecision(
    val decisionText: String? = null,
    val protocolDate: LocalDate? = null,
    val protocolRef: String? = null,
    val archiveLocation: String? = null,
    val custodian: String? = null,
    /** The fund spending mark the protocol gives the decision, if any (Rule: PM-FUND-006). */
    val spending: SpendingMark? = null,
    /** The remission mark the protocol gives the decision, if any (Rule: PM-DEBT-010): the units whose debt it remits. */
    val remission: RemissionMark? = null,
    /** The standing authorisation the protocol gives the decision, if any (Rule: PM-VOTE-009): its cap and, where set, its last valid day. */
    val standingAuthorisation: StandingAuthorisation? = null,
    /** The calendar date the protocol states as the decision's term, if it states one (Rule: PM-GA-025). */
    val statedTerm: LocalDate? = null,
    /** The delegation mark the protocol gives the decision, if any (Rule: PM-GOV-010, PM-PMC-004): the ideal parts in favour. */
    val delegation: DelegationMark? = null,
    /** The body whose decision it is, GENERAL_ASSEMBLY or ASSOCIATION (Rule: PM-GOV-014): required where the entrance has both. */
    val decidingBody: String? = null,
    /** The item type the decision states, and the ideal parts in favour where the protocol states them (Rule: PM-FEE-002, PM-FEE-003, PM-VOTE-004). */
    val item: ItemMark? = null,
)

/**
 * A correction of a mis-recorded paper decision (#398): the decision as its protocol gives it, recorded afresh, and why
 * the record it supersedes was wrong. The reason is required.
 */
data class CorrectPaperDecision(
    val reason: String? = null,
    val decision: RecordPaperDecision? = null,
)

/** The record named is superseded already: a record is corrected once, and its correction is corrected in turn (PM-SEC-004). */
class AlreadySuperseded(message: String) : IllegalStateException(message)

/**
 * A decision the general assembly took on paper, transcribed from its protocol (the owner's decision on #396,
 * 2026-10-31). It claims no sitting, tally or majority: those are on the paper, and the paper stays the original. The
 * login is who recorded it — none only with sign-in switched off, when nobody is asking.
 */
@Table("paper_decision")
data class PaperDecision(
    @Id val id: UUID,
    val entranceId: UUID,
    /** Plaintext only on a record not yet sealed (PM-SEC-010); read it through [AssemblyRows.decisionText]. */
    val decisionText: String?,
    val protocolDate: LocalDate,
    val protocolRef: String,
    val archiveLocation: String,
    /** Plaintext only on a record not yet sealed (PM-SEC-010); a record written now holds [custodianSealed]. */
    val custodian: String?,
    val basis: String,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val loginIssuer: String?,
    val loginSubject: String?,
    val recordedAt: Instant,
    /** The keyed request that recorded it (Rule: PM-SYS-014); none on a record made before the write took a key. */
    val requestKeyId: UUID? = null,
    /** The fund spending mark the decision carries (Rule: PM-FUND-006), a [SpendingPurpose]; none where it spends no fund money. */
    val spendingPurpose: String? = null,
    /** The ceiling of that spending in EUR minor units, only where the assembly voted one. */
    val spendingCeilingMinor: Long? = null,
    /** The term the decision states (Rule: PM-GA-025); none where it states none — due the law's days from its posting. */
    val statedTerm: LocalDate? = null,
    /** The ideal parts in favour of delegating to a professional manager (Rule: PM-GOV-010), in percent; none where it delegates nothing. */
    val delegationForParts: BigDecimal? = null,
    /** The law's PM_DELEGATION majority those parts met on the protocol's date (Rule: PM-PMC-004); with the parts, never without. */
    val delegationMajorityRuleId: String? = null,
    /** The body whose decision it is, a [DecidingBody] (Rule: PM-GOV-014); its protocol is that body's. */
    val decidingBody: String = DecidingBody.GENERAL_ASSEMBLY.name,
    /** The record this one corrects (DEC-02); none on a record that corrects nothing. The corrected record is never edited. */
    val supersedes: UUID? = null,
    /** Why the record it supersedes was wrong; with [supersedes], never without. Who and when are this record's own. */
    val correctionReason: String? = null,
    /** The item type the decision states, as an agenda item names it (Rule: PM-FEE-003); none where it states none — unknown. */
    val itemType: String? = null,
    /** The ideal parts in favour, in percent of all of them, where the protocol states them; only with [itemType]. */
    val itemForParts: BigDecimal? = null,
    /** The law's majority for [itemType] on the protocol's date; with the type, never without. */
    val itemMajorityRuleId: String? = null,
    /** The custodian's name sealed under the entrance's key (PM-SEC-010). */
    val custodianSealed: ByteArray? = null,
    /** The text sealed under the entrance's key (PM-SEC-010). */
    val decisionTextSealed: ByteArray? = null,
    /** Why the record it supersedes was wrong, sealed (PM-SEC-010); [correctionReason] is a legacy record's plaintext. */
    val correctionReasonSealed: ByteArray? = null,
)

/**
 * One read that served a paper decision's custodian, a person's name, or this log of those reads, which names persons
 * too (Rule: PM-SEC-004). Insert-only: the table refuses any other write.
 */
@Table("paper_decision_read")
data class PaperDecisionRead(
    @Id val id: UUID,
    val entranceId: UUID,
    val actor: UUID?,
    val loginIssuer: String?,
    val loginSubject: String?,
    val at: Instant,
    val outcome: String,            // PaperDecisionReadOutcome
    val ruleId: String?,
    val readOf: String,             // PaperDecisionReadOf
)

enum class PaperDecisionReadOf {
    /** a paper decision's custodian, served with the list of decisions */
    CUSTODIAN,
    /** this log, read by the manager, the board or the controller */
    LOG,
}

enum class PaperDecisionReadOutcome {
    /** to a reader of the mandates, citing the policy's rule */
    SERVED,
    /** sign-in switched off: given to nobody, and entered so */
    OPEN,
}

interface PaperDecisionRepository : ListCrudRepository<PaperDecision, UUID> {
    fun findByEntranceIdOrderByProtocolDateDescRecordedAtDesc(entranceId: UUID): List<PaperDecision>
    fun findByRequestKeyId(requestKeyId: UUID): PaperDecision?
    fun findBySupersedes(supersedes: UUID): PaperDecision?
}

/** The record that stands for [row]: itself, or the last correction of the chain that supersedes it (DEC-02). */
// Rule: PM-SEC-004
// Rule: PM-FEE-012
internal fun PaperDecisionRepository.latest(row: PaperDecision): PaperDecision = generateSequence(row) { findBySupersedes(it.id) }.last()

/** Of [rows], those no correction among them supersedes, in their order (DEC-02). */
internal fun uncorrected(rows: List<PaperDecision>): List<PaperDecision> = rows.mapNotNull { it.supersedes }.toSet().let { gone -> rows.filterNot { it.id in gone } }

interface PaperDecisionReadRepository : ListCrudRepository<PaperDecisionRead, UUID> {
    fun findByEntranceIdOrderByAtAscIdAsc(entranceId: UUID): List<PaperDecisionRead>
}

/**
 * An entrance's decisions taken on paper. One is recorded only by the deployment's administrator — the policy decides,
 * as at today in Sofia, before anything else is looked at, and a refused caller learns nothing else. With sign-in
 * switched off in so many words nobody is asking, and the record names nobody (the demo seed's way in). Recording is
 * the only write: the table refuses any other (Rule: PM-SEC-004). A record is made under an `Idempotency-Key`
 * (Rule: PM-SYS-014): the same request sent again under the same key — an answer lost, the form sent again — records
 * nothing more and is answered with the record the first one made; the same key for another request or operation is an
 * [IdempotencyKeyReused]. The policy is asked first, so a replay is answered only to whoever may record.
 */
@Service
class PaperDecisions(
    private val aggregates: JdbcAggregateTemplate,
    private val stored: PaperDecisionRepository,
    private val readLog: PaperDecisionReadRepository,
    private val reads: AssemblyReads,
    private val keys: VoteRequestKeys,
    private val remissionMarks: RemissionMarks,
    private val standingMarks: StandingAuthorisations,
    private val clock: Clock,
    private val forms: ManagementForms,
    private val rows: AssemblyRows,
) {
    // Rule: PM-FEE-012
    // Rule: PM-GA-022
    // Rule: PM-DOC-007
    // Rule: PM-SEC-001
    // Rule: PM-SEC-004
    // Rule: PM-SYS-014
    // Rule: PM-FUND-006
    // Rule: PM-DEBT-010
    // Rule: PM-VOTE-009
    // Rule: PM-GA-025
    // Rule: PM-GOV-010
    // Rule: PM-PMC-004
    // Rule: PM-GOV-014
    // Rule: PM-FEE-002
    // Rule: PM-FEE-003
    // Rule: PM-VOTE-004
    @Transactional
    fun record(by: Asking, entranceId: UUID, key: String, request: RecordPaperDecision): PaperDecision = record(by, entranceId, key, request, null, null)

    /**
     * A mis-recorded paper decision corrected by a record that supersedes it (#398), as the administrator records one, under
     * the same policy action and the same `Idempotency-Key` rules. The corrected record is never edited: it stays, read as
     * superseded, and every read that consumers use answers the correction in its place. A record is superseded once — a
     * second correction of it is an [AlreadySuperseded]; its correction is corrected in turn. What was issued on the
     * corrected record stays as issued: nothing is reissued or voided here.
     */
    // Rule: PM-SEC-004
    // Rule: PM-FEE-012
    // Rule: PM-SYS-014
    @Transactional
    fun correct(by: Asking, entranceId: UUID, supersededId: UUID, key: String, request: CorrectPaperDecision): PaperDecision =
        record(by, entranceId, key, request.decision ?: RecordPaperDecision(), supersededId, request.reason)

    private fun record(by: Asking, entranceId: UUID, key: String, request: RecordPaperDecision, supersededId: UUID?, reasonGiven: String?): PaperDecision {
        val decision = reads.decided(entranceId, by, Action.RECORD_PAPER_DECISION)
        if (decision != null && !(decision.allowed && by.login != null)) throw ActRefused(decision.ruleId)
        val idempotencyKey = IdempotencyKey(key)   // a blank key is a 400, said once the policy has been asked
        val reason = supersededId?.let { textOf(reasonGiven, "the reason for the correction") }
        val replaced = supersededId?.let { id -> stored.findById(id).orElse(null)?.takeIf { it.entranceId == entranceId } ?: throw NoSuchElementException("no paper decision $id in entrance $entranceId") }
        val text = textOf(request.decisionText)
        val date = requireNotNull(request.protocolDate) { "the protocol's date is required" }
        require(!date.isAfter(LocalDate.parse(toSofiaDate(clock.instant())))) { "the protocol's date is not in the future" }
        val ref = lineOf(request.protocolRef, "the protocol's reference")
        val location = lineOf(request.archiveLocation, "where the paper original is kept")
        val custodian = lineOf(request.custodian, "who keeps the paper original")
        val body = decidingBody(forms.of(entranceId) ?: throw NoSuchElementException("no entrance $entranceId"), request.decidingBody)
        val spending = request.spending
        val remission = request.remission
        val standing = request.standingAuthorisation?.also { it.requireFrom(date) }   // never lapsing before the protocol's date (PM-VOTE-009)
        val delegation = request.delegation?.met(date)   // the law's delegation majority on the protocol's date, or a 422 and nothing kept (PM-GOV-010)
        val item = request.item?.met(date)
        // a delegation is recorded by its own mark, which judges its majority: no stated type stands in for it, or beside it
        if (item != null && (item.itemType == DELEGATION_ITEM) != (delegation != null))
            throw ItemNotCarried("a delegation is recorded by its delegation mark, and a decision is of one item type (PM-GOV-010)", "PM-GOV-010")
        // a record that carries no mark hashes as before the mark was asked, so its key still replays
        val asked = when {
            standing != null -> VoteRequestKeys.hash(entranceId, by.login?.issuer, by.login?.subject, text, date, ref, location, custodian, spending?.purpose, spending?.ceilingMinor, REMISSION, remission?.hashed(), STANDING, standing.hashed())
            remission != null -> VoteRequestKeys.hash(entranceId, by.login?.issuer, by.login?.subject, text, date, ref, location, custodian, spending?.purpose, spending?.ceilingMinor, REMISSION, remission.hashed())
            spending != null -> VoteRequestKeys.hash(entranceId, by.login?.issuer, by.login?.subject, text, date, ref, location, custodian, spending.purpose, spending.ceilingMinor)
            else -> VoteRequestKeys.hash(entranceId, by.login?.issuer, by.login?.subject, text, date, ref, location, custodian)
        }.let { if (request.statedTerm == null) it else VoteRequestKeys.hash(it, TERM, request.statedTerm) }   // likewise a record that states no term
            .let { if (delegation == null) it else VoteRequestKeys.hash(it, DELEGATION_MARK, delegation.hashed()) }   // and one that delegates nothing
            .let { if (request.decidingBody == null) it else VoteRequestKeys.hash(it, BODY, body.name) }   // and one that names no body
            .let { if (item == null) it else VoteRequestKeys.hash(it, ITEM_MARK, item.itemType, item.hashedParts()) }   // and one that states no item type
            .let { if (replaced == null) it else VoteRequestKeys.hash(it, SUPERSEDES, replaced.id, reason) }   // and one that corrects nothing
        when (val decided = keys.decide(entranceId, idempotencyKey, VoteRequestKeys.RECORD_PAPER_DECISION, asked)) {
            is KeyDecision.Replay -> return checkNotNull(stored.findByRequestKeyId(UUID.fromString(decided.resultId))) { "the key's record is kept" }
            KeyDecision.Reused -> throw IdempotencyKeyReused("Idempotency-Key $key was used for another request (PM-SYS-014)")
            KeyDecision.Apply -> Unit
        }
        if (replaced != null && stored.findBySupersedes(replaced.id) != null) throw AlreadySuperseded(superseded(replaced.id))
        try {
            val made = keys.keep(entranceId, idempotencyKey, VoteRequestKeys.RECORD_PAPER_DECISION, asked)   // kept with the record, in this transaction
            return rows.insert(
                PaperDecision(
                    UUID.randomUUID(), entranceId, text, date, ref, location, custodian, "", "",   // the basis and its hash are the writer's
                    CATALOGUE_VERSION, ENGINE_VERSION, by.login?.issuer, by.login?.subject, clock.instant().truncatedTo(ChronoUnit.MICROS), made,
                    spending?.purpose?.name, spending?.ceilingMinor, request.statedTerm, delegation?.parts, delegation?.majorityRuleId,
                    body.name, replaced?.id, reason, item?.itemType, item?.parts, item?.majorityRuleId,
                ),
            ) { keeper, sealedText -> "paper protocol $ref of $date of the ${body.name}, kept at $location by $keeper\n$sealedText" }.also {
                remissionMarks.keep(remission, paperDecisionId = it.id)   // with the record, never edited (PM-DEBT-010)
                standingMarks.keep(standing, paperDecisionId = it.id)     // with the record, never edited (PM-VOTE-009)
            }
        } catch (e: DuplicateKeyException) {
            // a correction of it recorded at the same moment: the once-only constraint, named whatever language the server speaks
            if (replaced != null && generateSequence<Throwable>(e) { it.cause }.any { it.message.orEmpty().contains("paper_decision_superseded_once") }) throw AlreadySuperseded(superseded(replaced.id))
            throw e
        } catch (e: RuntimeException) {
            // the registry's own tables are not this module's to read: the foreign key — the key's or the record's — says who is missing
            if (missingReference(e) != null) throw NoSuchElementException("no entrance $entranceId")
            throw e
        }
    }

    /**
     * The entrance's records, the latest protocol first, read as an assembly is. Each with its custodian's name only for
     * a reader of the mandates — a person's name, kept to who reads the offices (PM-SEC-002, strictest reading). A record a
     * correction supersedes is left out — its correction stands in its place — unless [withSuperseded] asks for it: then it
     * is read as it was recorded, marked superseded by its correction (DEC-02).
     */
    // Rule: PM-GA-022
    // Rule: PM-DOC-007
    // Rule: PM-SEC-001
    // Rule: PM-SEC-002
    // Rule: PM-SEC-004
    @Transactional
    fun list(by: Asking, entranceId: UUID, withSuperseded: Boolean = false): List<PaperDecisionView> {
        reads.require(entranceId, by)
        val mandates = reads.decided(entranceId, by, Action.READ_MANDATES)
        val namesCustodian = mandates?.allowed != false
        val all = stored.findByEntranceIdOrderByProtocolDateDescRecordedAtDesc(entranceId)
        val correctedBy = all.filter { it.supersedes != null }.associate { it.supersedes!! to it.id }
        val shown = if (withSuperseded) all else uncorrected(all)
        // a name served is entered, in this read's transaction; a name withheld, or no record at all, served no one's name
        if (namesCustodian && shown.isNotEmpty()) aggregates.insert(
            PaperDecisionRead(
                UUID.randomUUID(), entranceId, by.party, by.login?.issuer, by.login?.subject, clock.instant().truncatedTo(ChronoUnit.MICROS),
                if (mandates == null) PaperDecisionReadOutcome.OPEN.name else PaperDecisionReadOutcome.SERVED.name, mandates?.ruleId,
                PaperDecisionReadOf.CUSTODIAN.name,
            ),
        )
        return shown.map { view(it, namesCustodian, correctedBy[it.id]) }
    }

    /** A record as it is read, with the remission mark (PM-DEBT-010) and the standing authorisation (PM-VOTE-009) it carries. */
    fun view(row: PaperDecision, namesCustodian: Boolean, supersededBy: UUID? = null): PaperDecisionView =
        PaperDecisionView.of(
            // Rule: PM-SEC-010 — opened only for a reader who is served the name
            row.copy(
                custodian = row.custodianSealed.takeIf { namesCustodian }?.let { rows.open(row.entranceId, PAPER_DECISION_CUSTODIAN, it, null) } ?: row.custodian,
                decisionText = rows.decisionText(row),
                correctionReason = rows.open(row.entranceId, CORRECTION_REASON, row.correctionReasonSealed, row.correctionReason),
            ),
            namesCustodian, remissionMarks.ofPaper(row.id), standingMarks.ofPaper(row.id), supersededBy,
        )

    /**
     * The entrance's log of who read a paper decision's custodian, oldest first, this read's own entry among it — as the
     * book's access log is exported. The log names persons, so it is read by the manager, the board and the controller
     * only (the owner's Q1a on #497, 2026-11-22), and with sign-in switched off nobody is accountable and it is refused
     * (Q2a). A refused read enters nothing; a served one is entered before the log is read, in the same transaction — a read
     * that fails is rolled back with its entry, having served nothing. Oldest first is by `at`, then `id`, as the book's log.
     */
    // Rule: PM-SEC-001
    // Rule: PM-SEC-002
    // Rule: PM-SEC-004
    // Rule: PM-GOV-008
    @Transactional
    fun reads(by: Asking, entranceId: UUID): List<PaperDecisionReadView> {
        val decision = reads.decided(entranceId, by, Action.READ_PAPER_DECISION_READS)
        if (decision == null || !decision.allowed) throw ActRefused(decision?.ruleId ?: Action.READ_PAPER_DECISION_READS.governedBy)
        aggregates.insert(
            PaperDecisionRead(
                UUID.randomUUID(), entranceId, by.party, by.login?.issuer, by.login?.subject, clock.instant().truncatedTo(ChronoUnit.MICROS),
                PaperDecisionReadOutcome.SERVED.name, decision.ruleId, PaperDecisionReadOf.LOG.name,
            ),
        )
        return readLog.findByEntranceIdOrderByAtAscIdAsc(entranceId).map(PaperDecisionReadView::of)
    }

    /** A line as it is kept: ordinary characters, required. */
    private fun lineOf(given: String?, what: String): String =
        given.orEmpty().filterNot { it.isISOControl() }.trim().also { require(it.isNotEmpty() && it.length <= LINE_MAX) { "$what is required, in at most $LINE_MAX characters" } }

    /** The decision's text as it is kept: its lines stay, nothing else that does not print. */
    private fun textOf(given: String?, what: String = "the decision's text"): String =
        given.orEmpty().filterNot { it.isISOControl() && it != '\n' }.trim().also { require(it.isNotEmpty() && it.length <= TEXT_MAX) { "$what is required, in at most $TEXT_MAX characters" } }

    private fun superseded(id: UUID) = "paper decision $id is superseded already: a record is corrected once, its correction in turn (PM-SEC-004)"

    private companion object {
        const val LINE_MAX = 500
        const val TEXT_MAX = 10_000
    }
}

/** A recorded decision as it is read; [custodian] is none for whoever may not read it. */
data class PaperDecisionView(
    val id: UUID,
    val decisionText: String,
    val protocolDate: LocalDate,
    val protocolRef: String,
    val archiveLocation: String,
    val custodian: String?,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val recordedAt: Instant,
    /** The fund spending mark the decision carries (PM-FUND-006); none where it spends no fund money. */
    val spending: SpendingMark? = null,
    /** The remission mark the decision carries (PM-DEBT-010); none where it remits nothing. */
    val remission: RemissionMark? = null,
    /** The standing authorisation the decision carries (PM-VOTE-009); none where it gives none. */
    val standingAuthorisation: StandingAuthorisation? = null,
    /** The term the decision states (PM-GA-025); none where it states none. */
    val statedTerm: LocalDate? = null,
    /** The delegation mark the decision carries and the majority it met (PM-GOV-010); none where it delegates nothing. */
    val delegation: DelegationMark? = null,
    /** The body whose decision it is, GENERAL_ASSEMBLY or ASSOCIATION (PM-GOV-014). */
    val decidingBody: String,
    /** The record this one corrects, and why that one was wrong (DEC-02); none where it corrects nothing. */
    val supersedes: UUID? = null,
    val correctionReason: String? = null,
    /** The correction that supersedes this record (DEC-02): read only when superseded records are asked for. */
    val supersededBy: UUID? = null,
    /** The item type the decision states (PM-FEE-003); none where it states none. */
    val item: ItemMark? = null,
) {
    companion object {
        fun of(row: PaperDecision, namesCustodian: Boolean, remission: RemissionMark? = null, standing: StandingAuthorisation? = null, supersededBy: UUID? = null) = PaperDecisionView(
            row.id, checkNotNull(row.decisionText), row.protocolDate, row.protocolRef, row.archiveLocation, row.custodian.takeIf { namesCustodian },
            row.basisHash, row.lawVersion, row.engineVersion, row.recordedAt, markOf(row.spendingPurpose, row.spendingCeilingMinor), remission, standing, row.statedTerm,
            delegationOf(row.delegationForParts, row.delegationMajorityRuleId), row.decidingBody, row.supersedes, row.correctionReason, supersededBy,
            itemOf(row.itemType, row.itemForParts, row.itemMajorityRuleId),
        )
    }
}

/** An entry of the log of reads as it is read: who by party and login, never by name — the registry's tables are not this module's. */
data class PaperDecisionReadView(
    val id: UUID,
    val actor: UUID?,
    val loginIssuer: String?,
    val loginSubject: String?,
    val at: Instant,
    val outcome: String,
    val ruleId: String?,
    val readOf: String,
) {
    companion object {
        fun of(row: PaperDecisionRead) = PaperDecisionReadView(row.id, row.actor, row.loginIssuer, row.loginSubject, row.at, row.outcome, row.ruleId, row.readOf)
    }
}
