package zues.app.identity_org

import org.springframework.beans.factory.annotation.Value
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
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * A professional manager's entry in the register kept in the ЕИСЕС, as the certificate gives it (Rule: PM-PMC-001): the
 * trader's ЕИК, the registration number and the last day it is valid. Each field may be missing: what is missing is
 * said only to whoever may record.
 */
data class RecordPmRegistration(
    val traderEik: String? = null,
    val registerNo: String? = null,
    val validUntil: LocalDate? = null,
    /** The day the certificate was received, from which the insurance term runs (PM-PMC-003); optional. */
    val receivedOn: LocalDate? = null,
)

/** An entry recorded on the firm's own mandate: added, never changed — a later entry supersedes it. */
data class PmRegistrationEntry(val entryId: UUID, val mandateId: UUID, val traderEik: String, val registerNo: String, val validUntil: LocalDate, val recordedAt: Instant, val receivedOn: LocalDate? = null)

/** How the firm's register entry stands on a day: valid through its last day, expired from the day after, or none recorded. */
enum class PmRegistrationStatus { VALID, EXPIRED, MISSING }

/**
 * The register entry of the firm that manages the entrance on [on] (Rule: PM-PMC-001). [pmRegistration] is EXPIRED or
 * MISSING where the company profile shows its blocking banner; it, [mandateId] and [entry] are absent where no firm's
 * mandate is in force that day — an entrance its own manager or board runs, which shows none.
 */
data class PmRegistrationStanding(
    val on: LocalDate,
    val pmRegistration: PmRegistrationStatus? = null,
    val mandateId: UUID? = null,
    val entry: PmRegistrationEntry? = null,
    /** The firm's liability insurance on [on] (Rule: PM-PMC-003); absent where no firm's mandate is in force. */
    val insurance: InsuranceStanding? = null,
    /** The renewal of [entry] on [on] (Rule: PM-PMC-002); absent where no entry is recorded. */
    val renewal: RegistrationRenewal? = null,
)

/** The firm's own mandate this entry was given to is some other office's: only a firm (PMC) is entered in the register. */
class NotTheFirmsMandate(message: String) : RuntimeException(message)

/** This module's own table of register entries, added to and read. [PmRegistrations] is its only writer. */
@Repository
class PmRegistrationStore(private val jdbc: JdbcClient) {

    // Rule: PM-PMC-001
    fun add(entranceId: UUID, entry: PmRegistrationEntry, by: Login?) {
        jdbc.sql(
            "INSERT INTO identity_org.pm_registration (id, entrance_id, mandate_id, trader_eik, register_no, valid_until, by_issuer, by_subject, at, received_on) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ).params(entry.entryId, entranceId, entry.mandateId, entry.traderEik, entry.registerNo, entry.validUntil, by?.issuer, by?.subject, Timestamp.from(entry.recordedAt), entry.receivedOn).update()
    }

    /** The entry that stands for the mandate: the one recorded last, or null when none is. */
    // Rule: PM-PMC-001
    fun latest(entranceId: UUID, mandateId: UUID): PmRegistrationEntry? =
        jdbc.sql(
            "SELECT id, mandate_id, trader_eik, register_no, valid_until, at, received_on FROM identity_org.pm_registration WHERE entrance_id = ? AND mandate_id = ? ORDER BY seq DESC LIMIT 1",
        ).params(entranceId, mandateId).query { rs, _ ->
            PmRegistrationEntry(
                rs.getObject("id", UUID::class.java), rs.getObject("mandate_id", UUID::class.java), rs.getString("trader_eik"), rs.getString("register_no"),
                rs.getObject("valid_until", LocalDate::class.java), rs.getTimestamp("at").toInstant(), rs.getObject("received_on", LocalDate::class.java),
            )
        }.optional().orElse(null)
}

/**
 * The professional manager's register entry (Rule: PM-PMC-001): a professional manager is a trader entered in the
 * register kept in the ЕИСЕС, and the entry's number and validity are stored on the firm's own mandate (`PMC`).
 * Recorded by whoever records the entrance's mandates — the deployment's administrator, by the same policy line — and
 * read by whoever reads them; the policy decides as at today in Sofia, before anything else is looked at, and a
 * signed-in refused attempt is an entry in the mandates' record (PM-SEC-004). Only in a professional deployment
 * (PM-PMC-014). Added, never edited: a renewed
 * certificate is a new entry that supersedes the last. The register itself is not consulted online.
 */
@Service
class PmRegistrations(
    private val entries: PmRegistrationStore,
    private val mandates: MandateStore,
    private val policy: Policy,
    private val acts: MandateActLog,
    private val clock: Clock,
    @Value("\${domuvai.auth.mode:}") mode: String = "",
    /** The deployment's mode (Rule: PM-PMC-014): a self-managed one has no firm, so no register entry. */
    private val deployment: Deployment = Deployment.SELF_MANAGED,
    /** The firm's liability insurance policies, judged beside the entry (Rule: PM-PMC-003). */
    private val insurances: PmInsuranceStore,
    /** The renewal's last day to apply and reminder stage (Rule: PM-PMC-002), computed by compliance. */
    private val renewals: RenewalDates,
) {
    private val open = mode.trim().equals("off", ignoreCase = true)

    // Rule: PM-PMC-001
    // Rule: PM-PMC-014
    // Rule: PM-SEC-001
    // Rule: PM-SEC-004
    @Transactional
    fun record(by: Asking, entranceId: UUID, mandateId: UUID, request: RecordPmRegistration): MandateAnswer<PmRegistrationEntry> {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        if (!(open && by.login == null && by.party == null)) {
            val decision = policy.decide(by, Action.RECORD_MANDATE, Resource.OfEntrance(entranceId), today)
            if (!decision.allowed || by.login == null) {
                by.login?.let { acts.record(MandateAct("RECORD_REFUSED", entranceId, it, GOVERNED_BY, mandateId, body = FIRM)) }
                return MandateAnswer.Refused(GOVERNED_BY)
            }
        }
        deployment.require(DeploymentFeature.PROFESSIONAL_MANAGER, "a professional manager's register entry")
        val mandate = mandates.ofEntrance(entranceId).firstOrNull { it.id == mandateId } ?: throw NoSuchElementException("the entrance has no mandate $mandateId")
        if (mandate.body != FIRM) throw NotTheFirmsMandate("only the firm's own mandate ($FIRM) carries an entry in the register of professional managers (PM-PMC-001)")
        val eik = request.traderEik.orEmpty().trim()
        require(EIK.matches(eik)) { "the trader's ЕИК is required: 9 or 13 digits" }
        val number = request.registerNo.orEmpty().filterNot { it.isISOControl() }.trim()
        require(number.isNotEmpty() && number.length <= REGISTER_NO_MAX) { "the registration number in the register is required, in at most $REGISTER_NO_MAX characters" }
        val until = requireNotNull(request.validUntil?.takeIf { it.year in 1900..2999 }) { "the last day the registration is valid is required" }
        val received = request.receivedOn?.also { require(it.year in 1900..2999 && !it.isAfter(until)) { "the day the certificate was received is not after its last valid day" } }
        val entry = PmRegistrationEntry(UUID.randomUUID(), mandateId, eik, number, until, clock.instant().truncatedTo(ChronoUnit.MICROS), received)
        entries.add(entranceId, entry, by.login)
        return MandateAnswer.Done(entry)
    }

    /**
     * How the register entry of the firm managing the entrance stands on [on] — today in Sofia if none is given
     * (PM-SYS-004): VALID up to and including its last day, EXPIRED from the day after, MISSING where none is recorded.
     * No firm's mandate in force that day — the entrance runs itself — and there is no status at all; nor in a
     * self-managed deployment, which has no firm (PM-PMC-014).
     */
    // Rule: PM-PMC-001
    // Rule: PM-PMC-002
    // Rule: PM-PMC-003
    // Rule: PM-PMC-014
    // Rule: PM-SEC-001
    @Transactional(readOnly = true)
    fun read(by: Asking, entranceId: UUID, on: LocalDate?): MandateAnswer<PmRegistrationStanding> {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        val decision = policy.decide(by, Action.READ_MANDATES, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed) return MandateAnswer.Refused(decision.ruleId)
        val day = on ?: today
        if (!deployment.has(DeploymentFeature.PROFESSIONAL_MANAGER)) return MandateAnswer.Done(PmRegistrationStanding(day))
        val all = mandates.ofEntrance(entranceId)
        val firm = all.filter { it.body == FIRM && it.inForceOn(day, all) }.maxByOrNull { it.validFrom } ?: return MandateAnswer.Done(PmRegistrationStanding(day))
        val entry = entries.latest(entranceId, firm.id)
        val status = when {
            entry == null -> PmRegistrationStatus.MISSING
            day.isAfter(entry.validUntil) -> PmRegistrationStatus.EXPIRED
            else -> PmRegistrationStatus.VALID
        }
        val insurance = insuranceStandingOn(day, entry?.receivedOn, insurances.ofMandate(entranceId, firm.id))
        return MandateAnswer.Done(PmRegistrationStanding(day, status, firm.id, entry, insurance, entry?.let { renewals.of(it.validUntil, day) }))
    }

    private companion object {
        val GOVERNED_BY = Action.RECORD_MANDATE.governedBy
        const val FIRM = "PMC"
        const val REGISTER_NO_MAX = 100
        val EIK = Regex("[0-9]{9}|[0-9]{13}")
    }
}
