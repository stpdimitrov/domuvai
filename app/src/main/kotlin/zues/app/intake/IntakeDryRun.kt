package zues.app.intake

import zues.charges.PropertyUnit
import zues.charges.Tariff
import zues.charges.TariffLine
import zues.charges.computeChargeRun
import zues.charges.requireBusinessMultiple
import zues.kernel.IdealParts
import zues.law.AllocationKey
import zues.law.CostItem
import zues.law.CostStream

/** One tariff line the firm's fees were built on — the same shape the engine bills from. */
data class TariffInput(
    val stream: String,          // MANAGEMENT | MAINTENANCE | REPAIR_FUND
    val key: String,             // PER_PERSON | BY_IDEAL_PARTS | PER_UNIT
    val decisionId: String,      // the GA decision that adopted it (PM-FEE-012)
    val rateMinor: Long? = null,
    val totalMinor: Long? = null,
    val item: String? = null,    // CONCIERGE — a cost named within its stream (PM-FEE-011); none for the stream's own line.
                                 // A metered cost (WATER, HEATING) is never a keyed line: named here, it is reported (PM-FEE-017)
)

/** A unit whose recomputed fee does not match the firm's — the whole point of the dry-run. */
data class UnitDiff(
    val designation: String,
    val theirMinor: Long,
    val ourMinor: Long,
    val deltaMinor: Long,        // ours − theirs
)

/**
 * The dry-run verdict. `reproduced` is Gate 1: the sheet parsed cleanly and every recomputed fee
 * equals the firm's, to the cent. Otherwise `differences` names each unit that diverged and
 * `violations` names what could not be read or reconciled. `warnings` names what a person should know and
 * what does not by itself fail the sheet.
 */
data class DryRunReport(
    val rowsParsed: Int,
    val matched: Int,
    val differing: Int,
    val differences: List<UnitDiff>,
    val violations: List<String>,
    val reproduced: Boolean,
    val warnings: List<String> = emptyList(),   // defaulted: reports recorded before it carry none
)

/**
 * Recompute a firm's fee sheet through the same engine that will bill it, and compare to the
 * cent (Gate 1, PM-FEE-014). Pure: no clock, no I/O. The engine enforces the statutory guards —
 * ideal parts summing to a full share (PM-ORG-002), a tariff line needing a GA decision, a concierge
 * line allocated as maintenance is (PM-FEE-011) — and a failure to compute becomes a reported
 * violation, not a thrown error, because a dry-run's job is to surface problems rather than raise them.
 */
object IntakeDryRun {

    fun of(
        entranceId: String,
        period: String,
        legalDate: String,
        businessMultiplier: Int?,
        lines: List<TariffInput>,
        sheet: ParsedSheet,
        businessMultiplierDecisionId: String? = null,
    ): DryRunReport {
        // The tariff is the caller's specification, not the sheet's: a malformed one — a stream, key or
        // cost the law does not know — is their error, whatever the sheet holds.
        // Rule: PM-FEE-011 — a line's named cost reaches the engine, so a concierge line is checked as one
        // and not as an unnamed maintenance line.
        val tariff = Tariff(
            entranceId = entranceId,
            period = period,
            legalDate = legalDate,
            lines = lines.map {
                TariffLine(
                    CostStream.valueOf(it.stream), AllocationKey.valueOf(it.key), it.decisionId, it.rateMinor, it.totalMinor,
                    it.item?.let { item -> CostItem.valueOf(item) },
                )
            },
            businessMultiplier = businessMultiplier,
            businessMultiplierDecisionId = businessMultiplierDecisionId,   // Rule: PM-FEE-010
        )
        // Rule: PM-FEE-010 — the multiple is part of that specification: outside the law's range at the legal date it
        // is the caller's error too, whether or not a unit pays it. The check is the one every edge asks.
        businessMultiplier?.let { requireBusinessMultiple(it, legalDate) }

        val rows = sheet.rows
        val violations = sheet.violations.toMutableList()
        if (rows.isEmpty()) {
            return DryRunReport(0, 0, 0, emptyList(), (violations + "no rows to reproduce").distinct(), false)
        }

        // Rule: PM-FEE-010 — business use with a separate street entrance pays the standard rate (чл. 51 ал. 6): said, not silent.
        val warnings = rows.filter { it.businessUse && it.separateEntrance }.map {
            "${it.designation}: business use with a separate street entrance pays the standard rate, not the multiple (PM-FEE-010)"
        }

        // Rule: PM-FEE-010 — a unit's own multiple, from its row, is the sheet's data: outside the range it is a finding
        // that names the unit. A figure written for a unit that is no business unit is charged to no one and not read.
        val business = rows.filter { it.paysMultiple }
        val refused = business.mapNotNull { row ->
            val own = row.businessMultiple ?: return@mapNotNull null
            runCatching { requireBusinessMultiple(own, legalDate) }.exceptionOrNull()?.let { "${row.designation}: ${it.message}" }
        }
        if (refused.isNotEmpty()) return DryRunReport(rows.size, 0, 0, emptyList(), violations + refused, false, warnings)

        // Rule: PM-FEE-010 — the multiple is the assembly's: a business unit needs its own figure in the sheet or the one in the
        // request, or the sheet is not reproduced — never the law's minimum by default. `money` refuses such a run; here
        // it is a finding about the sheet's tariff, so it is reported. The repair fund is never multiplied.
        val unset = if (businessMultiplier == null) business.filter { it.businessMultiple == null } else emptyList()
        if (unset.isNotEmpty() && tariff.lines.any { it.stream != CostStream.REPAIR_FUND }) {
            val missing = "the assembly sets the multiple for business use, and this request has none (PM-FEE-010) — " +
                "marked as business use: ${unset.joinToString { it.designation }}"
            return DryRunReport(rows.size, 0, 0, emptyList(), violations + missing, false, warnings)
        }
        // Rule: PM-FEE-010 — and the figure is the reasoned decision's (чл. 51 ал. 5): a sheet that charges it names that
        // decision in the request, or is not reproduced. Whether it passed is the assembly's record, which a dry run, storing
        // nothing, does not read; the charge run that bills it does.
        if (business.isNotEmpty() && businessMultiplierDecisionId.isNullOrBlank() && tariff.lines.any { it.stream != CostStream.REPAIR_FUND }) {
            val missing = "the multiple for business use is chosen by a reasoned decision of the assembly, and this request names none " +
                "(businessMultiplierDecisionId, PM-FEE-010) — marked as business use: ${business.joinToString { it.designation }}"
            return DryRunReport(rows.size, 0, 0, emptyList(), violations + missing, false, warnings)
        }

        // Unit construction and the run can fail on the sheet's own data (bad ideal parts, a sum
        // that is not 100%): report it rather than throw. Row order is preserved, so the recomputed
        // charges line up with the rows positionally.
        val computed = try {
            // Rule: PM-FEE-008, PM-FEE-005 — the sheet's occupants are the persons the firm charged (owner's D1 on #31,
            // extended on #86, 2026-10-01): the count already leaves out children under six and already reflects
            // absences and animals. So the engine is given the occupants alone — feeding it the sheet's children,
            // animal or absence cells as well would apply the same fact twice, and the commit adopts the household
            // on this reading.
            // Rule: PM-FEE-010 — business use is no headcount, so it is given: a unit the sheet marks pays the
            // multiple — unless the sheet also marks a separate street entrance. A commit adopts both facts
            // (PM-ORG-009), so a charge run after the commit, given the same figure, charges the same (#91).
            val units = rows.mapIndexed { i, r ->
                PropertyUnit(i.toString(), r.designation, IdealParts.of(r.idealParts), r.occupants, businessUse = r.paysMultiple, businessMultiple = r.businessMultiple)
            }
            computeChargeRun(entranceId, units, tariff)
        } catch (e: RuntimeException) {
            return DryRunReport(rows.size, 0, 0, emptyList(), violations + (e.message ?: "could not compute"), false, warnings)
        }

        val differences = rows.zip(computed.charges).mapNotNull { (row, charge) ->
            val ours = charge.total.amountMinor
            if (ours != row.theirFeeMinor) UnitDiff(row.designation, row.theirFeeMinor, ours, ours - row.theirFeeMinor)
            else null
        }
        return DryRunReport(
            rowsParsed = rows.size,
            matched = rows.size - differences.size,
            differing = differences.size,
            differences = differences,
            violations = violations,
            reproduced = violations.isEmpty() && differences.isEmpty(),
            warnings = warnings,
        )
    }
}
