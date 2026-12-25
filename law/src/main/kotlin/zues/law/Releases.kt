package zues.law

/**
 * Rule: PM-LAW-006 — a rule change is released only after a named human with legal sign-off approves it, and the
 * approval records the ДВ issue and article. `CATALOGUE_VERSION` is a typed constant (Constants.kt); this table is the
 * one place its release is recorded, a row per published version, appended and never edited.
 *
 * A row with no `approvedBy` is a version that was published without legal sign-off. It stays, saying so, because
 * every record stamped with that version attests to it: removing the row would hide the gap, not close it.
 * `LawTest`'s PM-LAW-006 gate fails the build while the published version has no approved row.
 */

/** Where a rule change comes from: the act, the Държавен вестник issue that published the text, and its article. */
data class GazetteSource(val act: String, val issue: String?, val article: String)

data class CatalogueRelease(
    val version: String,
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

private const val NO_SIGN_OFF = "unapproved — no legal sign-off;"

internal val CATALOGUE_RELEASES: List<CatalogueRelease> = listOf(   // Rule: PM-LAW-006 — append-only, oldest first
    CatalogueRelease(
        "1.3", "2026-09-14", "before #542 (history squashed); version fixed by #122",
        listOf(GazetteSource("ЗУЕС", "ДВ бр. 82/2023", "legal baseline 2026-09-03, whole act")),
        null, null, null,
        "$NO_SIGN_OFF the owner chose the number 1.3 on 2026-10-08 (S-G1-01b, #122), not the rule texts' legal content",
    ),
    CatalogueRelease(
        "1.4", "2026-12-24", "#1006 (CNS-02)",
        listOf(GazetteSource("ЗУЕС", "ДВ бр. 82/2023", "чл. 17 ал. 2 т. 3–6")),
        null, null, null,
        "$NO_SIGN_OFF owner's recommended-answer decision, Stoyan 2026-12-24 12:52, project chat; not confirmed by counsel",
    ),
    CatalogueRelease(
        "1.5", "2026-12-24", "#1011 (CNS-03)",
        listOf(GazetteSource("ЗУЕС", null, "чл. 17")),
        null, null, null,
        "$NO_SIGN_OFF owner's recommended-answer decision, Stoyan 2026-12-24 12:52, project chat; not confirmed by counsel",
    ),
    CatalogueRelease(
        "1.6", "2026-12-24", "#1014 (CNS-04)",
        emptyList(),   // the slice cited the recommended answers, no ДВ issue or article
        null, null, null,
        "$NO_SIGN_OFF owner's recommended-answer decision, Stoyan 2026-12-24; not confirmed by counsel",
    ),
    CatalogueRelease(
        "1.7", "2026-12-24", "#1027 (CNS-05)",
        listOf(GazetteSource("ЗУЕС", null, "чл. 51 ал. 2, ал. 5–6")),
        null, null, null,
        "$NO_SIGN_OFF owner's recommended-answer decision, Stoyan 2026-12-24; not confirmed by counsel",
    ),
    CatalogueRelease(
        "1.8", "2026-12-24", "#1042 (CNS-06)",
        emptyList(),   // the slice cited the recommended answers r2 §4.6, no ДВ issue or article
        null, null, null,
        "$NO_SIGN_OFF owner's recommended-answer decision, confirmed by the owner 2026-12-24; not confirmed by counsel",
    ),
    CatalogueRelease(
        "1.9", "2026-12-24", "#1047 (CNS-08)",
        listOf(GazetteSource("ЗУЕС", null, "чл. 19 ал. 8–9"), GazetteSource("ЗУЕС", null, "чл. 46б"), GazetteSource("Наредба РД-02-20-1/2026", null, "—")),
        null, null, null,
        "$NO_SIGN_OFF owner's recommended-answer decision, Stoyan 2026-12-24 (r2 §5, §13); not confirmed by counsel",
    ),
)

private val ISSUE = Regex("""^ДВ бр\. \d{1,3}/(19|20)\d{2}$""")
private val ARTICLE = Regex("""^(чл\. \d+[а-я]?|§ \d+)\b""")

/**
 * Rule: PM-LAW-006 — why `version` may not be published under `releases`, or null when it may: it has exactly one
 * row, a named approver, the capacity in which they sign off legally, an approval day on or before the day it was published, and at least one source naming an
 * act, a ДВ issue (`ДВ бр. N/yyyy`) and an article (`чл. N…` or `§ N…`), every source complete.
 */
fun releaseRefusal(version: String, releases: List<CatalogueRelease> = CATALOGUE_RELEASES): String? {
    val rows = releases.filter { it.version == version }
    if (rows.size != 1) return "catalogue v$version has ${rows.size} release rows — exactly one is needed"
    val row = rows.single()
    if (row.approvedBy.isNullOrBlank()) return "catalogue v$version has no named approver with legal sign-off (${row.record})"
    if (row.legalCapacity.isNullOrBlank()) return "catalogue v$version names ${row.approvedBy} but not the capacity in which they sign off legally"
    val on = row.approvedOn ?: return "catalogue v$version names ${row.approvedBy} but no approval day"
    if (on > row.publishedOn) return "catalogue v$version was published ${row.publishedOn}, before its approval on $on"
    if (row.sources.isEmpty()) return "catalogue v$version's approval records no ДВ issue and article"
    row.sources.firstOrNull { it.act.isBlank() || it.issue?.let(ISSUE::matches) != true || !ARTICLE.containsMatchIn(it.article) }
        ?.let { return "catalogue v$version's source $it does not name an act, a ДВ issue (ДВ бр. N/yyyy) and an article" }
    return null
}
