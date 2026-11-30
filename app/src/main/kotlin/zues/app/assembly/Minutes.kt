package zues.app.assembly

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.kernel.CivilDate
import zues.kernel.toSofiaDate
import zues.law.constantInForce
import zues.law.statutoryDeadline
import java.time.Clock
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

/** Derived when read (ADR-001): nothing is stored. No compliance task is raised from it — there is no module to hold one. */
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
