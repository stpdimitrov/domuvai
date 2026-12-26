package zues.app.compliance

import org.springframework.stereotype.Component
import zues.app.identity_org.ComingTerm
import zues.app.identity_org.RegistrationRenewal
import zues.app.identity_org.RenewalDates
import zues.app.identity_org.StatedTerm
import zues.app.identity_org.TermStart
import zues.app.identity_org.TermUnit
import zues.law.MUNICIPAL_CHANGE_TERM_DAYS
import zues.law.REGISTRATION_RENEWAL_APPLY_BEFORE_MONTHS
import zues.law.awaitingStart
import zues.law.constantInForce
import java.time.LocalDate

private fun unitOf(code: String) = if (code == MUNICIPAL_CHANGE_TERM_DAYS) TermUnit.DAYS else TermUnit.MONTHS

/** The term of [code] in force on [on] (PM-SYS-002), as a reader is told it, or none. */
// Rule: PM-REG-001, PM-REG-002, PM-PMC-002
internal fun statedTerm(code: String, on: LocalDate): StatedTerm? =
    constantInForce(code, on.toString())?.let { StatedTerm(it.value.toInt(), unitOf(code), it.source, it.verified) }

/** The ordinance's term of [code] still waiting for its start, or none. */
// Rule: PM-REG-001, PM-REG-002, PM-PMC-002
internal fun comingTerm(code: String): ComingTerm? =
    awaitingStart(code)?.let { ComingTerm(it.value.toInt(), unitOf(code), it.source, TermStart.NOT_SET, it.startsWhen) }

/** The renewal of a register entry, from the same readings the renewal task and its reminder stage use. */
@Component
class RegistrationRenewalDates : RenewalDates {
    // Rule: PM-PMC-002
    // TODO(legal): PM-PMC-002 — the reminder days and the month to apply are unconfirmed; the latter's start is open.
    override fun of(validUntil: LocalDate, on: LocalDate): RegistrationRenewal {
        val reminders = renewalReminders(on)?.second.orEmpty()
        return RegistrationRenewal(
            validUntil,
            renewalApplyBy(validUntil, on)?.first,
            reminderStage(renewalAnchor(validUntil, on), on, reminders),
            statedTerm(REGISTRATION_RENEWAL_APPLY_BEFORE_MONTHS, on),
            comingTerm(REGISTRATION_RENEWAL_APPLY_BEFORE_MONTHS),
        )
    }
}
