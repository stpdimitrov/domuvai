package zues.app.identity_org

import java.time.LocalDate

/** What a statutory term's length is counted in. */
enum class TermUnit { MONTHS, DAYS }

/** A term the law holds in force: its length, unit and source citation; [confirmed] is false for an unverified figure. */
data class StatedTerm(val length: Int, val unit: TermUnit, val source: String, val confirmed: Boolean)

/** Whether the first day of a coming term is known. Only an open start is held today. */
enum class TermStart { NOT_SET }

/** A term of the ordinance still waiting for its start: not in force on any day, unconfirmed, and why it waits. */
data class ComingTerm(val length: Int, val unit: TermUnit, val source: String, val start: TermStart, val startsWhen: String)

/**
 * The renewal of one register entry as it stands on a day (Rule: PM-PMC-002): due on the entry's valid-until; [lastDay]
 * to apply — counted on [coming] while no [term] is in force — and the reminder stage, days before [lastDay] (before
 * [dueOn] where no last day is held). Each is absent where the law holds nothing for it.
 */
data class RegistrationRenewal(
    val dueOn: LocalDate,
    val lastDay: LocalDate?,
    val reminderDays: Int?,
    val term: StatedTerm?,
    val coming: ComingTerm?,
)

/** The renewal dates of a register entry. Declared here, computed by compliance, which holds the renewal task. */
fun interface RenewalDates {
    // Rule: PM-PMC-002
    fun of(validUntil: LocalDate, on: LocalDate): RegistrationRenewal
}
