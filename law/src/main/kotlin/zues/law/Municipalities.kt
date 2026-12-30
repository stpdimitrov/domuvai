package zues.law

import java.time.LocalDate
import java.time.MonthDay

/**
 * Rule: PM-REG-006 — the users statement under ЗМДТ чл. 67 ал. 15: each municipality sets its own due day and template,
 * so there is no national figure. Read as in docs/legal/assumptions-2026-12-30.md §A7 (our assumption, not counsel's).
 *
 * [municipality] is its EKATTE municipality code, three Latin capitals and two digits (SOF46 is Столична община) — not a
 * settlement's five-digit code. [dueMonthDay] is "MM-DD", a day every year has. A row is in force from
 * [validFrom] to [validTo], both included; no [validTo] leaves it open. Closing an open row to add its successor keeps
 * its sign-off: [validTo] is no part of the sign-off key, as a dated [Constant] has no end at all.
 */
data class ZmdtStatementRow(
    val municipality: String,
    val dueMonthDay: String,
    val ordinanceReference: String,
    val validFrom: LegalDate,
    val validTo: LegalDate?,
    val verified: Boolean = false,
)

/** The form of an EKATTE municipality code, as the table keys it — no legal number. Rule: PM-REG-006 */
val MUNICIPALITY_CODE = Regex("^[A-Z]{3}[0-9]{2}$")

/** Rule: PM-REG-006 — a table of those rows, refused when it is built if two rows of one municipality share a day. */
class ZmdtStatementTable(rows: List<ZmdtStatementRow>) {

    val rows: List<ZmdtStatementRow> = rows.toList()

    init {
        this.rows.forEach {
            require(MUNICIPALITY_CODE.matches(it.municipality)) { "a municipality is its EKATTE municipality code, as SOF46: $it" }
            require(it.ordinanceReference.isNotBlank()) { "a row names its ordinance: $it" }
            require(MonthDay.parse("--${it.dueMonthDay}") != MonthDay.of(2, 29)) { "a due day falls in every year: $it" }
            LocalDate.parse(it.validFrom)
            it.validTo?.let { to -> require(LocalDate.parse(to) >= LocalDate.parse(it.validFrom)) { "a row ends before it starts: $it" } }
        }
        this.rows.groupBy { it.municipality }.forEach { (municipality, own) ->
            own.sortedBy { it.validFrom }.zipWithNext { earlier, later ->
                require(earlier.validTo != null && earlier.validTo < later.validFrom) {
                    "overlapping rows for municipality $municipality: from ${earlier.validFrom} and from ${later.validFrom}"
                }
            }
        }
    }

    /** The row of [municipality] in force on the legal date [on], or none — no due day is assumed. Rule: PM-SYS-002 */
    fun inForce(municipality: String, on: LegalDate): ZmdtStatementRow? =
        rows.singleOrNull { it.municipality == municipality && it.validFrom <= on && (it.validTo == null || on <= it.validTo) }
}

// Rule: PM-REG-006, PM-LAW-007 — empty until a municipality's published ordinance is in hand. A row added here is
// unverified, carries TODO(legal): PM-REG-006 and needs its own sign-off entry (PM-LAW-006).
val ZMDT_USERS_STATEMENTS: ZmdtStatementTable = ZmdtStatementTable(emptyList())
