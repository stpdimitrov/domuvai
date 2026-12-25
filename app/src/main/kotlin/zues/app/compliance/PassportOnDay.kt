package zues.app.compliance

import java.time.LocalDate
import java.util.UUID

/** How an entrance's technical passport stands on a legal date, as legal health reads it: none, valid, or expired. */
enum class PassportState { NONE, VALID, EXPIRED }

/** The standing on [on], with the validity the current passport states ([validUntil]; null where it states none or there is none). */
data class PassportOnDay(val on: LocalDate, val state: PassportState, val validUntil: LocalDate?)

/**
 * The port maintenance answers the passport's standing through (Rule: PM-MNT-005, PM-SYS-008). Compliance imports no
 * maintenance type — maintenance already imports compliance's scheduled tasks, so the dependency points this way only
 * (ADR-003). The read is ungated: the caller holds the gate (legal health's READ_DEVIATIONS).
 */
fun interface PassportStandingSource {
    fun standingOn(entranceId: UUID, on: LocalDate): PassportOnDay
}
