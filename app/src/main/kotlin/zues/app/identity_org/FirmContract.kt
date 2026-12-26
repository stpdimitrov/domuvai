package zues.app.identity_org

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import zues.law.LegalDate
import zues.law.PMC_SUCCESSOR_ELECTION_MONTHS
import zues.law.numberOn
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/** A rule's warning on something recorded anyway: a SHOULD the record does not meet, said, never refused. */
data class LegalWarning(val rule: String, val message: String)

/**
 * The firm's management contract as its own mandate (`PMC`) records it, on [on] (Rule: PM-PMC-006): its first and its
 * last day — mandatory, and nothing carries it past the last — the cap in force on its first day, any warning, and the
 * legal note that no automatic renewal is applied. [mandateId] and the rest are absent where no firm's mandate is in
 * force that day, or the deployment is a self-managed one (PM-PMC-014).
 */
data class FirmContractStanding(
    val on: LocalDate,
    val mandateId: UUID? = null,
    val partyId: UUID? = null,
    val validFrom: LocalDate? = null,
    val validTo: LocalDate? = null,
    val maxTermMonths: Long? = null,
    val warnings: List<LegalWarning> = emptyList(),
    val renewal: String? = null,
)

/**
 * The cap on the firm's contract term (Rule: PM-PMC-006): the law module's number in force on the contract's first day
 * (PM-SYS-002), in months. Where [to] runs past it the term counts only to the cap (чл. 19 ал. 8 from 2023-09-29), and
 * a warning names the rule — never a refusal. From [PMC_SUCCESSOR_ELECTION_MONTHS] before the counted end, a reminder
 * that a new manager is to be elected (чл. 19 ал. 9) — again never a refusal. A day the law holds no number for is not
 * judged on another day's: no cap and no warning, no reminder.
 */
// Rule: PM-PMC-006
// TODO(legal): PM-PMC-006 — PMC_CONTRACT_MAX_TERM_MONTHS and PMC_SUCCESSOR_ELECTION_MONTHS are unconfirmed, and so is which reading of "within up to three months before" holds.
internal object FirmContractTerm {
    const val CAP = "PMC_CONTRACT_MAX_TERM_MONTHS"
    const val SUCCESSOR = PMC_SUCCESSOR_ELECTION_MONTHS
    const val RULE = "PM-PMC-006"
    /** The legal note on every firm's contract: a renewal is a new mandate from a new decision, never a clause of this one. */
    const val NO_AUTOMATIC_RENEWAL = "automatic renewal is void ($RULE): the contract ends on its last day, and a renewal is a new mandate recorded from a new decision"

    fun capMonths(from: LocalDate, lawOn: (String, LegalDate) -> Double = ::numberOn): Long? = months(CAP, from, lawOn)

    private fun months(code: String, on: LocalDate, lawOn: (String, LegalDate) -> Double): Long? =
        try {
            lawOn(code, on.toString()).also { check(it % 1.0 == 0.0) { "$code is not a whole number: $it" } }.toLong()
        } catch (e: NoSuchElementException) {
            null
        }

    /** The last day the term counts to: [to], or the cap's end where [to] runs past it. */
    fun countsTo(from: LocalDate, to: LocalDate, lawOn: (String, LegalDate) -> Double = ::numberOn): LocalDate {
        val cap = capMonths(from, lawOn) ?: return to
        return minOf(to, from.plusMonths(cap))
    }

    fun warnings(from: LocalDate, to: LocalDate, on: LocalDate = from, lawOn: (String, LegalDate) -> Double = ::numberOn): List<LegalWarning> {
        val cap = capMonths(from, lawOn)
        val end = countsTo(from, to, lawOn)
        val over = if (cap != null && to.isAfter(end)) {
            LegalWarning(RULE, "the firm's contract runs to $to, past the cap of $cap months in force on $from: recorded, but the term counts only to $end")
        } else {
            null
        }
        val lead = months(SUCCESSOR, on, lawOn)
        val remind = if (lead != null && !on.isBefore(end.minusMonths(lead)) && !on.isAfter(end)) {
            LegalWarning(RULE, "the firm's contract ends on $end: a new manager is to be elected within the $lead months before it ends — a reminder, nothing is refused")
        } else {
            null
        }
        return listOfNotNull(over, remind)
    }
}

/**
 * The firm's management contract beside the entrance's mandates (Rule: PM-PMC-006), read by whoever reads the mandates —
 * the policy decides as at today in Sofia, before anything is read. Nothing is stored or renewed from it.
 */
@Service
class FirmContracts(
    private val mandates: MandateStore,
    private val policy: Policy,
    private val clock: Clock,
    /** The deployment's mode (Rule: PM-PMC-014): a self-managed one has no firm, so no contract. */
    private val deployment: Deployment = Deployment.SELF_MANAGED,
) {
    // Rule: PM-PMC-006
    // Rule: PM-PMC-014
    // Rule: PM-SEC-001
    @Transactional(readOnly = true)
    fun read(by: Asking, entranceId: UUID, on: LocalDate?): MandateAnswer<FirmContractStanding> {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        val decision = policy.decide(by, Action.READ_MANDATES, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed) return MandateAnswer.Refused(decision.ruleId)
        val day = on ?: today
        if (!deployment.has(DeploymentFeature.PROFESSIONAL_MANAGER)) return MandateAnswer.Done(FirmContractStanding(day))
        val all = mandates.ofEntrance(entranceId)
        val firm = all.filter { it.body == FIRM && it.inForceOn(day, all) }.maxByOrNull { it.validFrom } ?: return MandateAnswer.Done(FirmContractStanding(day))
        return MandateAnswer.Done(
            FirmContractStanding(
                day, firm.id, firm.partyId, firm.validFrom, firm.validTo, FirmContractTerm.capMonths(firm.validFrom),
                FirmContractTerm.warnings(firm.validFrom, firm.validTo, day), FirmContractTerm.NO_AUTOMATIC_RENEWAL,
            ),
        )
    }

    private companion object {
        const val FIRM = "PMC"
    }
}

/** The firm's own mandate (`PMC`) in force in an entrance on a day, and the firm it names. */
data class FirmMandate(val mandateId: UUID, val firmId: UUID)

/**
 * Which firm manages an entrance on a day (Rule: PM-PMC-009): the firm's own mandate in force there that day, the
 * latest-begun where several are — or none, and none in a self-managed deployment, which has no firm (PM-PMC-014).
 * In-process only, for the firm's own ledger in `money`: it asks no policy, and is read in the scope of the entrance
 * asked about ([AskedEntrance]), never wider. What leaves it is two ids, nothing of the book.
 */
@Service
class FirmInForce(private val mandates: MandateStore, private val asked: AskedEntrance, private val deployment: Deployment) {

    // Rule: PM-PMC-009
    // Rule: PM-PMC-014
    fun of(entranceId: UUID, day: LocalDate): FirmMandate? {
        if (!deployment.has(DeploymentFeature.PROFESSIONAL_MANAGER)) return null
        return asked.read(entranceId) {
            val all = mandates.ofEntrance(entranceId)
            all.filter { it.body == StaffAssignment.FIRM_BODY && it.partyId != null && it.inForceOn(day, all) }.maxByOrNull { it.validFrom }
                ?.let { FirmMandate(it.id, it.partyId!!) }
        }
    }
}
