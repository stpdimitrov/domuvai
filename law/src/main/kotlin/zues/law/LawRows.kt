package zues.law

/**
 * Rule: PM-LAW-006, PM-SYS-001, PM-SYS-002 — a dated law row is a rule change too. Every dated value the law module
 * holds (a [Constant], a [MajorityRule], an [AbsenteeItemType], a [DelegableAct], an [AwaitingStart] figure) is released
 * like a catalogue version: only once a named human with legal sign-off approves it, the approval recording the ДВ
 * issue and article.
 *
 * Under the owner's decision [WITHOUT_SIGN_OFF_DECISION] ("Flag old versions, gate the next"), every row held when this
 * gate was built was recorded once, generated, in [HISTORICAL_ROWS_RESOURCE] as released without legal sign-off: it
 * keeps working and is flagged, never approved. That file is a frozen record — never regenerated to admit a new row.
 * A row added since needs a [LawRowSignOff] entry in [LAW_ROW_SIGN_OFFS]; `LawRowsTest`'s PM-LAW-006 gate fails the
 * build otherwise.
 */

/** A dated law row as the gate sees it: the table, and what makes it this figure — its code, value, day and whether it is verified. */
data class LawRow(val table: String, val key: String, val rule: String?) {
    /** One line of [HISTORICAL_ROWS_RESOURCE]: table, key, rule, tab-separated. */
    val line: String get() = "$table\t$key\t${rule ?: "—"}"
}

/** The classpath resource recording every row released without legal sign-off under the owner's decision of 2026-12-25. */
const val HISTORICAL_ROWS_RESOURCE: String = "/zues/law/rows-released-without-sign-off.tsv"

/** Rule: PM-LAW-006 — every dated law row, in table order. Changing a row's code, value, day or verified flag makes it a new row. */
fun lawRows(
    constants: List<Constant> = CONSTANTS,
    majorities: List<MajorityRule> = MAJORITY_RULES,
    absentee: List<AbsenteeItemType> = ABSENTEE_ITEM_TYPES,
    delegable: List<DelegableAct> = DELEGABLE_ACTS,
    awaiting: List<AwaitingStart> = AWAITING_START,
): List<LawRow> =
    constants.map { LawRow("CONSTANT", "${it.code}|${it.value}|${it.inForceFrom}|verified=${it.verified}", it.rule) } +
        majorities.map {
            LawRow(
                "MAJORITY",
                "${it.itemType}|${it.comparison} ${it.thresholdPct} of ${it.denominator}|${it.inForceFrom}|verified=${it.verified}" +
                    if (it.excludesRespondent) "|excludesRespondent" else "",
                it.rule,
            )
        } +
        absentee.map { LawRow("ABSENTEE", "${it.itemType}|${it.point}|${it.inForceFrom}|verified=${it.verified}", it.rule) } +
        delegable.map { LawRow("DELEGABLE", "${it.code}|${it.inForceFrom}", null) } +
        awaiting.map { LawRow("AWAITING_START", "${it.code}|${it.value}|${it.startsWhen}", it.rule) }

/** Rule: PM-LAW-006 — the approval of one law row, appended and never edited. */
data class LawRowSignOff(
    val table: String,
    val key: String,
    /** the named human with legal sign-off who approved it */
    val approvedBy: String?,
    /** the capacity in which they sign off legally — e.g. counsel's bar registration */
    val legalCapacity: String?,
    val approvedOn: LegalDate?,
    val sources: List<GazetteSource>,
    /** where the approval is recorded */
    val record: String,
)

internal val LAW_ROW_SIGN_OFFS: List<LawRowSignOff> = emptyList()   // Rule: PM-LAW-006 — append-only, oldest first

/** Rule: PM-LAW-006 — the sign-off state of a live row: approved, historical, or null when the gate refuses it. */
fun lawRowSignOff(row: LawRow, historical: Set<String>, signOffs: List<LawRowSignOff> = LAW_ROW_SIGN_OFFS): SignOff? {
    val entries = signOffs.filter { it.table == row.table && it.key == row.key }
    return when {
        entries.size == 1 && approvalRefusal("law row ${row.table} ${row.key}", entries.single()) == null -> SignOff.APPROVED
        entries.isEmpty() && row.line in historical -> SignOff.RELEASED_WITHOUT_SIGN_OFF
        else -> null
    }
}

/**
 * Rule: PM-LAW-006 — why the law rows may not be released, one reason per fault; empty when they may. [historical] is
 * the lines of [HISTORICAL_ROWS_RESOURCE]. A row stands without sign-off only as a line of that record; any other row
 * needs exactly one complete approval. Every historical line still names a live row, and every approval names one: the
 * record and the approvals are never edited to fit (PM-LAW-007 keeps the rows themselves).
 */
fun lawRowRefusals(
    rows: List<LawRow> = lawRows(),
    historical: Set<String>,
    signOffs: List<LawRowSignOff> = LAW_ROW_SIGN_OFFS,
): List<String> {
    val live = rows.map { it.line }.toSet()
    val liveKeys = rows.map { it.table to it.key }.toSet()
    return rows.flatMap { row ->
        val what = "law row ${row.table} ${row.key} (${row.rule ?: "no rule"})"
        val entries = signOffs.filter { it.table == row.table && it.key == row.key }
        when {
            entries.size > 1 -> listOf("$what has ${entries.size} sign-off entries — exactly one is needed")
            entries.size == 1 -> listOfNotNull(approvalRefusal(what, entries.single()))
            row.line in historical -> emptyList()
            else -> listOf(
                "$what is new since $WITHOUT_SIGN_OFF_DECISION: it ships only with a sign-off entry naming the approver, " +
                    "their legal capacity, the date, and the ДВ issue and article",
            )
        }
    }.distinct() +
        (historical - live).map { "the record of rows released without sign-off names $it, which no table holds — the record is never edited" } +
        signOffs.filter { (it.table to it.key) !in liveKeys }.map { "the sign-off of law row ${it.table} ${it.key} names no row any table holds" }
}

private fun approvalRefusal(what: String, s: LawRowSignOff): String? =
    approvalRefusal(what, s.approvedBy, s.legalCapacity, s.approvedOn, null, s.sources, s.record)
