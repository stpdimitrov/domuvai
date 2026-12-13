package zues.app.assembly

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
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Marks the stated term in a paper record's request hash (PM-GA-025), so a record stating none hashes as before. */
internal const val TERM = "term"

/** Marks the named deciding body in a paper record's request hash (PM-GOV-014), so a record naming none hashes as before. */
internal const val BODY = "body"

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
)

/**
 * A decision the general assembly took on paper, transcribed from its protocol (the owner's decision on #396,
 * 2026-10-31). It claims no sitting, tally or majority: those are on the paper, and the paper stays the original. The
 * login is who recorded it — none only with sign-in switched off, when nobody is asking.
 */
@Table("paper_decision")
data class PaperDecision(
    @Id val id: UUID,
    val entranceId: UUID,
    val decisionText: String,
    val protocolDate: LocalDate,
    val protocolRef: String,
    val archiveLocation: String,
    val custodian: String,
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
}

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
    @Transactional
    fun record(by: Asking, entranceId: UUID, key: String, request: RecordPaperDecision): PaperDecision {
        val decision = reads.decided(entranceId, by, Action.RECORD_PAPER_DECISION)
        if (decision != null && !(decision.allowed && by.login != null)) throw ActRefused(decision.ruleId)
        val idempotencyKey = IdempotencyKey(key)   // a blank key is a 400, said once the policy has been asked
        val text = textOf(request.decisionText)
        val date = requireNotNull(request.protocolDate) { "the protocol's date is required" }
        require(!date.isAfter(LocalDate.parse(toSofiaDate(clock.instant())))) { "the protocol's date is not in the future" }
        val ref = lineOf(request.protocolRef, "the protocol's reference")
        val location = lineOf(request.archiveLocation, "where the paper original is kept")
        val custodian = lineOf(request.custodian, "who keeps the paper original")
        val body = decidingBody(forms.of(entranceId) ?: throw NoSuchElementException("no entrance $entranceId"), request.decidingBody)
        val basis = "paper protocol $ref of $date of the ${body.name}, kept at $location by $custodian\n$text"
        val hash = MessageDigest.getInstance("SHA-256").digest(basis.toByteArray()).joinToString("") { "%02x".format(it) }
        val spending = request.spending
        val remission = request.remission
        val standing = request.standingAuthorisation?.also { it.requireFrom(date) }   // never lapsing before the protocol's date (PM-VOTE-009)
        val delegation = request.delegation?.met(date)   // the law's delegation majority on the protocol's date, or a 422 and nothing kept (PM-GOV-010)
        // a record that carries no mark hashes as before the mark was asked, so its key still replays
        val asked = when {
            standing != null -> VoteRequestKeys.hash(entranceId, by.login?.issuer, by.login?.subject, text, date, ref, location, custodian, spending?.purpose, spending?.ceilingMinor, REMISSION, remission?.hashed(), STANDING, standing.hashed())
            remission != null -> VoteRequestKeys.hash(entranceId, by.login?.issuer, by.login?.subject, text, date, ref, location, custodian, spending?.purpose, spending?.ceilingMinor, REMISSION, remission.hashed())
            spending != null -> VoteRequestKeys.hash(entranceId, by.login?.issuer, by.login?.subject, text, date, ref, location, custodian, spending.purpose, spending.ceilingMinor)
            else -> VoteRequestKeys.hash(entranceId, by.login?.issuer, by.login?.subject, text, date, ref, location, custodian)
        }.let { if (request.statedTerm == null) it else VoteRequestKeys.hash(it, TERM, request.statedTerm) }   // likewise a record that states no term
            .let { if (delegation == null) it else VoteRequestKeys.hash(it, DELEGATION_MARK, delegation.hashed()) }   // and one that delegates nothing
            .let { if (request.decidingBody == null) it else VoteRequestKeys.hash(it, BODY, body.name) }   // and one that names no body
        when (val decided = keys.decide(entranceId, idempotencyKey, VoteRequestKeys.RECORD_PAPER_DECISION, asked)) {
            is KeyDecision.Replay -> return checkNotNull(stored.findByRequestKeyId(UUID.fromString(decided.resultId))) { "the key's record is kept" }
            KeyDecision.Reused -> throw IdempotencyKeyReused("Idempotency-Key $key was used for another request (PM-SYS-014)")
            KeyDecision.Apply -> Unit
        }
        try {
            val made = keys.keep(entranceId, idempotencyKey, VoteRequestKeys.RECORD_PAPER_DECISION, asked)   // kept with the record, in this transaction
            return aggregates.insert(
                PaperDecision(
                    UUID.randomUUID(), entranceId, text, date, ref, location, custodian, basis, hash,
                    CATALOGUE_VERSION, ENGINE_VERSION, by.login?.issuer, by.login?.subject, clock.instant().truncatedTo(ChronoUnit.MICROS), made,
                    spending?.purpose?.name, spending?.ceilingMinor, request.statedTerm, delegation?.parts, delegation?.majorityRuleId,
                    body.name,
                ),
            ).also {
                remissionMarks.keep(remission, paperDecisionId = it.id)   // with the record, never edited (PM-DEBT-010)
                standingMarks.keep(standing, paperDecisionId = it.id)     // with the record, never edited (PM-VOTE-009)
            }
        } catch (e: RuntimeException) {
            // the registry's own tables are not this module's to read: the foreign key — the key's or the record's — says who is missing
            if (missingReference(e) != null) throw NoSuchElementException("no entrance $entranceId")
            throw e
        }
    }

    /**
     * The entrance's records, the latest protocol first, read as an assembly is. Each with its custodian's name only for
     * a reader of the mandates — a person's name, kept to who reads the offices (PM-SEC-002, strictest reading).
     */
    // Rule: PM-GA-022
    // Rule: PM-DOC-007
    // Rule: PM-SEC-001
    // Rule: PM-SEC-002
    // Rule: PM-SEC-004
    @Transactional
    fun list(by: Asking, entranceId: UUID): List<PaperDecisionView> {
        reads.require(entranceId, by)
        val mandates = reads.decided(entranceId, by, Action.READ_MANDATES)
        val namesCustodian = mandates?.allowed != false
        val rows = stored.findByEntranceIdOrderByProtocolDateDescRecordedAtDesc(entranceId)
        // a name served is entered, in this read's transaction; a name withheld, or no record at all, served no one's name
        if (namesCustodian && rows.isNotEmpty()) aggregates.insert(
            PaperDecisionRead(
                UUID.randomUUID(), entranceId, by.party, by.login?.issuer, by.login?.subject, clock.instant().truncatedTo(ChronoUnit.MICROS),
                if (mandates == null) PaperDecisionReadOutcome.OPEN.name else PaperDecisionReadOutcome.SERVED.name, mandates?.ruleId,
                PaperDecisionReadOf.CUSTODIAN.name,
            ),
        )
        return rows.map { view(it, namesCustodian) }
    }

    /** A record as it is read, with the remission mark (PM-DEBT-010) and the standing authorisation (PM-VOTE-009) it carries. */
    fun view(row: PaperDecision, namesCustodian: Boolean): PaperDecisionView =
        PaperDecisionView.of(row, namesCustodian, remissionMarks.ofPaper(row.id), standingMarks.ofPaper(row.id))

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
    private fun textOf(given: String?): String =
        given.orEmpty().filterNot { it.isISOControl() && it != '\n' }.trim().also { require(it.isNotEmpty() && it.length <= TEXT_MAX) { "the decision's text is required, in at most $TEXT_MAX characters" } }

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
) {
    companion object {
        fun of(row: PaperDecision, namesCustodian: Boolean, remission: RemissionMark? = null, standing: StandingAuthorisation? = null) = PaperDecisionView(
            row.id, row.decisionText, row.protocolDate, row.protocolRef, row.archiveLocation, row.custodian.takeIf { namesCustodian },
            row.basisHash, row.lawVersion, row.engineVersion, row.recordedAt, markOf(row.spendingPurpose, row.spendingCeilingMinor), remission, standing, row.statedTerm,
            delegationOf(row.delegationForParts, row.delegationMajorityRuleId), row.decidingBody,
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
