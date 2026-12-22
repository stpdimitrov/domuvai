package zues.law

/**
 * Which acts of the chair or the manager may be delegated to a management firm by the general assembly (Rule:
 * PM-PMC-017): legal content, so it lives here, dated, as every legal figure does (ADR-001). An entry names an act
 * by its code — the api's name for it (`zues.app.policy.Action`) — and the day from which it may be delegated.
 * The list is an allow-list: an act not on it is not delegable, and stays with the chair (ADR-002 amendment
 * 2026-12-22, §2.4).
 */
data class DelegableAct(val code: String, val inForceFrom: LegalDate, val source: String)

// TODO(legal): PM-PMC-017 — which statutory acts of the chair or the manager may be delegated to a management firm
// (чл. 19, чл. 38 ал. 2 ЗУЕС; counsel, #957). The rule's one example — signing the чл. 410 application — stays personal.
// None is held here: until counsel answers, nothing is delegable and a firm's staff may do nothing.
internal val DELEGABLE_ACTS: List<DelegableAct> = emptyList()

/**
 * The codes of the acts delegable on the legal date (Rule: PM-PMC-017, PM-SYS-002) — empty while counsel has named
 * none. [table] is the law's own; a test passes another.
 */
// Rule: PM-PMC-017
fun delegableActsOn(on: LegalDate, table: List<DelegableAct> = DELEGABLE_ACTS): Set<String> =
    table.filter { it.inForceFrom <= on }.mapTo(mutableSetOf()) { it.code }
