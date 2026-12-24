package zues.app.identity_org

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import zues.law.LegalDate
import zues.law.numberOn
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/**
 * A remuneration the GA set, as its decision gives it (PM-GOV-015): EUR minor units per period, and the decision.
 * Each field may be missing: what is missing is said only to whoever may record.
 */
data class SetRemuneration(val amountMinor: Long? = null, val period: RemunerationPeriod? = null, val decisionRef: String? = null)

/**
 * A mandate to record, as the protocol gives it. Each field may be missing: what is missing is said only to whoever may
 * record. [chair] — the protocol names this board member the chair of the management board (PM-FUND-004); unmarked if absent.
 * [remuneration] — what the GA set for the office (PM-GOV-015); "not set" if absent.
 */
data class RecordMandate(
    val body: String? = null,
    val partyId: UUID? = null,
    val validFrom: LocalDate? = null,
    val validTo: LocalDate? = null,
    val protocolRef: String? = null,
    val chair: Boolean? = null,
    val remuneration: SetRemuneration? = null,
    /**
     * The firm's own mandate (`PMC`) only: the id of the GA decision that delegated the executive powers to the firm
     * (Rule: PM-GOV-010, PM-PMC-004) — a passed decision of the delegation item in this entrance. Required for it.
     */
    val delegationDecisionId: String? = null,
)

/**
 * A management board elected as one act, as the protocol gives it (PM-GOV-003): every member, the one of them who chairs
 * it (PM-FUND-004; nobody marked if absent), one first day, one last, one protocol, and the remuneration the GA set for
 * each member (PM-GOV-015; "not set" if absent). Each field may be missing: what is
 * missing is said only to whoever may record.
 */
data class ElectBoard(
    val members: List<UUID?>? = null,
    val chair: UUID? = null,
    val validFrom: LocalDate? = null,
    val validTo: LocalDate? = null,
    val protocolRef: String? = null,
    val remuneration: SetRemuneration? = null,
)

/** The board's mandates, one per member in the order the protocol names them, and the mandates the board succeeded. */
data class BoardElected(val mandateIds: List<UUID>, val succeeded: List<UUID>)

/**
 * The mandate recorded, and the mandates it succeeded — each ended on the day this one starts. [warnings]: what a rule
 * that SHOULD holds says of the mandate recorded anyway — the firm's contract past its cap (PM-PMC-006); none otherwise.
 */
data class MandateRecorded(val mandateId: UUID, val succeeded: List<UUID>, val warnings: List<LegalWarning> = emptyList())

/** The day a mandate was recorded as ended. */
data class MandateEnded(val mandateId: UUID, val on: LocalDate)

/** What the administrator's request came to: done, or the rule that refuses whoever asked. A refusal is an answer — its entry is kept. */
sealed interface MandateAnswer<out T> {
    data class Done<T>(val value: T) : MandateAnswer<T>
    data class Refused(val ruleId: String) : MandateAnswer<Nothing>
}

/** The mandate has an end already: the day is recorded once and not moved, so what was true of a past day stays true. */
class MandateAlreadyEnded(message: String) : RuntimeException(message)

/** The mandate would stand beside or behind one already recorded for the same office: a successor is recorded after what it succeeds. */
class MandateOutOfOrder(message: String) : RuntimeException(message)

/** The entrance has a chair of the board on one of the days the new chair would be in force: there is one chair at a time. */
class MandateChairTaken(message: String) : RuntimeException(message)

/** The party holds no title in the entrance on the mandate's first day: only an owner or a user sits on the board or the control board. */
class MandateHolderUntitled(message: String) : RuntimeException(message)

/** The board elected has an even number of members, or fewer than the law's minimum on its first day: none of it is recorded. */
class BoardSizeUnlawful(message: String) : RuntimeException(message)

/**
 * The firm's mandate cites no decision, or one that is not a passed decision of the delegation item in this entrance:
 * delegation to a professional manager rests on that decision (Rule: PM-PMC-004), and nothing is stored without it.
 */
class DelegationNotDecided(message: String) : RuntimeException(message)

/** A protocol reference is a line, as the table has it. */
const val PROTOCOL_REF_MAX = 500

/**
 * This module's own table of mandates, written. Reading which count on a date is [MandateRoles]'. [MandateAdministration]
 * is its only caller: what a mandate must satisfy — the law's term among it — is checked there and nowhere else.
 */
@Repository
class MandateStore(private val jdbc: JdbcClient) {

    /** Adds a mandate. The table's own word on it — an unregistered entrance or party — comes back as the exception it raised. */
    // Rule: PM-GOV-015
    fun add(id: UUID, entranceId: UUID, body: String, partyId: UUID, validFrom: LocalDate, validTo: LocalDate, protocolRef: String, chair: Boolean, remuneration: Remuneration? = null) {
        jdbc.sql(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref, chair, " +
                "remuneration_minor, remuneration_currency, remuneration_period, remuneration_decision_ref) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ).params(
            id, entranceId, body, partyId, validFrom, validTo, protocolRef, chair,
            remuneration?.amountMinor, remuneration?.currency, remuneration?.period?.name, remuneration?.decisionRef,
        ).update()
    }

    /**
     * Every mandate of the entrance, past ones among them, oldest first: which count on a date, and which one succeeds
     * which, are [Mandate]'s to say, in one place — no query here repeats either.
     */
    // Rule: PM-GOV-015
    // Rule: PM-REG-003
    fun ofEntrance(entranceId: UUID): List<Mandate> =
        jdbc.sql(
            "SELECT id, entrance_id, body, party_id, valid_from, valid_to, succeeded_at, chair, remuneration_minor, remuneration_period, remuneration_decision_ref, protocol_ref " +
                "FROM identity_org.management_mandate WHERE entrance_id = ? ORDER BY valid_from, id",
        )
            .param(entranceId)
            .query { rs, _ ->
                Mandate(
                    rs.getObject("id", UUID::class.java), rs.getObject("entrance_id", UUID::class.java), rs.getString("body"), rs.getObject("party_id", UUID::class.java),
                    rs.getObject("valid_from", LocalDate::class.java), rs.getObject("valid_to", LocalDate::class.java),
                    rs.getObject("succeeded_at", LocalDate::class.java), rs.getBoolean("chair"),
                    rs.getBigDecimal("remuneration_minor")?.let { Remuneration(it.longValueExact(), RemunerationPeriod.valueOf(rs.getString("remuneration_period")), rs.getString("remuneration_decision_ref")) },
                    rs.getString("protocol_ref"),
                )
            }.list()

    /**
     * Adds the firm's own mandate (`PMC`) with the delegation decision it rests on (Rule: PM-PMC-004), kept on the row as
     * the rest of it is: never changed.
     */
    // Rule: PM-PMC-004
    fun addDelegated(id: UUID, entranceId: UUID, partyId: UUID, validFrom: LocalDate, validTo: LocalDate, protocolRef: String, delegationDecisionId: String, remuneration: Remuneration? = null) {
        jdbc.sql(
            "INSERT INTO identity_org.management_mandate (id, entrance_id, body, party_id, valid_from, valid_to, protocol_ref, chair, delegation_decision_id, " +
                "remuneration_minor, remuneration_currency, remuneration_period, remuneration_decision_ref) VALUES (?, ?, 'PMC', ?, ?, ?, ?, false, ?, ?, ?, ?, ?)",
        ).params(
            id, entranceId, partyId, validFrom, validTo, protocolRef, delegationDecisionId,
            remuneration?.amountMinor, remuneration?.currency, remuneration?.period?.name, remuneration?.decisionRef,
        ).update()
    }

    /** Whether the entrance has a mandate of these offices beginning on [from] or after. */
    fun beginsNoEarlier(entranceId: UUID, bodies: Collection<String>, from: LocalDate): Boolean =
        jdbc.sql("SELECT count(*) FROM identity_org.management_mandate WHERE entrance_id = :entrance AND body IN (:bodies) AND valid_from >= :from")
            .param("entrance", entranceId).param("bodies", bodies).param("from", from).query(Long::class.java).single() > 0

    /** A mandate of this entrance: its first day and the end recorded on it, if any — or null when the entrance has no such mandate. */
    fun find(entranceId: UUID, mandateId: UUID): Pair<LocalDate, LocalDate?>? =
        jdbc.sql("SELECT valid_from, succeeded_at FROM identity_org.management_mandate WHERE id = ? AND entrance_id = ?").params(mandateId, entranceId)
            .query { rs, _ -> rs.getObject("valid_from", LocalDate::class.java) to rs.getObject("succeeded_at", LocalDate::class.java) }.optional().orElse(null)

    /** Records the end, once: false when one is recorded already. */
    fun end(mandateId: UUID, on: LocalDate): Boolean =
        jdbc.sql("UPDATE identity_org.management_mandate SET succeeded_at = ? WHERE id = ? AND succeeded_at IS NULL").params(on, mandateId).update() == 1
}

/** One entry of the record of who was given which office (Rule: PM-SEC-004). [by] is who did it: nobody only with sign-in switched off. */
data class MandateAct(
    val act: String,
    val entranceId: UUID,
    val by: Login?,
    val ruleId: String,
    val mandateId: UUID? = null,
    val body: String? = null,
    val partyId: UUID? = null,
    val validFrom: LocalDate? = null,
    val validTo: LocalDate? = null,
    val onDay: LocalDate? = null,
    val succeededBy: UUID? = null,
    val protocolRef: String? = null,
    val chair: Boolean? = null,
    val remuneration: Remuneration? = null,
    /** The decision a firm's mandate rests on (Rule: PM-PMC-004); none on any other. */
    val delegationDecisionId: String? = null,
)

/** The record of who was given which office: written once, never changed — the table sees to that. */
@Repository
class MandateActLog(private val jdbc: JdbcClient, private val clock: Clock) {

    // Rule: PM-SEC-004
    fun record(entry: MandateAct) {
        jdbc.sql(
            "INSERT INTO identity_org.mandate_act (id, act, entrance_id, mandate_id, body, party_id, valid_from, valid_to, on_day, succeeded_by, protocol_ref, by_issuer, by_subject, rule_id, at, chair, " +
                "remuneration_minor, remuneration_period, remuneration_decision_ref, delegation_decision_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ).params(
            UUID.randomUUID(), entry.act, entry.entranceId, entry.mandateId, entry.body, entry.partyId, entry.validFrom, entry.validTo, entry.onDay,
            entry.succeededBy, entry.protocolRef, entry.by?.issuer, entry.by?.subject, entry.ruleId, Timestamp.from(clock.instant()), entry.chair,
            entry.remuneration?.amountMinor, entry.remuneration?.period?.name, entry.remuneration?.decisionRef, entry.delegationDecisionId,
        ).update()
    }
}

/**
 * Saying who holds an entrance's offices (ADR-002): a mandate is recorded, and its end, only by the deployment's
 * administrator — the policy decides, as at today in Sofia, before anything else is looked at, and a refused caller
 * learns nothing else. The mandate's own dates are the protocol's. Every record and end, the ends a new mandate
 * brings among them, and every refused attempt of a signed-in login is an entry that stays (Rule: PM-SEC-004),
 * written in the act's own transaction: no entry, no mandate. With sign-in switched off in so many words
 * (`DOMUVAI_AUTH=off`) nobody is asking and nothing can be decided, so a mandate is recorded, its entries naming nobody
 * (the owner, 2026-11-01, #429). An end is not: nothing needs it there.
 */
@Service
class MandateAdministration(
    private val mandates: MandateStore,
    private val policy: Policy,
    private val acts: MandateActLog,
    private val clock: Clock,
    private val titles: TitleHolders,
    /** The law module's number in force on a legal date (Rule: PM-SYS-002): the law's own, save where a test dates a change. */
    private val lawOn: (String, LegalDate) -> Double,
    mode: String = "",
    /** The assembly's answer on the decision a firm's mandate rests on (Rule: PM-PMC-004); none where nothing answers it. */
    private val delegations: DelegationDecisions = NONE_DELEGATED,
    /** The deployment's mode (Rule: PM-PMC-014): a firm's mandate only where the deployment is a professional one. */
    private val deployment: Deployment = Deployment.SELF_MANAGED,
) {
    @Autowired
    constructor(
        mandates: MandateStore, policy: Policy, acts: MandateActLog, clock: Clock, titles: TitleHolders,
        @Value("\${domuvai.auth.mode:}") mode: String = "",
        delegations: DelegationDecisions = NONE_DELEGATED,
        deployment: Deployment = Deployment.SELF_MANAGED,
    ) : this(mandates, policy, acts, clock, titles, ::numberOn, mode, delegations, deployment)

    private val open = mode.trim().equals("off", ignoreCase = true)

    /**
     * Records a mandate, and ends the ones it succeeds on its first day (Rule: PM-GOV-004 — the incumbent continues
     * until a successor). Which those are is [Mandate.succeeds]' to say, among the manager and the board only: a manager
     * succeeds every open executive mandate before it; a board member an earlier manager, and earlier board members whose
     * own dates have run out — never a fellow member still in term. A controller ends nobody: a controller does not
     * continue, so their end is the one on record.
     *
     * The firm's own mandate (`PMC`) is recorded only on a passed decision of the delegation item in this entrance
     * (Rule: PM-GOV-010, PM-PMC-004) — refused before anything is stored otherwise — and succeeds as a board member does.
     * The firm is the party; it sits on no board, so no title is asked of it. A self-managed deployment has no firm
     * (Rule: PM-PMC-014): there the firm's mandate is refused, before anything is stored. Its last day is required, as
     * every mandate's is, and nothing renews it (Rule: PM-PMC-006); a term past the cap in force on its first day is
     * recorded with a warning naming the rule — a SHOULD, never a refusal.
     */
    // Rule: PM-SEC-001
    // Rule: PM-GOV-004
    // Rule: PM-FUND-004
    // Rule: PM-GOV-006
    // Rule: PM-GOV-015
    // Rule: PM-GOV-010
    // Rule: PM-PMC-004
    // Rule: PM-PMC-014
    // Rule: PM-PMC-006
    // Rule: PM-GOV-002
    @Transactional
    fun record(by: Asking, entranceId: UUID, request: RecordMandate): MandateAnswer<MandateRecorded> {
        val login = if (unasked(by)) null else (allowed(by, entranceId) ?: return refused(by, MandateAct("RECORD_REFUSED", entranceId, null, GOVERNED_BY, body = request.body?.let(::kept), partyId = request.partyId, chair = request.chair)))
        val body = request.body?.takeIf { it in RECORDED } ?: throw IllegalArgumentException("the office is one of ${RECORDED.joinToString()} — an entrance has two bodies, the general assembly and the board or the sole manager, and no third (PM-GOV-002)")
        if (body == FIRM) deployment.require(DeploymentFeature.PROFESSIONAL_MANAGER, "a professional manager's mandate")
        require(request.delegationDecisionId == null || body == FIRM) { "only the firm's own mandate ($FIRM) rests on a delegation decision (PM-PMC-004)" }
        val chair = request.chair == true
        require(!chair || body == "MB") { "only a board member's mandate is marked the chair of the board (PM-FUND-004)" }
        val party = requireNotNull(request.partyId) { "the party the mandate is given to is required" }
        val from = requireNotNull(request.validFrom) { "the mandate's first day is required" }
        val to = requireNotNull(request.validTo) { "the day the mandate runs up to is required" + if (body == FIRM) " — the firm's contract has an end date (PM-PMC-006)" else "" }
        require(to.isAfter(from)) { "a mandate runs up to a day after its first" }
        withinTerm(body, from, to)
        val warnings = if (body == FIRM) FirmContractTerm.warnings(from, to, lawOn = lawOn) else emptyList()
        val protocol = protocolOf(request.protocolRef) { "the protocol that gave the mandate is required, in at most $PROTOCOL_REF_MAX characters" }
        val remuneration = request.remuneration?.let(::remunerationOf)
        seated(entranceId, body, party, from)
        val delegation = if (body == FIRM) delegated(entranceId, request.delegationDecisionId) else null
        inOrder(entranceId, body, from)
        val recorded = Mandate(UUID.randomUUID(), entranceId, body, party, from, to, null, chair, remuneration)
        if (chair) oneChair(recorded)
        stored(login, recorded, protocol, delegation)
        return MandateAnswer.Done(MandateRecorded(recorded.id, succession(login, listOf(recorded)), warnings))
    }

    /**
     * Records a management board elected as one act (Rule: PM-GOV-003): every member's mandate, or none. A board has an
     * odd number of members, no fewer than the law's minimum on its first day — refused otherwise, before anything is
     * stored; a sole manager is the alternative, recorded as one. Each member sits as a single board member does — an
     * owner or a user on the first day (PM-GOV-006), one chair at a time (PM-FUND-004), after any manager (the order
     * [record] keeps) — and the board ends what a board member it holds would succeed (PM-GOV-004). A by-election that
     * replaces one member is [record]'s.
     */
    // Rule: PM-SEC-001
    // Rule: PM-GOV-003
    // Rule: PM-GOV-004
    // Rule: PM-GOV-006
    // Rule: PM-FUND-004
    // Rule: PM-GOV-015
    @Transactional
    fun elect(by: Asking, entranceId: UUID, request: ElectBoard): MandateAnswer<BoardElected> {
        val login = if (unasked(by)) null else (allowed(by, entranceId) ?: return refused(by, MandateAct("RECORD_REFUSED", entranceId, null, GOVERNED_BY, body = BOARD)))
        val members = requireNotNull(request.members) { "the board's members are required" }.map { requireNotNull(it) { "every member is a party's id" } }
        require(members.toSet().size == members.size) { "each member is named once" }
        require(request.chair == null || request.chair in members) { "the chair of the board is one of its members (PM-FUND-004)" }
        val from = requireNotNull(request.validFrom) { "the board's first day is required" }
        val to = requireNotNull(request.validTo) { "the day the board's mandate runs up to is required" }
        require(to.isAfter(from)) { "a mandate runs up to a day after its first" }
        withinTerm(BOARD, from, to)
        val protocol = protocolOf(request.protocolRef) { "the protocol that elected the board is required, in at most $PROTOCOL_REF_MAX characters" }
        val remuneration = request.remuneration?.let(::remunerationOf)
        lawfulSize(members.size, from)
        members.forEach { seated(entranceId, BOARD, it, from) }
        inOrder(entranceId, BOARD, from)
        val board = members.map { Mandate(UUID.randomUUID(), entranceId, BOARD, it, from, to, null, it == request.chair, remuneration) }
        board.filter { it.chair }.forEach(::oneChair)
        board.forEach { stored(login, it, protocol) }
        return MandateAnswer.Done(BoardElected(board.map { it.id }, succession(login, board)))
    }

    /**
     * The decision the firm's mandate rests on, as cited (Rule: PM-PMC-004): a passed decision of the delegation item in
     * this entrance (Rule: PM-GOV-010 — its majority is the item's, bound when the agenda was set). None cited, or one
     * the assembly does not answer so for, and nothing is stored.
     */
    // Rule: PM-GOV-010
    // Rule: PM-PMC-004
    private fun delegated(entranceId: UUID, cited: String?): String {
        val decision = cited?.trim().orEmpty()
        if (decision.isEmpty()) throw DelegationNotDecided("the firm's mandate rests on the GA decision that delegated the executive powers to it: cite it (PM-PMC-004)")
        if (decision.length > PROTOCOL_REF_MAX || !delegations.delegates(entranceId, decision)) {
            throw DelegationNotDecided("the decision cited is no passed decision of this entrance's general assembly on delegating the executive powers to a professional manager (PM-GOV-010, PM-PMC-004)")
        }
        return decision
    }

    /**
     * A board of [count] members may be elected on [firstDay] (Rule: PM-GOV-003): an odd number, and no fewer than the
     * law's minimum in force on that day (Rule: PM-SYS-002). That the count is odd is the rule's structure and lives here;
     * the minimum is the law module's, and no figure of it lives here.
     */
    // Rule: PM-GOV-003
    private fun lawfulSize(count: Int, firstDay: LocalDate) {
        val minimum = wholeOn(BOARD_MIN_MEMBERS, firstDay) { "the law holds no board minimum on $firstDay" }
        if (count % 2 == 0 || count < minimum) {
            throw BoardSizeUnlawful("a management board has an odd number of members, at least $minimum on $firstDay — $count named; a sole manager is the alternative")
        }
    }

    /**
     * The remuneration as the GA decision set it (Rule: PM-GOV-015): a whole number of EUR minor units, 0 among them —
     * the GA may resolve to pay nothing — never below; per month or per year; and the decision that set it, required:
     * an amount nobody decided is no remuneration.
     */
    // Rule: PM-GOV-015
    private fun remunerationOf(given: SetRemuneration): Remuneration {
        val amount = requireNotNull(given.amountMinor) { "the remuneration's amount is required, in EUR minor units — 0 where the GA resolved to pay nothing (PM-GOV-015)" }
        require(amount >= 0) { "the remuneration is 0 or more EUR minor units (PM-GOV-015)" }
        val period = requireNotNull(given.period) { "the remuneration's period is required: one of ${RemunerationPeriod.entries.joinToString()} (PM-GOV-015)" }
        val decision = protocolOf(given.decisionRef) { "the GA decision that set the remuneration is required, in at most $PROTOCOL_REF_MAX characters (PM-GOV-015)" }
        return Remuneration(amount, period, decision)
    }

    /**
     * The mandate runs no longer than a mandate of its office may on its first day. The firm's own mandate is not refused
     * for its length: its cap is a SHOULD (PM-PMC-006), said as a warning by [FirmContractTerm], never here.
     */
    // Rule: PM-GOV-004
    // Rule: PM-GOV-007
    private fun withinTerm(body: String, from: LocalDate, to: LocalDate) =
        if (body == FIRM) Unit else require(!to.isAfter(from.plusYears(termYears(body, from)))) {
            "the mandate is longer than a mandate of this office may be on its first day" + (TERM_RULE[body]?.let { " ($it)" } ?: " (the cashier's term is the law module's, not yet confirmed)")
        }

    /**
     * Only an owner or a user sits on the management or control board: the title in force on the mandate's first day.
     * The sole manager and the cashier are no board — a firm may be the manager.
     */
    // Rule: PM-GOV-006
    private fun seated(entranceId: UUID, body: String, party: UUID, from: LocalDate) {
        if (body in BOARDS && !titles.holdsTitle(entranceId, party, from)) {
            throw MandateHolderUntitled("the party holds no title as owner or user in the entrance on $from: only owners and users sit on the management or control board")
        }
    }

    /**
     * A successor is recorded after what it succeeds, so that recording it ends the predecessor — never the other way
     * round, where nothing would. A sole manager stands beside no other executive mandate from the same day on; a board
     * member beside no manager's.
     */
    private fun inOrder(entranceId: UUID, body: String, from: LocalDate) {
        val besideOrBehind = when (body) {
            "BM" -> mandates.beginsNoEarlier(entranceId, EXECUTIVE, from)
            BOARD, FIRM -> mandates.beginsNoEarlier(entranceId, listOf("BM"), from)
            else -> false
        }
        if (besideOrBehind) throw MandateOutOfOrder("the entrance has an executive mandate from $from or later: mandates are recorded in the order they began")
    }

    /** No other chair of the board is in force on a day this one would be (Rule: PM-FUND-004). */
    // Rule: PM-FUND-004
    private fun oneChair(recorded: Mandate) {
        chairBeside(recorded)?.let { throw MandateChairTaken("the board's chair from ${it.validFrom} is in force on a day this mandate would be: one chair at a time") }
    }

    /** Stores the mandate and its entry (Rule: PM-SEC-004). The table's word on it — an unregistered entrance or party — is said to the administrator. */
    private fun stored(login: Login?, m: Mandate, protocol: String, delegation: String? = null) {
        val party = checkNotNull(m.partyId) { "a mandate recorded here names its party — the firm's, the firm" }
        try {
            if (delegation != null) {
                mandates.addDelegated(m.id, m.entranceId, party, m.validFrom, m.validTo, protocol, delegation, m.remuneration)
            } else {
                mandates.add(m.id, m.entranceId, m.body, party, m.validFrom, m.validTo, protocol, m.chair, m.remuneration)
            }
        } catch (e: DataIntegrityViolationException) {
            throw explained(e, m.entranceId, party)
        }
        acts.record(MandateAct("RECORDED", m.entranceId, login, GOVERNED_BY, m.id, m.body, party, m.validFrom, m.validTo, protocolRef = protocol, chair = m.chair, remuneration = m.remuneration, delegationDecisionId = delegation))
    }

    /**
     * Ends, on their first day, the mandates the new ones succeed, each an entry naming the first new mandate that
     * succeeds it (Rule: PM-GOV-004). Which those are is [Mandate.succeeds]' to say — the same question the reading side
     * asks, of a manager or a board member within their own dates as past them. A firm's mandate is not this api's to end.
     */
    // Rule: PM-GOV-004
    private fun succession(login: Login?, recorded: List<Mandate>): List<UUID> {
        val first = recorded.first()
        val ends = mandates.ofEntrance(first.entranceId).filter { it.succeededAt == null && it.body in EXECUTIVE }
            .mapNotNull { earlier -> recorded.firstOrNull { it.succeeds(earlier) }?.let { earlier.id to it.id } }
            .filter { (earlier, _) -> mandates.end(earlier, first.validFrom) }
        ends.forEach { (earlier, by) -> acts.record(MandateAct("ENDED", first.entranceId, login, "PM-GOV-004", earlier, onDay = first.validFrom, succeededBy = by)) }
        return ends.map { it.first }
    }

    /**
     * Another chair's mandate in force on a day the new chair's would be, if any (Rule: PM-FUND-004 — one chair of the
     * board at a time). Days in force are read as everywhere else, the new mandate counted: a chair it succeeds ends the
     * day it begins, so stands beside it on no day.
     */
    // Rule: PM-FUND-004
    private fun chairBeside(recorded: Mandate): Mandate? {
        val all = mandates.ofEntrance(recorded.entranceId) + recorded
        return all.firstOrNull { it.chair && it.id != recorded.id && it.overlaps(recorded, all) }
    }

    /** Records the day a mandate ended — once, a day not in the future, with the protocol or act that ended it. From that day it no longer counts; before it, it did. */
    // Rule: PM-SEC-001
    @Transactional
    fun end(by: Asking, entranceId: UUID, mandateId: UUID, on: LocalDate?, basis: String?): MandateAnswer<MandateEnded> {
        val login = allowed(by, entranceId) ?: return refused(by, MandateAct("END_REFUSED", entranceId, null, GOVERNED_BY, mandateId, onDay = on))
        val day = requireNotNull(on) { "the day the mandate ended is required" }
        // An end is something that happened: a day yet to come would park the mandate where no successor could end it.
        require(!day.isAfter(LocalDate.parse(toSofiaDate(clock.instant())))) { "the day a mandate ended is not in the future" }
        val protocol = protocolOf(basis) { "the protocol or act that ended the mandate is required, in at most $PROTOCOL_REF_MAX characters" }
        val (from, ended) = mandates.find(entranceId, mandateId) ?: throw NoSuchElementException("the entrance has no mandate $mandateId")
        if (ended != null) throw MandateAlreadyEnded("the mandate ended on $ended: the day is recorded once")
        require(!day.isBefore(from)) { "a mandate does not end before its first day" }
        if (!mandates.end(mandateId, day)) throw MandateAlreadyEnded("the mandate has an end recorded already")
        acts.record(MandateAct("ENDED", entranceId, login, GOVERNED_BY, mandateId, onDay = day, protocolRef = protocol))
        return MandateAnswer.Done(MandateEnded(mandateId, day))
    }

    /**
     * How long a mandate of this office may run, in years: the law module's value in force on the mandate's first day
     * (Rule: PM-SYS-002) — the board's and the manager's (Rule: PM-GOV-004), the controller's (Rule: PM-GOV-007).
     * No figure lives here, nor in the table.
     */
    // Rule: PM-GOV-004
    // Rule: PM-GOV-007
    // TODO(legal): PM-GOV-004 — the cashier's term (CASHIER_TERM_YEARS) is unconfirmed: the catalogue gives the cashier none.
    private fun termYears(office: String, firstDay: LocalDate): Long {
        val code = requireNotNull(TERM[office]) { "no term is known for the office $office" }
        return wholeOn(code, firstDay) { "the law holds no term for this office on $firstDay" }
    }

    /**
     * A whole number of the law module's in force on [day] (Rule: PM-SYS-002). A day the law has none for cannot be
     * judged, and is not judged on some other day's: the caller's error, [lacking] saying which.
     */
    private fun wholeOn(code: String, day: LocalDate, lacking: () -> String): Long {
        val number = try {
            lawOn(code, day.toString())
        } catch (e: NoSuchElementException) {
            throw IllegalArgumentException(lacking())
        }
        check(number % 1.0 == 0.0) { "$code is not a whole number: $number" }   // never cut short silently
        return number.toLong()
    }

    /** The administrator's login when the policy allows them, or null. Only a login can be allowed: there is nobody else to put on the record. */
    private fun allowed(by: Asking, entranceId: UUID): Login? {
        val decision = policy.decide(by, Action.RECORD_MANDATE, Resource.OfEntrance(entranceId), LocalDate.parse(toSofiaDate(clock.instant())))
        return by.login?.takeIf { decision.allowed }
    }

    /** Sign-in switched off, and nobody signed in: there is nobody to ask the policy about. */
    // Rule: PM-SEC-001
    private fun unasked(who: Asking) = open && who.login == null && who.party == null

    /** A refused attempt is entered as the login that made it; with nobody signed in there is nobody to enter, and nothing is written. */
    private fun <T> refused(by: Asking, attempt: MandateAct): MandateAnswer<T> {
        by.login?.let { acts.record(attempt.copy(by = it)) }
        return MandateAnswer.Refused(GOVERNED_BY)
    }

    /** A reference to a protocol as it is kept: a line of ordinary characters, required. */
    private fun protocolOf(given: String?, lacking: () -> String): String =
        given.orEmpty().filterNot { it.isISOControl() }.trim().also { require(it.isNotEmpty() && it.length <= PROTOCOL_REF_MAX, lacking) }

    /** What a refused caller sent, as it is kept: a line of ordinary characters, and short. */
    private fun kept(text: String) = text.filterNot { it.isISOControl() }.take(KEPT_MAX)

    /** What the table refused, said to the administrator: which reference is missing. Anything else is passed on. */
    private fun explained(e: DataIntegrityViolationException, entranceId: UUID, party: UUID): RuntimeException {
        val cause = e.rootCause as? SQLException ?: return e
        val text = cause.message.orEmpty()
        return when {
            cause.sqlState == FOREIGN_KEY_VIOLATION && "entrance_id" in text -> NoSuchElementException("no entrance $entranceId")
            cause.sqlState == FOREIGN_KEY_VIOLATION && "party_id" in text -> IllegalArgumentException("no party $party is registered")
            else -> e
        }
    }

    private companion object {
        val OFFICES = listOf("BM", "MB", "CTL", "CSH")
        /** The firm's own mandate (Rule: PM-PMC-004): recorded on its delegation decision, and roleless ([Mandate.role]). */
        const val FIRM = "PMC"
        /** What [record] records: the offices, and the firm's own mandate. */
        val RECORDED = OFFICES + FIRM
        /** Without the assembly's answer, no decision is a delegation: the strictest reading. */
        val NONE_DELEGATED = DelegationDecisions { _, _ -> false }
        val EXECUTIVE = listOf("BM", "MB")
        const val BOARD = "MB"
        /** The law module's constant for the fewest members a management board has (Rule: PM-GOV-003). */
        const val BOARD_MIN_MEMBERS = "BOARD_MIN_MEMBERS"
        /** The management board's members and the controller or control board (Rule: PM-GOV-006). */
        // Rule: PM-GOV-006
        val BOARDS = listOf("MB", "CTL")
        val GOVERNED_BY = Action.RECORD_MANDATE.governedBy
        const val KEPT_MAX = 64
        const val FOREIGN_KEY_VIOLATION = "23503"

        /** The law module's constant for each office's term, and the rule that gives it. */
        val TERM = mapOf("BM" to "MANDATE_TERM_YEARS", "MB" to "MANDATE_TERM_YEARS", "CTL" to "CONTROL_TERM_YEARS", "CSH" to "CASHIER_TERM_YEARS")
        /** The cashier has no rule: the catalogue gives the cashier no term, and a refusal does not cite one. */
        val TERM_RULE = mapOf("BM" to "PM-GOV-004", "MB" to "PM-GOV-004", "CTL" to "PM-GOV-007")
    }
}
