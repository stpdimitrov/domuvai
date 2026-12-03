package zues.app.assembly

import zues.kernel.CivilDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import zues.law.constantInForce
import zues.law.statutoryDeadline
import java.security.MessageDigest

/**
 * The last day a decision is to be executed by (чл. 38 ал. 1) — [dueOn] — and how it was reached: [basis] names the
 * term the decision states, or the day it was announced and the law's number in force on that day; [basisHash] is its
 * SHA-256; [lawVersion] and [engineVersion] are the catalogue and the engine that computed it.
 */
data class ExecutionDue(val dueOn: CivilDate, val basis: String, val basisHash: String, val lawVersion: String, val engineVersion: String)

/**
 * A decision's execution due day. [announcedOn] is the Sofia day its protocol was posted — the day the owners received
 * it (чл. 16 ал. 7), the same day the time to seek its annulment runs from; [statedTerm] is the calendar date the
 * decision states as its term, if it states one. Not yet announced, it has no due day. Announced, the term it states
 * wins; with none stated, the day is the announcement's plus the law's GA_EXECUTION_DAYS, in force on the announcement
 * day, through the one deadline utility. Where `law` holds no number for a day so early, there is none — a due day is
 * never invented.
 */
// Rule: PM-GA-025
// Rule: PM-SYS-002
// Rule: PM-SYS-005
fun executionDue(announcedOn: CivilDate?, statedTerm: CivilDate?): ExecutionDue? {
    if (announcedOn == null) return null
    if (statedTerm != null) return dueWithBasis(statedTerm, "announced $announcedOn; the term the decision states: $statedTerm")
    // TODO(legal): PM-GA-025 — the day the period came into force; a decision announced before the catalogue's baseline has no due day.
    val law = constantInForce("GA_EXECUTION_DAYS", announcedOn) ?: return null
    val dueOn = statutoryDeadline(announcedOn, law.value.toInt(), announcedOn)
    return dueWithBasis(dueOn, "announced $announcedOn; no term stated: ${law.code} ${law.value} in force from ${law.inForceFrom} (${law.source}); due $dueOn")
}

private fun dueWithBasis(dueOn: CivilDate, basis: String) = ExecutionDue(
    dueOn, basis, MessageDigest.getInstance("SHA-256").digest(basis.toByteArray()).joinToString("") { "%02x".format(it) },
    CATALOGUE_VERSION, ENGINE_VERSION,
)
