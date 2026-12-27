package zues.app.money

import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestControllerAdvice
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Decision
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.app.policy.Role
import zues.app.registry.HouseholdRoles
import zues.app.registry.Units
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/** A read of money's personal data the policy refuses — a 403, naming the rule (ADR-002). */
class MoneyReadForbidden(val ruleId: String) : RuntimeException("refused by $ruleId")

/** What a log entry names as the rule when sign-in is switched off and nobody is asking (PM-SEC-004). */
const val SIGN_IN_OFF = "OPEN"

/** A write to an entrance's accounts the policy refuses — a 403, naming the rule (ADR-002). */
class MoneyWriteForbidden(val ruleId: String) : RuntimeException("refused by $ruleId")

/**
 * Who may read money's personal data (Rule: PM-SEC-002, ADR-002): asked of the policy as at today in Sofia, for the
 * person the sign-in says is asking — never a parameter. A unit's entrance is the registry's (#319), never the caller's
 * and never a posting's: a unit with nothing posted is decided on like any other, and one the registry does not hold
 * has no entrance to decide on and is refused, which tells the caller nothing about it. With sign-in switched off in so
 * many words (`DOMUVAI_AUTH=off`) nobody is asking and nothing can be decided, so the reads are served — as everything
 * else is in that mode.
 */
@Service
class MoneyAccess(
    private val policy: Policy,
    private val units: Units,
    private val clock: Clock,
    private val household: HouseholdRoles,
    @Value("\${domuvai.auth.mode:}") mode: String = "",
) {
    private val open = mode.trim().equals("off", ignoreCase = true)

    /**
     * Rule: PM-SEC-002 — one unit's charges: its statement. The entrance is the one the registry holds the unit in, so a
     * unit with nothing posted yet is decided on as any other (#491). Returns the first day the reader may see the
     * unit's charges from — null for all of them; for an occupant, the first day of their stay ([since]).
     */
    fun unitCharges(unitId: UUID, who: Asking): LocalDate? {
        if (unasked(who)) return null
        val entranceId = units.entranceOf(unitId) ?: throw MoneyReadForbidden(Action.READ_UNIT_CHARGES.governedBy)
        return since(Resource.OfUnit(entranceId, unitId), who)
    }

    /**
     * Rule: PM-SEC-002 — one unit's arrears, its open debts and the interest on them: totals over every receivable the
     * unit carries, a previous household's debts among them. Read as its charges are, except by a reader shown them from a
     * day only — an occupant: a total over the stay's lines alone would not be the unit's arrears, so it is refused
     * (the stricter of the two readings the slice SEC-OCC2 names).
     */
    fun unitArrears(unitId: UUID, who: Asking) {
        if (unitCharges(unitId, who) != null) throw MoneyReadForbidden(Action.READ_UNIT_CHARGES.governedBy)
    }

    /**
     * Rule: PM-SEC-002 — one unit's debts as they name persons: its arrears split by its current and former owners. Read
     * as its charges are, except by an occupant, to whom they are other persons' data.
     */
    fun unitOwnerDebts(unitId: UUID, who: Asking) {
        if (unasked(who)) return
        val entranceId = units.entranceOf(unitId) ?: throw MoneyReadForbidden(Action.READ_UNIT_OWNER_DEBTS.governedBy)
        require(Action.READ_UNIT_OWNER_DEBTS, Resource.OfUnit(entranceId, unitId), who)
    }

    /**
     * Rule: PM-SEC-002 — a payment's allocation: its unit's charges, decided on the payment's own record. A payment that
     * is not there is decided on the entrance alone, so an owner is refused as for any other unit's payment — and
     * learns nothing of whether it exists.
     */
    fun payment(entranceId: UUID, payment: PaymentRow?, who: Asking): LocalDate? {
        if (unasked(who)) return null
        val resource = if (payment != null && payment.entranceId == entranceId) Resource.OfUnit(entranceId, payment.unitId) else Resource.OfEntrance(entranceId)
        if (resource is Resource.OfUnit) return since(resource, who)
        require(Action.READ_UNIT_CHARGES, resource, who)
        return null
    }

    /**
     * Rule: PM-SEC-002 — from which day a reader allowed a unit's charges sees them, decided by the policy alone: whoever
     * it also lets read the unit's debts by owner reads the unit whole (READ_UNIT_OWNER_DEBTS is READ_UNIT_CHARGES's lines
     * but the occupant's — an owner, an office, an owner living there). Anyone else it lets read the charges — an occupant
     * — sees them from the first day of their stay as the book records it: before it they are a previous household's, and
     * can show its make-up. One the book has living there not is refused.
     */
    private fun since(resource: Resource.OfUnit, who: Asking): LocalDate? {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        val decision = require(Action.READ_UNIT_CHARGES, resource, who)
        if (policy.decide(who, Action.READ_UNIT_OWNER_DEBTS, resource, today).allowed) return null
        return household.stayBegan(who, resource.entranceId, resource.unitId, today) ?: throw MoneyReadForbidden(decision.ruleId)
    }

    /** Rule: PM-SEC-002 — an entrance's arrears or its journal: other persons' debts; and its issued periods, read beside them. */
    fun entranceArrears(entranceId: UUID, who: Asking) {
        if (unasked(who)) return
        require(Action.READ_ENTRANCE_ARREARS, Resource.OfEntrance(entranceId), who)
    }

    /**
     * Rule: PM-SEC-002 — an entrance's fund, its accounts, its handover statements, its operating account and its budget against actuals: reports of
     * the condominium, read by the manager and the board (PM-SEC-001: by their role, in their entrance), the controller
     * (PM-GOV-008) and the entrance's owners (the owner's decision of 2026-10-21).
     */
    fun fund(entranceId: UUID, who: Asking) {
        if (unasked(who)) return
        require(Action.READ_FUND, Resource.OfEntrance(entranceId), who)
    }

    /**
     * Rule: PM-SEC-002 — whether the person reading the fund also sees who its records name: the manager, the board and the
     * controller do; an owner reads the same records without them (#253). Nobody asking is served as every read is in that mode.
     */
    fun seesFundParties(entranceId: UUID, who: Asking): Boolean =
        unasked(who) || policy.decide(who, Action.READ_FUND_PARTIES, Resource.OfEntrance(entranceId), LocalDate.parse(toSofiaDate(clock.instant()))).allowed

    /**
     * Rule: PM-SEC-001 — the entrance's accounts are kept by the manager and the board (the owner's decision of
     * 2026-10-21, #250): a charge run issued or previewed, a payment recorded, the fund's account registered, a
     * disbursement signed off, paid or cancelled, a handover statement issued. Asked before anything is read or written.
     */
    fun keep(entranceId: UUID, who: Asking) {
        if (unasked(who)) return
        val decision = policy.decide(who, Action.KEEP_ACCOUNTS, Resource.OfEntrance(entranceId), LocalDate.parse(toSofiaDate(clock.instant())))
        if (!decision.allowed) throw MoneyWriteForbidden(decision.ruleId)
    }

    /**
     * Rule: PM-PMC-013 — who a posting names: the sign-in's own individual, never the firm. Nobody is signed in only with
     * sign-in switched off, where the posting names the platform's fixed actor; otherwise no sign-in posts nothing.
     */
    fun actor(who: Asking): PostingActor {
        who.login?.let { return PostingActor.of(it) }
        if (unasked(who)) return PostingActor.SYSTEM
        throw MoneyWriteForbidden(Action.KEEP_ACCOUNTS.governedBy)
    }

    /**
     * Rule: PM-FUND-007 — [keep], and who is acting: the sign-in's party, never a body's word (#260). Null only with sign-in
     * switched off, where nobody is asking and the record falls to the fund account's holder.
     */
    fun keeper(entranceId: UUID, who: Asking): UUID? {
        keep(entranceId, who)
        if (unasked(who)) return null
        return who.party ?: throw MoneyWriteForbidden(Action.KEEP_ACCOUNTS.governedBy)
    }

    /**
     * Rule: PM-FUND-010 — who signs a handover statement: the sign-in's party, whom the statement must name on the side
     * signed (checked against the statement; ADR-015). Being named on it is the authority to sign it — no role is asked,
     * since the outgoing side may hold no mandate by then and the incoming one none yet — so no policy line is added
     * (the policy lane is held elsewhere, #651). Null only with sign-in switched off, where the named party is taken.
     */
    fun signer(who: Asking): UUID? {
        if (unasked(who)) return null
        return who.party ?: throw NotTheNamedParty("a handover statement is signed by a party it names, signed in as that party")
    }

    /**
     * Rule: PM-GOV-018 — who records that the outgoing side signed a handover act on paper: the policy's
     * RECORD_PAPER_HANDOVER line — the administrator, or a keeper of the entrance, who must then be the statement's
     * incoming party (checked against the statement). Null only with sign-in switched off.
     */
    fun paperRecorder(entranceId: UUID, who: Asking): PaperRecorder? {
        if (unasked(who)) return null
        val decision = policy.decide(who, Action.RECORD_PAPER_HANDOVER, Resource.OfEntrance(entranceId), LocalDate.parse(toSofiaDate(clock.instant())))
        if (!decision.allowed) throw MoneyWriteForbidden(decision.ruleId)
        return if (decision.role == Role.SYS_ADMIN) PaperRecorder(PaperRecordedAs.ADMINISTRATOR, who.party, who.login)
        else PaperRecorder(PaperRecordedAs.INCOMING, who.party ?: throw MoneyWriteForbidden(decision.ruleId), who.login)
    }

    /**
     * Rule: PM-SEC-001 — a run previewed from a stated basis, for the entrance its body names. With somebody asking, a
     * body that names no entrance is kept by nobody: there is nothing to decide on, so it is refused.
     */
    fun keep(entranceNamed: String, who: Asking) {
        if (unasked(who)) return
        keep(runCatching { UUID.fromString(entranceNamed) }.getOrNull() ?: throw MoneyWriteForbidden(Action.KEEP_ACCOUNTS.governedBy), who)
    }

    /**
     * Rule: PM-DEBT-007 — a certificate of a unit's outstanding obligations is issued by the manager or the board, and
     * signed by whoever issues it: the sign-in's party. An act of its own, not delegable to a firm's staff as keeping the
     * accounts is. Returns the rule the policy allowed it by, for the issue's log — `OPEN` with sign-in switched off,
     * where nobody is asking and nobody signs.
     */
    fun certifier(entranceId: UUID, who: Asking): String = signedAct(Action.ISSUE_OBLIGATION_CERTIFICATE, entranceId, who)

    /**
     * Rule: PM-DEBT-003, PM-PMC-017 — the чл. 410 claim: its packet issued, its dunning step recorded — by the manager or
     * the board, signed in as a party, never by a firm's staff. Returns the rule that allowed it, as [certifier] does.
     */
    fun claimant(entranceId: UUID, who: Asking): String = signedAct(Action.ISSUE_ENFORCEMENT_PACKET, entranceId, who)

    private fun signedAct(action: Action, entranceId: UUID, who: Asking): String {
        if (unasked(who)) return SIGN_IN_OFF
        val decision = policy.decide(who, action, Resource.OfEntrance(entranceId), LocalDate.parse(toSofiaDate(clock.instant())))
        if (!decision.allowed || who.party == null) throw MoneyWriteForbidden(decision.ruleId)
        return decision.ruleId
    }

    /**
     * Rule: PM-DEBT-007, PM-SEC-002 — a unit's certificates name persons, so they are read as its debts by owner are: its owner, the manager, the board
     * and the controller. Returns the rule that allowed the read, for its log; `OPEN` with sign-in switched off.
     */
    fun certificateReader(unitId: UUID, who: Asking): String {
        if (unasked(who)) return SIGN_IN_OFF
        val entranceId = units.entranceOf(unitId) ?: throw MoneyReadForbidden(Action.READ_UNIT_OWNER_DEBTS.governedBy)
        val decision = policy.decide(who, Action.READ_UNIT_OWNER_DEBTS, Resource.OfUnit(entranceId, unitId), LocalDate.parse(toSofiaDate(clock.instant())))
        if (!decision.allowed) throw MoneyReadForbidden(decision.ruleId)
        return decision.ruleId
    }

    /**
     * Rule: PM-DEBT-003, PM-SEC-002 — a unit's чл. 410 ГПК packets are read as the entrance's arrears are: other persons'
     * debts, read by the manager, the board and the controller. Returns the rule that allowed the read, for its log;
     * `OPEN` with sign-in switched off. Who issues them is [claimant].
     */
    fun arrearsReader(entranceId: UUID, who: Asking): String {
        if (unasked(who)) return SIGN_IN_OFF
        val decision = policy.decide(who, Action.READ_ENTRANCE_ARREARS, Resource.OfEntrance(entranceId), LocalDate.parse(toSofiaDate(clock.instant())))
        if (!decision.allowed) throw MoneyReadForbidden(decision.ruleId)
        return decision.ruleId
    }

    /**
     * Rule: PM-PMC-009 — the firm's own revenue ledger is the deployment's, never an entrance's: kept by the deployment's
     * administrator (KEEP_FIRM_LEDGER on the deployment), by no office of an entrance. Returns who is asking, to be stored
     * as who issued; with sign-in switched off nobody is asking, and nobody is stored.
     */
    fun firmLedger(who: Asking): Asking? {
        if (unasked(who)) return null
        val decision = policy.decide(who, Action.KEEP_FIRM_LEDGER, Resource.Deployment, LocalDate.parse(toSofiaDate(clock.instant())))
        if (!decision.allowed) throw MoneyWriteForbidden(decision.ruleId)
        return who
    }

    private fun unasked(who: Asking) = open && who.login == null && who.party == null

    private fun require(action: Action, resource: Resource, who: Asking): Decision {
        val decision = policy.decide(who, action, resource, LocalDate.parse(toSofiaDate(clock.instant())))
        if (!decision.allowed) throw MoneyReadForbidden(decision.ruleId)
        return decision
    }
}

/** A caller the policy refuses, in any of money's controllers → 403, naming the rule. Nobody signed in is refused the same way. */
@RestControllerAdvice(basePackageClasses = [MoneyAccess::class])
class MoneyRefusals {
    @ExceptionHandler(MoneyReadForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: MoneyReadForbidden): Map<String, String> =
        mapOf("error" to (REFUSED[e.ruleId] ?: REFUSED.getValue("PM-SEC-002")), "rule" to e.ruleId)

    @ExceptionHandler(MoneyWriteForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onWriteForbidden(e: MoneyWriteForbidden): Map<String, String> =
        mapOf(
            "error" to when (e.ruleId) {
                "PM-DEBT-007" -> "a unit's certificate of obligations is issued by the manager or the board, signed in as a party"
                "PM-PMC-017" -> "the чл. 410 claim is made by the manager or the board, signed in as a party — never by a firm's staff"
                "PM-PMC-009" -> "the firm's own ledger is kept by the deployment's administrator"
                else -> "an entrance's accounts are kept by its manager and its board"
            },
            "rule" to e.ruleId,
        )

    /** A keeper of the accounts who does not hold the fund's account → 403: only its holder signs (Rule: PM-FUND-007). */
    @ExceptionHandler(NotTheHolder::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onNotTheHolder(e: NotTheHolder): Map<String, String> = mapOf("error" to (e.message ?: "not the fund account's holder"), "rule" to "PM-FUND-007")

    private companion object {
        val REFUSED = mapOf(
            "PM-SEC-002" to "a unit's charges are for its owner, the manager, the board and the controller; an entrance's arrears for the manager, the board and the controller; its fund for those and its owners",
            "PM-BOOK-006" to "what the book declares of a unit's persons is for the manager, the board and the controller",
        )
    }
}
