package zues.law

/**
 * Rule: PM-LAW-006, PM-SYS-001, PM-SYS-002 — a dated law row is a rule change too. Every dated value the law module
 * holds (a [Constant], a [MajorityRule], an [AbsenteeItemType], a [DelegableAct], an [AwaitingStart] figure, a [ZmdtStatementRow]) is released
 * like a catalogue version: only once a named human with legal sign-off approves it, the approval recording the ДВ
 * issue and article.
 *
 * Under the owner's decision [WITHOUT_SIGN_OFF_DECISION] ("Flag old versions, gate the next"), every row held when this
 * gate was built was recorded once, generated, in [HISTORICAL_ROWS_RESOURCE] as released without legal sign-off: it
 * keeps working and is flagged, never approved. That file is a frozen record — never regenerated to admit a new row.
 * A row added since needs a [LawRowSignOff] entry in [LAW_ROW_SIGN_OFFS]; `LawRowsTest`'s PM-LAW-006 gate fails the
 * build otherwise. An entry is an approval, or — as [SignOff.RELEASED_WITHOUT_SIGN_OFF] — the record of an owner's
 * decision to release that one row without legal sign-off: the owner named, no approver or legal capacity, the decision
 * quoted with its date and time, and the ДВ issue and article. Such a row is flagged, never approved.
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
    zmdt: List<ZmdtStatementRow> = ZMDT_USERS_STATEMENTS.rows,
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
        awaiting.map { LawRow("AWAITING_START", "${it.code}|${it.value}|${it.startsWhen}", it.rule) } +
        zmdt.map {
            LawRow("ZMDT_STATEMENT", "${it.municipality}|${it.dueMonthDay}|${it.ordinanceReference}|${it.validFrom}|verified=${it.verified}", "PM-REG-006")
        }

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
    /** where the approval is recorded or, released without sign-off, what was decided instead and on what evidence */
    val record: String,
    val signOff: SignOff = SignOff.APPROVED,
    /** released without sign-off: the owner who decided it */
    val owner: String? = null,
    /** released without sign-off: the owner's decision quoted, with its date and time (yyyy-MM-dd HH:mm) */
    val ownerDecision: String? = null,
)

private val DECIDED_AT = Regex("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}""")
private val QUOTED = Regex("""["“„][^"“”„]+["”“]""")

/**
 * Rule: PM-LAW-006, PM-PMC-017 — the DELEGABLE rows the owner released on 2026-12-26 (LAW-DELEG, #1261), frozen as
 * written: never derived from [DELEGABLE_ACTS], so an act added there later has no entry and the gate refuses it until
 * its own sign-off is appended.
 */
private val RELEASED_DELEGABLE_KEYS: List<String> = listOf(
    "READ_BOOK|2026-09-03", "READ_UNIT_BOOK_DATA|2026-09-03", "DISCLOSE_BOOK|2026-09-03", "ANONYMISE_BOOK|2026-09-03",
    "RECORD_DECLARATION|2026-09-03", "ENTER_BOOK|2026-09-03", "REGISTER_PARTY|2026-09-03",
    "CONVENE_ASSEMBLY|2026-09-03", "RECORD_PROXY|2026-09-03", "KEEP_REGISTER|2026-09-03", "OPEN_SITTING|2026-09-03",
    "RECORD_VOTE|2026-09-03", "READ_ASSEMBLY|2026-09-03", "READ_VOTES|2026-09-03", "READ_CONCENTRATION|2026-09-03",
    "READ_POSTED_NOTICES|2026-09-03", "RECORD_PROTOCOL_ARCHIVE|2026-09-03", "READ_BINDING_DECISIONS|2026-09-03",
    "READ_PAPER_DECISION_READS|2026-09-03", "READ_HOUSE_RULES|2026-09-03", "READ_UNIT_CHARGES|2026-09-03",
    "READ_UNIT_OWNER_DEBTS|2026-09-03", "READ_ENTRANCE_ARREARS|2026-09-03", "READ_FUND|2026-09-03",
    "READ_FUND_PARTIES|2026-09-03", "RECORD_PAPER_HANDOVER|2026-09-03", "LIST_ENTRANCE|2026-09-03",
    "READ_UNITS|2026-09-03", "READ_MANDATES|2026-09-03", "READ_STAFF_ASSIGNMENTS|2026-09-03",
    "READ_DEVIATIONS|2026-09-03", "FILE_FOUNDING_EVIDENCE|2026-09-03", "RECORD_WORK_ORDER|2026-09-03",
    "READ_WORK_ORDERS|2026-09-03", "READ_OBLIGATIONS|2026-09-03", "KEEP_OBLIGATIONS|2026-09-03",
    "RECORD_SUBJECT_REQUEST|2026-09-03", "READ_SUBJECT_REQUESTS|2026-09-03", "RECORD_BREACH|2026-09-03",
    "READ_BREACHES|2026-09-03", "RECORD_MUNICIPAL_ACCESS|2026-09-03", "SET_PROCESSING_MODE|2026-09-03",
    "READ_PROCESSING_MODE|2026-09-03", "ASK_AGENT|2026-09-03", "ESCALATE_TO_MANAGER|2026-09-03",
    "READ_ESCALATIONS|2026-09-03", "READ_RISK_BOARD|2026-09-03",
)

internal val LAW_ROW_SIGN_OFFS: List<LawRowSignOff> = listOf(   // Rule: PM-LAW-006 — append-only, oldest first
    // PM-FUND-002 — the 2026 national minimum wage. Released on the owner's decision, not counsel's approval; verified stays false.
    LawRowSignOff(
        "CONSTANT", "$MINIMUM_WAGE_MINOR|62020|2026-01-01|verified=false",
        null, null, null,
        listOf(GazetteSource("ПМС № 243 от 13.11.2025", "ДВ бр. 98/2025", "чл. 1")),
        "$NO_SIGN_OFF released on the owner's decision, never counsel's approval (PR #1182). The ДВ issue, бр. 98 от " +
            "18.11.2025, was confirmed from two secondary sources — Bloomberg Tax (\"Decree No. 243 of 11/13/25, Official " +
            "Gazette No. 98\", published Nov. 18) and trudipravo.bg (\"обн. ДВ, бр. 98 от 18.11.2025 г.\") — not from the " +
            "gazette itself, which was not opened (dv.parliament.bg unreachable).",
        SignOff.RELEASED_WITHOUT_SIGN_OFF,
        owner = "Stoyan",
        ownerDecision = "Stoyan, 2026-12-26 21:35, project chat: \"Lawyer answers will not come. Take all recommended instead.\"",
    ),
) + RELEASED_DELEGABLE_KEYS.map { key ->
    // PM-PMC-017 — each delegable act, released with the recommended answer to #957 (row 1.2), never counsel's approval.
    // The articles are the citation column of the recommended answer's row 1.2.
    LawRowSignOff(
        "DELEGABLE", key,
        null, null, null,
        listOf(GazetteSource("ЗУЕС", "ДВ бр. 82/2023", "чл. 19 ал. 8; чл. 11 ал. 1 т. 11 б. „а“; чл. 23 ал. 3 и 4")),
        "$NO_SIGN_OFF $DELEGATION_SOURCE. Issue #957 is answered by recommendation, not by counsel; PM-PMC-017 stays unverified.",
        SignOff.RELEASED_WITHOUT_SIGN_OFF,
        owner = "Stoyan",
        ownerDecision = "Stoyan, 2026-12-26 21:35, project chat: \"Lawyer answers will not come. Take all recommended instead.\"",
    )
} + LawRowSignOff(
    // PM-PMC-017 — keeping the accounts, delegable since the чл. 410 claim is an act of its own (POL-410, #1263).
    "DELEGABLE", "KEEP_ACCOUNTS|2026-09-03",
    null, null, null,
    listOf(GazetteSource("ЗУЕС", "ДВ бр. 82/2023", "чл. 19 ал. 8; чл. 11 ал. 1 т. 11 б. „а“; чл. 23 ал. 3 и 4")),
    "$NO_SIGN_OFF $DELEGATION_SOURCE. Released once the claim was split off it (#1263); PM-PMC-017 stays unverified.",
    SignOff.RELEASED_WITHOUT_SIGN_OFF,
    owner = "Stoyan",
    ownerDecision = "Stoyan, 2026-12-26 21:28, project chat: \"Take all recommended answers\"",
) + LawRowSignOff(
    // PM-FUND-002 — the 2027 national minimum wage. Released on the owner's decision, not counsel's approval; verified stays false.
    "CONSTANT", "$MINIMUM_WAGE_MINOR|66000|2027-01-01|verified=false",
    null, null, null,
    listOf(GazetteSource("ПМС № 235 от 29.10.2026", "ДВ бр. 100/2026", "чл. 1")),
    "$NO_SIGN_OFF released on the owner's decision, never counsel's approval (claim #1443). The amount, decree and issue " +
        "were read in secondary sources (БСК, bia-bg.com/news/view/36791, among others), not in the gazette, which was not " +
        "opened. A departure: docs/legal/assumptions-2026-12-30.md §A1 says to wait for the gazette; the owner's instruction of " +
        "2026-12-30 (\"Don't wait legal or my answers\") overrides it, and the figure stays unverified. The article, чл. 1, " +
        "was not read either: it is assumed from the form of the 2026 decree.",
    SignOff.RELEASED_WITHOUT_SIGN_OFF,
    owner = "Stoyan",
    ownerDecision = "Stoyan, 2026-12-30, project chat, as recorded in claim #1443 (opened 2026-12-30 14:27 UTC): " +
        "\"Continue with the implementation of Backend and Frontend. Take recommended answers. Don't wait legal or my answers.\"",
)

/** Rule: PM-LAW-006 — the sign-off state of a live row: approved, historical, or null when the gate refuses it. */
fun lawRowSignOff(row: LawRow, historical: Set<String>, signOffs: List<LawRowSignOff> = LAW_ROW_SIGN_OFFS): SignOff? {
    val entries = signOffs.filter { it.table == row.table && it.key == row.key }
    return when {
        entries.size == 1 && approvalRefusal("law row ${row.table} ${row.key}", entries.single()) == null -> entries.single().signOff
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

private fun approvalRefusal(what: String, s: LawRowSignOff): String? = when (s.signOff) {
    SignOff.APPROVED -> if (s.owner != null || s.ownerDecision != null) "$what is approved but cites an owner's decision — record it as approved or not"
        else approvalRefusal(what, s.approvedBy, s.legalCapacity, s.approvedOn, null, s.sources, s.record)
    SignOff.RELEASED_WITHOUT_SIGN_OFF -> when {
        s.approvedBy != null || s.legalCapacity != null || s.approvedOn != null ->
            "$what is released without sign-off but names an approval — record it as approved or not"
        s.owner.isNullOrBlank() -> "$what is released without sign-off but names no owner who decided it"
        s.ownerDecision?.let { DECIDED_AT.containsMatchIn(it) && QUOTED.containsMatchIn(it) } != true ->
            "$what is released without sign-off but does not quote the owner's decision with its date and time"
        !s.record.startsWith(NO_SIGN_OFF) -> "$what is released without sign-off but its record does not say so"
        else -> sourcesRefusal(what, s.sources)
    }
}
