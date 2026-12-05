package zues.app.assembly

import org.springframework.data.annotation.Id
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import zues.kernel.addCalendarDays
import zues.law.statutoryDeadline
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** The due day a task resumes with once its stays are lifted ([due]), and the days the stays were in force ([stayedDays]). */
data class ResumedDue(val due: ExecutionDue, val stayedDays: Int)

private fun nextDay(d: LocalDate): LocalDate = LocalDate.parse(addCalendarDays(d.toString(), 1))

/**
 * The due day a task's execution resumes with once a court's stays are lifted (чл. 40 ал. 3; the owner's answer on
 * #611): its due day [dueOn] plus the days the stays were in force, each from its order's day to the day before its
 * lifting, a day counted once where stays overlap. A stay ordered after the due day had passed — the due day as the
 * earlier stays moved it — adds nothing: the term had run out. While a stay is not lifted there is none: the term is
 * suspended. The days are counted on the civil calendar; the new day goes through the one deadline utility under the
 * law in force on the last lifting's day. Stays that add no day leave the due day as it was.
 */
// Rule: PM-GA-024
// Rule: PM-GA-025
// Rule: PM-SYS-004
// Rule: PM-SYS-005
fun resumedDue(dueOn: LocalDate, acts: List<CourtAct>): ResumedDue? {
    val liftedOn = acts.filter { it.kind == CourtActKind.LIFTING && it.lifts != null }.associate { it.lifts!! to it.actedOn }
    val stays = acts.filter { it.kind == CourtActKind.STAY }.sortedBy { it.actedOn }
    if (stays.isEmpty() || stays.any { it.id !in liftedOn }) return null
    var running = dueOn                    // the due day as the stays counted so far moved it
    var countedUntil: LocalDate? = null    // the first day no stay counted so far covers
    var stayedDays = 0
    val lines = stays.map { stay ->
        val lifted = liftedOn.getValue(stay.id)
        if (stay.actedOn > running) return@map "stay ${stay.id} ordered ${stay.actedOn}, after the due day $running had passed: adds nothing"
        var day = countedUntil?.takeIf { it > stay.actedOn } ?: stay.actedOn
        var days = 0
        while (day < lifted) { days++; day = nextDay(day) }
        countedUntil = maxOf(countedUntil ?: lifted, lifted)
        running = LocalDate.parse(addCalendarDays(running.toString(), days))
        stayedDays += days
        "stay ${stay.id} ordered ${stay.actedOn}, lifted $lifted: $days day(s)"
    }
    val on = liftedOn.values.max().toString()
    val due = if (stayedDays == 0) dueOn.toString() else statutoryDeadline(dueOn.toString(), stayedDays, on)
    return ResumedDue(dueWithBasis(due, "due $dueOn as posted; ${lines.joinToString("; ")}; $stayedDays stayed day(s) added under the law in force on $on; due $due"), stayedDays)
}

/**
 * The due day a task resumed with once the last of its stays was lifted ([liftingId]): [dueOn], the [stayedDays] added,
 * and how it was reached. One row per such lifting; neither the task nor this row is ever edited.
 */
@Table("execution_due_recomputed")
data class RecomputedDue(
    @Id val id: UUID,
    val entranceId: UUID,
    val taskId: UUID,
    val liftingId: UUID,
    val dueOn: LocalDate,
    val stayedDays: Int,
    val basis: String,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val recordedAt: Instant,
)

interface RecomputedDueRepository : ListCrudRepository<RecomputedDue, UUID> {
    fun findByEntranceIdOrderByRecordedAt(entranceId: UUID): List<RecomputedDue>
}

/** The due day a task resumed with, read beside the one its posting gave. */
data class RecomputedDueView(val dueOn: LocalDate, val stayedDays: Int, val liftingId: UUID, val basis: String, val basisHash: String, val lawVersion: String, val engineVersion: String)

fun RecomputedDue.view() = RecomputedDueView(dueOn, stayedDays, liftingId, basis, basisHash, lawVersion, engineVersion)
