package zues.app.identity_org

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
import zues.law.PMC_INSURANCE_CONCLUDE_DAYS
import zues.law.PMC_INSURANCE_SUBMIT_DAYS
import zues.law.constantOn
import zues.law.statutoryDeadline
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/** A liability insurance policy as recorded (Rule: PM-PMC-003); each field may be missing, said only to whoever may record. */
data class RecordPmInsurance(
    val insurer: String? = null,
    val policyNo: String? = null,
    val coverFrom: LocalDate? = null,
    val coverTo: LocalDate? = null,
    val concludedOn: LocalDate? = null,
    /** The day the policy was submitted; none while it is not. */
    val submittedOn: LocalDate? = null,
    /** The policy record this one corrects; none for a new policy. */
    val supersedes: UUID? = null,
)

/** A policy on the firm's own mandate: added, never changed — a correction is a new record superseding it. */
data class InsurancePolicy(
    val policyId: UUID, val mandateId: UUID, val insurer: String, val policyNo: String, val coverFrom: LocalDate, val coverTo: LocalDate,
    val concludedOn: LocalDate, val submittedOn: LocalDate?, val supersedes: UUID?, val recordedAt: Instant,
)

enum class InsuranceStatus { COMPLIANT, NON_COMPLIANT }

/** Why the firm is NON_COMPLIANT: a day without cover, a policy concluded or submitted after its term. */
enum class InsuranceBreach { GAP, LATE_CONCLUSION, LATE_SUBMISSION }

/** The firm's insurance on [on]: its [status], every breach found, and the policies that stand (Rule: PM-PMC-003). */
data class InsuranceStanding(val on: LocalDate, val status: InsuranceStatus, val breaches: List<InsuranceBreach>, val policies: List<InsurancePolicy>)

/** The last day of one of PM-PMC-003's terms counted from [from], under the law in force on [from]. */
fun interface InsuranceTerm { fun lastDay(from: LocalDate): LocalDate }

// Rule: PM-PMC-003
// TODO(legal): PM-PMC-003 — the 15- and 7-day terms are the catalogue's, unconfirmed; they are read from zues.law.
private fun lawTerm(code: String) = InsuranceTerm { from ->
    LocalDate.parse(statutoryDeadline(from.toString(), constantOn(code, from.toString()).value.toInt(), from.toString()))
}
val CONCLUDE_TERM: InsuranceTerm = lawTerm(PMC_INSURANCE_CONCLUDE_DAYS)
val SUBMIT_TERM: InsuranceTerm = lawTerm(PMC_INSURANCE_SUBMIT_DAYS)

/** The records that stand: those no later record supersedes. */
fun standingPolicies(records: List<InsurancePolicy>): List<InsurancePolicy> {
    val superseded = records.mapNotNull { it.supersedes }.toSet()
    return records.filter { it.policyId !in superseded }
}

/**
 * How the firm's liability insurance stands on [on] (Rule: PM-PMC-003) — pure. Only policies concluded by [on] count,
 * and a policy covers from the later of its first day and the day it was concluded. NON_COMPLIANT where:
 * - GAP: no policy covers [on], unless the conclusion term after [receivedOn] has not run and no cover has yet begun;
 *   with no day of receipt recorded, no such grace is given — the strictest reading;
 * - LATE_CONCLUSION: the conclusion term after [receivedOn] has run and no policy was concluded within it;
 * - LATE_SUBMISSION: the submission term after a policy's conclusion has run and it was not submitted within it.
 * A late conclusion or submission stands for the certificate once it occurred: the rule names no cure.
 */
// Rule: PM-PMC-003
fun insuranceStandingOn(
    on: LocalDate, receivedOn: LocalDate?, records: List<InsurancePolicy>,
    conclude: InsuranceTerm = CONCLUDE_TERM, submit: InsuranceTerm = SUBMIT_TERM,
): InsuranceStanding {
    val known = standingPolicies(records).filter { !it.concludedOn.isAfter(on) }
    fun startOf(p: InsurancePolicy) = maxOf(p.coverFrom, p.concludedOn)
    val concludeBy = receivedOn?.let(conclude::lastDay)
    val covered = known.any { !on.isBefore(startOf(it)) && !on.isAfter(it.coverTo) }
    val firstCover = known.minOfOrNull(::startOf)
    val grace = concludeBy != null && !on.isAfter(concludeBy) && (firstCover == null || on.isBefore(firstCover))
    val breaches = buildList {
        if (!covered && !grace) add(InsuranceBreach.GAP)
        if (concludeBy != null && on.isAfter(concludeBy) && known.none { !it.concludedOn.isAfter(concludeBy) }) add(InsuranceBreach.LATE_CONCLUSION)
        if (known.any { p -> submit.lastDay(p.concludedOn).let { by -> on.isAfter(by) && (p.submittedOn == null || p.submittedOn.isAfter(by)) } }) {
            add(InsuranceBreach.LATE_SUBMISSION)
        }
    }
    return InsuranceStanding(on, if (breaches.isEmpty()) InsuranceStatus.COMPLIANT else InsuranceStatus.NON_COMPLIANT, breaches, known)
}

/** This module's own table of insurance policies, added to and read. [PmInsurances] is its only writer. */
@Repository
class PmInsuranceStore(private val jdbc: JdbcClient) {

    // Rule: PM-PMC-003
    fun add(entranceId: UUID, p: InsurancePolicy, by: Login?) {
        jdbc.sql(
            "INSERT INTO identity_org.pm_insurance (id, entrance_id, mandate_id, supersedes, insurer, policy_no, cover_from, cover_to, concluded_on, submitted_on, by_issuer, by_subject, at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ).params(p.policyId, entranceId, p.mandateId, p.supersedes, p.insurer, p.policyNo, p.coverFrom, p.coverTo, p.concludedOn, p.submittedOn, by?.issuer, by?.subject, Timestamp.from(p.recordedAt)).update()
    }

    /** Every policy record of the mandate, in the order recorded, superseded ones too. */
    // Rule: PM-PMC-003
    fun ofMandate(entranceId: UUID, mandateId: UUID): List<InsurancePolicy> =
        jdbc.sql(
            "SELECT id, mandate_id, insurer, policy_no, cover_from, cover_to, concluded_on, submitted_on, supersedes, at FROM identity_org.pm_insurance WHERE entrance_id = ? AND mandate_id = ? ORDER BY seq",
        ).params(entranceId, mandateId).query { rs, _ ->
            InsurancePolicy(
                rs.getObject("id", UUID::class.java), rs.getObject("mandate_id", UUID::class.java), rs.getString("insurer"), rs.getString("policy_no"),
                rs.getObject("cover_from", LocalDate::class.java), rs.getObject("cover_to", LocalDate::class.java), rs.getObject("concluded_on", LocalDate::class.java),
                rs.getObject("submitted_on", LocalDate::class.java), rs.getObject("supersedes", UUID::class.java), rs.getTimestamp("at").toInstant(),
            )
        }.list()
}

/**
 * The firm's professional liability insurance policies (Rule: PM-PMC-003), recorded on the firm's own mandate beside
 * its register entry, by the same policy line as the entry (RECORD_MANDATE) and with the same refusal record
 * (PM-SEC-004). Only in a professional deployment (PM-PMC-014). Added, never edited: a correction — the day it was
 * submitted, say — is a new record superseding the last. The insurer is not consulted.
 */
@Service
class PmInsurances(
    private val policies: PmInsuranceStore,
    private val mandates: MandateStore,
    private val policy: Policy,
    private val acts: MandateActLog,
    private val clock: Clock,
    private val deployment: Deployment = Deployment.SELF_MANAGED,
) {

    // Rule: PM-PMC-003
    // Rule: PM-PMC-014
    // Rule: PM-SEC-001
    // Rule: PM-SEC-004
    @Transactional
    fun record(by: Asking, entranceId: UUID, mandateId: UUID, request: RecordPmInsurance): MandateAnswer<InsurancePolicy> {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        val decision = policy.decide(by, Action.RECORD_MANDATE, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed || by.login == null) {
            by.login?.let { acts.record(MandateAct("RECORD_REFUSED", entranceId, it, GOVERNED_BY, mandateId, body = FIRM)) }
            return MandateAnswer.Refused(GOVERNED_BY)
        }
        deployment.require(DeploymentFeature.PROFESSIONAL_MANAGER, "a professional manager's liability insurance")
        val mandate = mandates.ofEntrance(entranceId).firstOrNull { it.id == mandateId } ?: throw NoSuchElementException("the entrance has no mandate $mandateId")
        if (mandate.body != FIRM) throw NotTheFirmsMandate("only the firm's own mandate ($FIRM) carries its liability insurance (PM-PMC-003)")
        fun text(v: String?, what: String, max: Int) = v.orEmpty().filterNot { it.isISOControl() }.trim().also { require(it.isNotEmpty() && it.length <= max) { "$what is required, in at most $max characters" } }
        fun day(v: LocalDate?, what: String) = requireNotNull(v?.takeIf { it.year in 1900..2999 }) { "$what is required" }
        val insurer = text(request.insurer, "the insurer", 200)
        val number = text(request.policyNo, "the policy number", 100)
        val from = day(request.coverFrom, "the policy's first day of cover")
        val to = day(request.coverTo, "the policy's last day of cover")
        require(!to.isBefore(from)) { "the last day of cover is not before the first" }
        val concluded = day(request.concludedOn, "the day the policy was concluded")
        require(!concluded.isAfter(today)) { "the day the policy was concluded is not after today" }
        val submitted = request.submittedOn?.let { day(it, "the day submitted") }
        require(submitted == null || (!submitted.isBefore(concluded) && !submitted.isAfter(today))) { "the day submitted is between the day concluded and today" }
        request.supersedes?.let { old ->
            val records = policies.ofMandate(entranceId, mandateId)
            require(old in standingPolicies(records).map { it.policyId }) { "the policy record superseded is one of this mandate's that stands" }
        }
        val p = InsurancePolicy(UUID.randomUUID(), mandateId, insurer, number, from, to, concluded, submitted, request.supersedes, clock.instant().truncatedTo(ChronoUnit.MICROS))
        policies.add(entranceId, p, by.login)
        return MandateAnswer.Done(p)
    }

    private companion object {
        val GOVERNED_BY = Action.RECORD_MANDATE.governedBy
        const val FIRM = "PMC"
    }
}
