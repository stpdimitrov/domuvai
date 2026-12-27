package zues.app.identity_org

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Repository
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
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.app.policy.Role
import zues.kernel.toSofiaDate
import zues.law.NOT_DELEGABLE
import zues.law.delegableActsOn
import java.sql.Timestamp
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/**
 * The checklist of powers the general assembly delegated to the firm under its mandate (Rule: PM-PMC-005), in force
 * from [inForceFrom] until a later checklist of the same mandate. Each power names an [Action]: the policy's line for a
 * firm's staff on that action is carried by it.
 */
data class DelegatedPowers(val id: UUID, val mandateId: UUID, val inForceFrom: LocalDate, val powers: List<String>, val decisionRef: String) {
    companion object {
        /** The checklist of [mandateId] in force on [day]: the latest one begun on or before it — none before the first. */
        // Rule: PM-PMC-005
        fun inForceOn(lists: List<DelegatedPowers>, mandateId: UUID, day: LocalDate): DelegatedPowers? =
            lists.filter { it.mandateId == mandateId && !it.inForceFrom.isAfter(day) }.maxByOrNull { it.inForceFrom }
    }
}

/** This module's table of checklists. Added only: a change is a new checklist (Rule: PM-SEC-004). */
@Repository
class DelegatedPowersStore(private val jdbc: JdbcClient, private val clock: Clock) {

    fun add(entranceId: UUID, d: DelegatedPowers, by: zues.app.policy.Login) {
        jdbc.sql(
            "INSERT INTO identity_org.delegated_powers (id, entrance_id, mandate_id, in_force_from, powers, decision_ref, by_issuer, by_subject, recorded_at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ).params(d.id, entranceId, d.mandateId, d.inForceFrom, d.powers.toTypedArray(), d.decisionRef, by.issuer, by.subject, Timestamp.from(clock.instant())).update()
    }

    fun ofEntrance(entranceId: UUID): List<DelegatedPowers> =
        jdbc.sql("SELECT id, mandate_id, in_force_from, powers, decision_ref FROM identity_org.delegated_powers WHERE entrance_id = ? ORDER BY in_force_from, id")
            .param(entranceId).query { rs, _ ->
                @Suppress("UNCHECKED_CAST")
                DelegatedPowers(
                    rs.getObject("id", UUID::class.java), rs.getObject("mandate_id", UUID::class.java), rs.getObject("in_force_from", LocalDate::class.java),
                    (rs.getArray("powers").array as Array<String>).toList(), rs.getString("decision_ref"),
                )
            }.list()
}

/** A checklist to record, as the GA decision gives it. Each field may be missing: what is missing is said only to whoever may record. */
data class RecordDelegatedPowers(val inForceFrom: LocalDate? = null, val powers: List<String?>? = null, val decisionRef: String? = null)

/** A power the law does not mark delegable on the checklist's first day: nothing is stored (Rule: PM-PMC-017). */
class PowerNotDelegable(message: String) : RuntimeException(message)

/**
 * Recording the firm's checklist (ADR-002 amendment 2026-12-22, §2.3–§2.4): by the deployment's administrator, who
 * records the firm's mandate — the same line of the matrix (RECORD_MANDATE); read by whoever reads the entrance's
 * mandates (READ_MANDATES). A power is put on a checklist only if it is an action a firm's staff line names and the law
 * marks it delegable on the checklist's first day — otherwise the whole checklist is refused, naming PM-PMC-017.
 * A signed-in refusal is an entry that stays (`identity_org.mandate_act`). A professional deployment only (PM-PMC-014).
 */
@Service
class DelegatedPowersAdministration(
    private val store: DelegatedPowersStore,
    private val mandates: MandateStore,
    private val acts: MandateActLog,
    private val policy: Policy,
    private val clock: Clock,
    private val deployment: Deployment,
    /** The acts the law marks delegable on a day (Rule: PM-PMC-017): the law module's own, save where a test names some. */
    private val delegable: (LocalDate) -> Set<String>,
) {
    @Autowired
    constructor(store: DelegatedPowersStore, mandates: MandateStore, acts: MandateActLog, policy: Policy, clock: Clock, deployment: Deployment) :
        this(store, mandates, acts, policy, clock, deployment, { day -> delegableActsOn(day.toString()) })

    // Rule: PM-PMC-005
    // Rule: PM-PMC-017
    // Rule: PM-SEC-004
    // Rule: PM-PMC-014
    // TODO(legal): PM-PMC-017 — #957 answered by recommendation (row 1.2, released by the owner without legal sign-off): the law module's list is the
    // recommended answer, not counsel's; an act it holds back is refused here, naming its ground.
    @Transactional
    fun record(by: Asking, entranceId: UUID, mandateId: UUID, request: RecordDelegatedPowers): MandateAnswer<DelegatedPowers> {
        val decision = policy.decide(by, Action.RECORD_MANDATE, Resource.OfEntrance(entranceId), today())
        val login = by.login?.takeIf { decision.allowed } ?: run {
            by.login?.let { acts.record(MandateAct("RECORD_REFUSED", entranceId, it, decision.ruleId, mandateId, body = StaffAssignment.FIRM_BODY)) }
            return MandateAnswer.Refused(decision.ruleId)
        }
        deployment.require(DeploymentFeature.PROFESSIONAL_MANAGER, "a firm's delegated powers")
        val from = requireNotNull(request.inForceFrom) { "the day the checklist is in force from is required" }
        val powers = requireNotNull(request.powers) { "the powers delegated are required — an empty list delegates none" }.map { requireNotNull(it) { "every power is an action's name" } }
        require(powers.toSet().size == powers.size) { "each power is named once" }
        val ref = request.decisionRef.orEmpty().filterNot { it.isISOControl() }.trim()
        require(ref.isNotEmpty() && ref.length <= 500) { "the GA decision that delegated the powers is required, in at most 500 characters (PM-PMC-005)" }
        val firm = mandates.ofEntrance(entranceId).firstOrNull { it.id == mandateId && it.body == StaffAssignment.FIRM_BODY }
            ?: throw NoSuchElementException("the entrance has no firm's mandate $mandateId")
        require(!from.isBefore(firm.validFrom)) { "a checklist is in force no earlier than the firm's mandate" }
        val allowed = delegable(from) intersect STAFF_POWERS
        val refused = powers.filter { it !in allowed }
        if (refused.isNotEmpty()) {
            val grounds = refused.mapNotNull { act -> NOT_DELEGABLE[act]?.let { "$act: $it" } }
            throw PowerNotDelegable("not delegable to a firm on $from: ${refused.joinToString()} — the act stays with the chair (PM-PMC-017)" + grounds.joinToString("") { "; $it" })
        }
        val recorded = DelegatedPowers(UUID.randomUUID(), mandateId, from, powers, ref)
        if (store.ofEntrance(entranceId).any { it.mandateId == mandateId && !it.inForceFrom.isBefore(from) }) {
            throw MandateOutOfOrder("the mandate has a checklist from $from or later: a change is a new checklist from a later day")
        }
        store.add(entranceId, recorded, login)
        return MandateAnswer.Done(recorded)
    }

    /** Every checklist of the entrance's firm's mandates, earliest first. */
    // Rule: PM-PMC-005
    @Transactional(readOnly = true)
    fun read(by: Asking, entranceId: UUID): MandateAnswer<List<DelegatedPowers>> {
        val decision = policy.decide(by, Action.READ_MANDATES, Resource.OfEntrance(entranceId), today())
        return if (decision.allowed) MandateAnswer.Done(store.ofEntrance(entranceId)) else MandateAnswer.Refused(decision.ruleId)
    }

    private fun today() = LocalDate.parse(toSofiaDate(clock.instant()))

    private companion object {
        /** The actions a firm's staff line of the matrix names: nothing else can be a power. */
        val STAFF_POWERS: Set<String> = Policy.MATRIX.filter { it.role == Role.PMC_STAFF }.mapTo(mutableSetOf()) { it.action.name }
    }
}

/**
 * The firm's delegated-powers checklist (PM-PMC-005, PM-PMC-017): recorded by the deployment's administrator, read by
 * whoever reads the entrance's mandates. A power the law does not mark delegable is a 400 naming PM-PMC-017.
 */
@RestController
@RequestMapping("/api/identity/entrances/{entranceId}/mandates")
class DelegatedPowersController(private val administration: DelegatedPowersAdministration, private val who: WhoAsks) {

    @GetMapping("/delegated-powers")
    fun read(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<DelegatedPowers> = done(administration.read(who.of(signedIn), entranceId))

    @PostMapping("/{mandateId}/delegated-powers")
    fun record(@PathVariable entranceId: UUID, @PathVariable mandateId: UUID, @RequestBody request: RecordDelegatedPowers, signedIn: JwtAuthenticationToken?): DelegatedPowers =
        done(administration.record(who.of(signedIn), entranceId, mandateId, request))

    private fun <T> done(answer: MandateAnswer<T>): T = when (answer) {
        is MandateAnswer.Done -> answer.value
        is MandateAnswer.Refused -> throw DelegatedPowersForbidden(answer.ruleId)
    }

    @ExceptionHandler(DelegatedPowersForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: DelegatedPowersForbidden): Map<String, String> =
        mapOf("error" to "a firm's delegated powers are recorded by the deployment's administrator and read by whoever reads the entrance's mandates", "rule" to e.ruleId)

    // Rule: PM-PMC-017
    @ExceptionHandler(PowerNotDelegable::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onNotDelegable(e: PowerNotDelegable): Map<String, String> = mapOf("error" to (e.message ?: "not delegable"), "rule" to "PM-PMC-017")

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    @ExceptionHandler(MandateOutOfOrder::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onOutOfOrder(e: MandateOutOfOrder): Map<String, String> = mapOf("error" to (e.message ?: "out of order"))

    // Rule: PM-PMC-014
    @ExceptionHandler(NotInThisDeployment::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onNotInThisDeployment(e: NotInThisDeployment): Map<String, String> = mapOf("error" to (e.message ?: "not in this deployment"), "rule" to "PM-PMC-014")

    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}

class DelegatedPowersForbidden(val ruleId: String) : RuntimeException("refused by $ruleId")
