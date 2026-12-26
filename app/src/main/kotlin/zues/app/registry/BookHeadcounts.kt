package zues.app.registry

import org.springframework.stereotype.Service
import zues.app.policy.Action
import zues.app.policy.Asking
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/**
 * What the book declares of a unit's persons on a date: how many, never who. [childrenUnder6] is the residents the
 * management and maintenance charges of the date's period do not count (PM-FEE-005), read as a charge run reads them.
 */
data class DeclaredHeadcount(val unitId: UUID, val designation: String, val occupants: Int, val childrenUnder6: Int)

/**
 * The charge run a headcount is read for: its billing [period] and its [legalDate]. A run's legal date may fall outside
 * its period, so the period is given, never derived from the date — the children not counted are the period's
 * (PM-FEE-005), the units and persons the book holds are as of the date.
 */
data class HeadcountAsOf(val period: YearMonth, val legalDate: LocalDate)

/**
 * The registry's published read of what the book declares of each unit's persons, for a person reading it (Rule:
 * PM-BOOK-006, PM-BOOK-007): the decision is the book's own, [Action.READ_BOOK], never the caller's, and every answer
 * is on the book's record. [Units] gives the same counts to a charge run, which is no person's read.
 */
interface BookHeadcounts {
    /**
     * For the run [asOf]. With no run there is nothing to read as of, and the reader is still answered: refused as for
     * any other date, or given nothing.
     */
    fun declared(entranceId: UUID, who: Asking, asOf: HeadcountAsOf?): BookAnswer<List<DeclaredHeadcount>>
}

@Service
class BookHeadcountsAdapter(
    private val units: Units,
    private val household: HouseholdCounting,
    private val access: BookAccessService,
) : BookHeadcounts {
    // Rule: PM-BOOK-006
    // Rule: PM-BOOK-007
    // Rule: PM-SEC-004
    // Rule: PM-BOOK-012
    // Rule: PM-FEE-005
    override fun declared(entranceId: UUID, who: Asking, asOf: HeadcountAsOf?): BookAnswer<List<DeclaredHeadcount>> =
        if (asOf == null) {
            access.unserved(entranceId, who, BookAccessKind.HEADCOUNT_READ, Action.READ_BOOK, PURPOSE, emptyList())
        } else {
            val on = asOf.legalDate
            access.standing(entranceId, who, BookAccessKind.HEADCOUNT_READ, Action.READ_BOOK, on, PURPOSE) {
                // the run's own period, read on its legal date, as the run read it (ChargeRunService); a child is
                // counted from the month of birth on record, by the hand-set flag only where none is
                val notCounted = household.forPeriod(entranceId, asOf.period, on).filter { !it.counted }.groupingBy { it.unitId }.eachCount()
                units.forEntrance(entranceId, on).map { DeclaredHeadcount(it.unitId, it.designation, it.occupants, notCounted[it.unitId] ?: 0) }
            }
        }

    companion object {
        const val PURPOSE = "the period's headcount check"
    }
}
