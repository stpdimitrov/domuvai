package zues.law

/**
 * Rule: PM-LAW-006 — a rule change is released only after a named human with legal sign-off approves it, and the
 * approval records the ДВ issue and article. `CATALOGUE_VERSION` is a typed constant (Constants.kt); this table is the
 * one place its release is recorded, a row per published version, appended and never edited.
 *
 * A row in state [SignOff.RELEASED_WITHOUT_SIGN_OFF] is a version that was published without legal sign-off. It stays,
 * saying so, because every record stamped with that version attests to it: removing the row would hide the gap, not
 * close it. The owner decided (Stoyan, 2026-12-25 16:09, decision card "Decide how the new legal sign-off gate treats
 * catalogue v1.9", option "Flag old versions, gate the next"): versions up to v1.9 are recorded as released without
 * legal sign-off and flagged on screen; from v2.0 on, nothing ships without a named approver and the ДВ reference.
 * The gate therefore accepts v1.3–v1.9 as historical — never as approved — and refuses any later version without an
 * approved row. `ReleasesTest`'s PM-LAW-006 gate fails the build otherwise.
 *
 * The owner then let v1.10, and only v1.10, stand the same way (Stoyan, 2026-12-31 11:28, project chat: "Release it
 * without sign-off"): its changes are his assumptions, released without legal sign-off, never counsel's answer. Each
 * version released so cites its own decision in [WITHOUT_SIGN_OFF_DECISIONS]; there is no "last version" bound to
 * move, so a later decision can never re-cover an earlier version, nor an earlier decision a later one.
 */

/** Rule: PM-LAW-006 — how a published catalogue version was signed off. */
enum class SignOff { APPROVED, RELEASED_WITHOUT_SIGN_OFF }

/** The owner's decision that lets v1.3–v1.9 stand as released without legal sign-off. */
const val WITHOUT_SIGN_OFF_DECISION: String =
    "owner's decision, Stoyan 2026-12-25 16:09, decision card \"Decide how the new legal sign-off gate treats catalogue v1.9\": " +
        "\"Flag old versions, gate the next\""

/** The owner's decision that lets v1.10 alone stand as released without legal sign-off — his assumption, not counsel's. */
const val V1_10_WITHOUT_SIGN_OFF_DECISION: String =
    "owner's decision, Stoyan 2026-12-31 11:28, project chat, answering \"Who approves the next rule catalogue (v1.10)? " +
        "Name a legal approver, or let me release it without sign-off.\": \"Release it without sign-off\""

/**
 * Rule: PM-LAW-006 — each version the owner let stand as released without legal sign-off, and the one decision its row
 * must cite. A version not named here ships only approved. Appended by an owner's decision per version, never a range.
 */
val WITHOUT_SIGN_OFF_DECISIONS: Map<String, String> =
    listOf("1.3", "1.4", "1.5", "1.6", "1.7", "1.8", "1.9").associateWith { WITHOUT_SIGN_OFF_DECISION } +
        ("1.10" to V1_10_WITHOUT_SIGN_OFF_DECISION)

/** Where a rule change comes from: the act, the Държавен вестник issue that published the text, and its article. */
data class GazetteSource(val act: String, val issue: String?, val article: String)

data class CatalogueRelease(
    val version: String,
    val signOff: SignOff,
    val publishedOn: LegalDate,
    /** the change that published it — PR numbers, so the diff can be read */
    val change: String,
    val sources: List<GazetteSource>,
    /** the named human with legal sign-off who approved it; null when nobody did */
    val approvedBy: String?,
    /** the capacity in which the approver signs off legally — e.g. counsel's bar registration; null when nobody did */
    val legalCapacity: String?,
    val approvedOn: LegalDate?,
    /** where the approval is recorded or, with no approver, what was decided instead and by whom */
    val record: String,
)

internal const val NO_SIGN_OFF = "unapproved — no legal sign-off;"

internal val CATALOGUE_RELEASES: List<CatalogueRelease> = listOf(   // Rule: PM-LAW-006 — append-only, oldest first
    CatalogueRelease(
        "1.3", SignOff.RELEASED_WITHOUT_SIGN_OFF, "2026-09-14", "before #542 (history squashed); version fixed by #122",
        listOf(GazetteSource("ЗУЕС", "ДВ бр. 82/2023", "legal baseline 2026-09-03, whole act")),
        null, null, null,
        "$NO_SIGN_OFF the owner chose the number 1.3 on 2026-10-08 (S-G1-01b, #122), not the rule texts' legal content; stands as history under $WITHOUT_SIGN_OFF_DECISION",
    ),
    CatalogueRelease(
        "1.4", SignOff.RELEASED_WITHOUT_SIGN_OFF, "2026-12-24", "#1006 (CNS-02)",
        listOf(GazetteSource("ЗУЕС", "ДВ бр. 82/2023", "чл. 17 ал. 2 т. 3–6")),
        null, null, null,
        "$NO_SIGN_OFF owner's recommended-answer decision, Stoyan 2026-12-24 12:52, project chat; not confirmed by counsel; stands as history under $WITHOUT_SIGN_OFF_DECISION",
    ),
    CatalogueRelease(
        "1.5", SignOff.RELEASED_WITHOUT_SIGN_OFF, "2026-12-24", "#1011 (CNS-03)",
        listOf(GazetteSource("ЗУЕС", null, "чл. 17")),
        null, null, null,
        "$NO_SIGN_OFF owner's recommended-answer decision, Stoyan 2026-12-24 12:52, project chat; not confirmed by counsel; stands as history under $WITHOUT_SIGN_OFF_DECISION",
    ),
    CatalogueRelease(
        "1.6", SignOff.RELEASED_WITHOUT_SIGN_OFF, "2026-12-24", "#1014 (CNS-04)",
        emptyList(),   // the slice cited the recommended answers, no ДВ issue or article
        null, null, null,
        "$NO_SIGN_OFF owner's recommended-answer decision, Stoyan 2026-12-24; not confirmed by counsel; stands as history under $WITHOUT_SIGN_OFF_DECISION",
    ),
    CatalogueRelease(
        "1.7", SignOff.RELEASED_WITHOUT_SIGN_OFF, "2026-12-24", "#1027 (CNS-05)",
        listOf(GazetteSource("ЗУЕС", null, "чл. 51 ал. 2, ал. 5–6")),
        null, null, null,
        "$NO_SIGN_OFF owner's recommended-answer decision, Stoyan 2026-12-24; not confirmed by counsel; stands as history under $WITHOUT_SIGN_OFF_DECISION",
    ),
    CatalogueRelease(
        "1.8", SignOff.RELEASED_WITHOUT_SIGN_OFF, "2026-12-24", "#1042 (CNS-06)",
        emptyList(),   // the slice cited the recommended answers r2 §4.6, no ДВ issue or article
        null, null, null,
        "$NO_SIGN_OFF owner's recommended-answer decision, confirmed by the owner 2026-12-24; not confirmed by counsel; stands as history under $WITHOUT_SIGN_OFF_DECISION",
    ),
    CatalogueRelease(
        "1.9", SignOff.RELEASED_WITHOUT_SIGN_OFF, "2026-12-24", "#1047 (CNS-08)",
        listOf(GazetteSource("ЗУЕС", null, "чл. 19 ал. 8–9"), GazetteSource("ЗУЕС", null, "чл. 46б"), GazetteSource("Наредба РД-02-20-1/2026", null, "—")),
        null, null, null,
        "$NO_SIGN_OFF owner's recommended-answer decision, Stoyan 2026-12-24 (r2 §5, §13); not confirmed by counsel; stands as history under $WITHOUT_SIGN_OFF_DECISION",
    ),
    CatalogueRelease(
        "1.10", SignOff.RELEASED_WITHOUT_SIGN_OFF, "2026-12-31", "CAT-110 (claim #1495)",
        listOf(GazetteSource("ЗУЕС", null, "чл. 2 ал. 1–2"), GazetteSource("ЗУЕС", null, "чл. 11 ал. 1 т. 5")),
        null, null, null,
        "$NO_SIGN_OFF the owner's assumptions A3 and A10 (docs/legal/assumptions-2026-12-30.md), not counsel's answer and not reviewed by counsel; released without legal sign-off under $V1_10_WITHOUT_SIGN_OFF_DECISION",
    ),
)

private val ISSUE = Regex("""^ДВ бр\. \d{1,3}/(19|20)\d{2}$""")
private val DAY = Regex("""^\d{4}-\d{2}-\d{2}$""")
private val ARTICLE = Regex("""^(чл\. \d+[а-я]?|§ \d+)\b""")

private fun parts(version: String): Pair<Int, Int> =
    version.split('.').let { require(it.size == 2) { "catalogue version $version is not major.minor" }; it[0].toInt() to it[1].toInt() }

/** Rule: PM-LAW-006 — catalogue versions in release order (major, then minor). */
val VERSION_ORDER: Comparator<String> = compareBy<String>({ parts(it).first }, { parts(it).second })

/**
 * Rule: PM-LAW-006 — why `version` may not be published under `releases`, or null when it may. It needs exactly one
 * row. A row released without sign-off stands only for a version named in [WITHOUT_SIGN_OFF_DECISIONS], with no
 * approver and citing that version's own decision. Any other row is approved: a named approver, the capacity in which
 * they sign off legally, an approval day on or before the day it was published, and at least one source naming an
 * act, a ДВ issue (`ДВ бр. N/yyyy`) and an article (`чл. N…` or `§ N…`), every source complete.
 */
fun releaseRefusal(version: String, releases: List<CatalogueRelease> = CATALOGUE_RELEASES): String? {
    val rows = releases.filter { it.version == version }
    if (rows.size != 1) return "catalogue v$version has ${rows.size} release rows — exactly one is needed"
    val row = rows.single()
    if (row.signOff == SignOff.RELEASED_WITHOUT_SIGN_OFF) {
        val decision = WITHOUT_SIGN_OFF_DECISIONS[version]
            ?: return "catalogue v$version has no owner's decision to stand without sign-off: it ships only with a named approver with legal sign-off and the ДВ reference"
        if (row.approvedBy != null || row.approvedOn != null)
            return "catalogue v$version is recorded as released without sign-off but names an approval — record it as approved or not"
        if (!row.record.startsWith(NO_SIGN_OFF) || !row.record.contains(decision))
            return "catalogue v$version is released without sign-off but its record does not say so and cite the owner's decision for it"
        return null
    }
    return approvalRefusal("catalogue v$version", row.approvedBy, row.legalCapacity, row.approvedOn, row.publishedOn, row.sources, row.record)
}

/**
 * Rule: PM-LAW-006 — why an approval of [what] is incomplete, or null: a named approver, the capacity in which they sign
 * off legally, an approval day (on or before [publishedOn] where it was published), and at least one source naming an
 * act, a ДВ issue (`ДВ бр. N/yyyy`) and an article (`чл. N…` or `§ N…`), every source complete.
 */
internal fun approvalRefusal(
    what: String, approvedBy: String?, legalCapacity: String?, approvedOn: LegalDate?, publishedOn: LegalDate?, sources: List<GazetteSource>, record: String,
): String? {
    if (approvedBy.isNullOrBlank()) return "$what has no named approver with legal sign-off ($record)"
    if (legalCapacity.isNullOrBlank()) return "$what names $approvedBy but not the capacity in which they sign off legally"
    val on = approvedOn ?: return "$what names $approvedBy but no approval day"
    if (!DAY.matches(on)) return "$what's approval day $on is not yyyy-MM-dd"
    if (publishedOn != null && on > publishedOn) return "$what was published $publishedOn, before its approval on $on"
    return sourcesRefusal(what, sources)
}

/** Rule: PM-LAW-006 — why [sources] do not record the ДВ issue and article, or null: at least one, every one complete. */
internal fun sourcesRefusal(what: String, sources: List<GazetteSource>): String? {
    if (sources.isEmpty()) return "$what's approval records no ДВ issue and article"
    sources.firstOrNull { it.act.isBlank() || it.issue?.let(ISSUE::matches) != true || !ARTICLE.containsMatchIn(it.article) }
        ?.let { return "$what's source $it does not name an act, a ДВ issue (ДВ бр. N/yyyy) and an article" }
    return null
}

/** Rule: PM-LAW-006 — the sign-off state of a published catalogue version, for the screen to flag. */
data class CatalogueSignOff(
    val version: String,
    val signOff: SignOff,
    val approvedBy: String?,
    val approvedOn: LegalDate?,
    val record: String,
    val sources: List<GazetteSource>,
)

/** Rule: PM-LAW-006 — the published version's sign-off state; a version the gate refuses has none to show. */
fun catalogueSignOff(version: String = CATALOGUE_VERSION, releases: List<CatalogueRelease> = CATALOGUE_RELEASES): CatalogueSignOff {
    releaseRefusal(version, releases)?.let { error(it) }
    val row = releases.single { it.version == version }
    return CatalogueSignOff(row.version, row.signOff, row.approvedBy, row.approvedOn, row.record, row.sources)
}
