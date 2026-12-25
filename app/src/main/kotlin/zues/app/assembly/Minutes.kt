package zues.app.assembly

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.kernel.CivilDate
import zues.kernel.toSofiaDate
import zues.law.constantInForce
import zues.law.statutoryDeadline
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/**
 * The minutes of an assembly that met: the last day to draw them up ([dueOn]); whether that day has passed without them
 * ([overdue]); whether they came after it ([late]). No row says when they were drawn up — the day the protocol was
 * posted stands for it (the owner's, 2026-11-30), so minutes drawn up and not yet posted read as overdue.
 */
data class Minutes(val dueOn: CivilDate, val overdue: Boolean, val late: Boolean)

/**
 * [metOn] is the Sofia day of the sitting that opened. The last day is the one deadline utility's, under the law in
 * force on that day; where `law` holds no number for a day so early, there is none — a due day is never invented.
 */
// Rule: PM-GA-019
// Rule: PM-SYS-004
fun minutes(metOn: CivilDate, protocolPostedOn: CivilDate?, today: CivilDate): Minutes? {
    // TODO(legal): PM-GA-019 — the day the period came into force; a sitting before the catalogue's baseline has no due day.
    val days = constantInForce("GA_MINUTES_DAYS", metOn)?.value?.toInt() ?: return null
    val dueOn = statutoryDeadline(metOn, days, metOn)
    return Minutes(dueOn, overdue = protocolPostedOn == null && today > dueOn, late = protocolPostedOn != null && protocolPostedOn > dueOn)
}

/**
 * Derived when read (ADR-001): nothing is stored here. The overdue task is `compliance`'s: its sweep raises it from
 * [MinutesDue] (PM-GA-019's acceptance, "day 8 without minutes").
 */
@Service
class MinutesReading(private val sittings: SittingRepository, private val postings: ProtocolPostingRepository, private val clock: Clock) {

    /** None while no sitting of the assembly opened: it did not meet, so it has no minutes to draw up. */
    // Rule: PM-GA-019
    // Rule: PM-SYS-004
    @Transactional(readOnly = true)
    fun of(assemblyId: UUID): Minutes? {
        val sitting = sittings.findByAssemblyIdOrderBySessionNo(assemblyId).singleOrNull { it.quorumMet } ?: return null
        val posted = postings.findByAssemblyId(assemblyId)?.postedOn?.toString()
        return minutes(sitting.weighedOn.toString(), posted, toSofiaDate(clock.instant()))
    }
}

/**
 * An assembly that met and the minutes it owes (Rule: PM-GA-019): the Sofia day its sitting opened, the last day to draw
 * the minutes up under the [termCode] in force that day — [termDays] days, from [termSource] — and the day its protocol
 * was posted, which stands for the day they were drawn up (the owner's, 2026-11-30); none while unposted.
 */
data class MinutesOwed(
    val assemblyId: UUID,
    val metOn: LocalDate,
    val dueOn: LocalDate,
    val postedOn: LocalDate?,
    val termCode: String,
    val termDays: Int,
    val termSource: String,
)

/**
 * `assembly`'s published answer to "whose minutes are owed, and by when" — for `compliance` to raise its overdue task on
 * (Rule: PM-GA-019). It answers; raising the task, and when, is `compliance`'s. An assembly none of whose sittings opened
 * did not meet and owes none; one that met on a day `law` holds no period for is left out — a due day is never invented.
 */
@Service
class MinutesDue(private val sittings: SittingRepository, private val postings: ProtocolPostingRepository) {

    // Rule: PM-GA-019
    // Rule: PM-SYS-004
    @Transactional(readOnly = true)
    fun of(entranceId: UUID): List<MinutesOwed> =
        sittings.findByEntranceIdAndQuorumMetTrue(entranceId).groupBy { it.assemblyId }.mapNotNull { (assemblyId, opened) ->
            val metOn = opened.minBy { it.sessionNo }.weighedOn.toString()
            // TODO(legal): PM-GA-019 — the day the period came into force; a sitting before the catalogue's baseline has no due day.
            val term = constantInForce(MINUTES_DAYS, metOn) ?: return@mapNotNull null
            val days = term.value.toInt()
            MinutesOwed(
                assemblyId, LocalDate.parse(metOn), LocalDate.parse(statutoryDeadline(metOn, days, metOn)),
                postings.findByAssemblyId(assemblyId)?.postedOn, term.code, days, term.source,
            )
        }.sortedBy { it.metOn }

    private companion object {
        const val MINUTES_DAYS = "GA_MINUTES_DAYS"
    }
}
