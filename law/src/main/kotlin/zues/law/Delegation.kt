package zues.law

/**
 * Which acts of the chair or the manager may be delegated to a management firm by the general assembly (Rule:
 * PM-PMC-017): legal content, so it lives here, dated, as every legal figure does (ADR-001). An entry names an act
 * by its code — the api's name for it (`zues.app.policy.Action`) — and the day from which it may be delegated.
 * The list is an allow-list: an act not on it is not delegable, and stays with the chair (ADR-002 amendment
 * 2026-12-22, §2.4).
 */
data class DelegableAct(val code: String, val inForceFrom: LegalDate, val source: String)

/** The legal baseline of the catalogue (v1.9): the day the delegable acts are held from. */
private const val BASELINE: LegalDate = "2026-09-03"

/**
 * The source every delegable act is held on. Issue #957 asked counsel; no answer came, and the owner released the
 * recommended answer (counsel/recommended-answers.md, row 1.2) without legal sign-off. The articles are that row's
 * citation column.
 */
internal const val DELEGATION_SOURCE =
    "the owner's release of the recommended answer, without legal sign-off (#957, row 1.2): every power of the board " +
        "can be delegated within the scope the assembly sets — чл. 11 ал. 1 т. 11 б. „а“, чл. 19 ал. 8, чл. 23 ал. 3 и 4 ЗУЕС"

// TODO(legal): PM-PMC-017 — #957 is answered by recommendation, not by counsel: the owner released the recommended
// answer (row 1.2) without legal sign-off, so the rule stays unverified. Counsel to confirm the list and the exclusions.
/**
 * The acts delegable to a firm's staff: every act of the board a firm's staff line mirrors, and the firm's risk board —
 * save the acts held back in [NOT_DELEGABLE]. The other groups the answer excludes have no staff line at all.
 */
internal val DELEGABLE_ACTS: List<DelegableAct> = listOf(
    // the Book of the Condominium and the persons it names
    "READ_BOOK", "READ_UNIT_BOOK_DATA", "DISCLOSE_BOOK", "ANONYMISE_BOOK", "RECORD_DECLARATION", "ENTER_BOOK", "REGISTER_PARTY",
    // running the assembly — convening and conducting it, never deciding in its place
    "CONVENE_ASSEMBLY", "RECORD_PROXY", "KEEP_REGISTER", "OPEN_SITTING", "RECORD_VOTE", "READ_ASSEMBLY", "READ_VOTES",
    "READ_CONCENTRATION", "READ_POSTED_NOTICES", "RECORD_PROTOCOL_ARCHIVE", "READ_BINDING_DECISIONS", "READ_PAPER_DECISION_READS",
    "READ_HOUSE_RULES",
    // the accounts, read and kept — the чл. 410 claim and the signed certificate are held back as acts of their own
    "READ_UNIT_CHARGES", "READ_UNIT_OWNER_DEBTS", "READ_ENTRANCE_ARREARS", "READ_FUND", "READ_FUND_PARTIES", "RECORD_PAPER_HANDOVER",
    "KEEP_ACCOUNTS",
    // the entrance, its mandates and its staff
    "LIST_ENTRANCE", "READ_UNITS", "READ_MANDATES", "READ_STAFF_ASSIGNMENTS", "READ_DEVIATIONS", "FILE_FOUNDING_EVIDENCE",
    // maintenance and compliance
    "RECORD_WORK_ORDER", "READ_WORK_ORDERS", "READ_OBLIGATIONS", "KEEP_OBLIGATIONS",
    // personal data
    "RECORD_SUBJECT_REQUEST", "READ_SUBJECT_REQUESTS", "RECORD_BREACH", "READ_BREACHES", "RECORD_MUNICIPAL_ACCESS",
    "SET_PROCESSING_MODE", "READ_PROCESSING_MODE",
    // the assistant
    "ASK_AGENT", "ESCALATE_TO_MANAGER", "READ_ESCALATIONS",
    // the firm's own view of the entrances it serves
    "READ_RISK_BOARD",
).map { DelegableAct(it, BASELINE, DELEGATION_SOURCE) }

/**
 * The acts of the board a firm's staff line mirrors that are held back from delegation, each with its ground (Rule:
 * PM-PMC-017: "undelegatable acts are marked and routed to the chair"). They stay with the chair. The assembly's own
 * decisions (чл. 11), the control board's checks (чл. 24) and acts on building rights or change of use have no staff
 * line, so nothing here names them.
 */
// TODO(legal): PM-PMC-017 — the recommended answer (row 1.2), released without legal sign-off; counsel to confirm.
val NOT_DELEGABLE: Map<String, String> = mapOf(
    "ISSUE_ENFORCEMENT_PACKET" to "a claim against third parties needs the assembly's own authorisation (чл. 23 ал. 3 и 4 ЗУЕС): " +
        "the чл. 410 ГПК packet and the dunning step to it stay with the chair",
    "ISSUE_OBLIGATION_CERTIFICATE" to "the certificate of outstanding obligations is issued and signed by the manager (чл. 23 ЗУЕС): " +
        "no rule lets a firm's staff sign it",
    "SIGN_CONSTATIVE_PROTOCOL" to "a personal signature, not a delegable power: the protocol is signed by the board's named members, " +
        "or by the manager and owners or users (чл. 57 ЗУЕС), and a staff member signs in none of those capacities",
    "DECLARE_ASSOCIATION_ACTIVITY" to "no release of this act's delegation is on record (PM-LAW-006): the association's " +
        "yearly declaration stays with its board or sole manager until a sign-off for it is appended",
)

/**
 * The codes of the acts delegable on the legal date (Rule: PM-PMC-017, PM-SYS-002) — none before the day an act is
 * held from. [table] is the law's own; a test passes another.
 */
// Rule: PM-PMC-017
fun delegableActsOn(on: LegalDate, table: List<DelegableAct> = DELEGABLE_ACTS): Set<String> =
    table.filter { it.inForceFrom <= on }.mapTo(mutableSetOf()) { it.code }
