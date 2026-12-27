package zues.app.money

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/**
 * One line of a unit's statement — a charged amount with the reasoning behind it (Rule:
 * PM-FEE-018): the period, the cost stream, the allocation key, the count/quantity the key used,
 * and the derivation in words. Immutable: it is read straight from the issued charge line.
 */
data class StatementLine(
    val period: String,
    val component: String,        // MANAGEMENT | MAINTENANCE | REPAIR_FUND
    val allocationKey: String,    // PER_PERSON | BY_IDEAL_PARTS | PER_UNIT — or METERED, a consumption line (PM-FEE-017)
    val quantity: BigDecimal,     // the key's count, or a metered line's reading
    val amountMinor: Long,
    val derivation: String,
    val item: String? = null,     // CONCIERGE, WATER, HEATING — or none for the stream's own line
    /** The per-count rate billed (a metered line's price per unit of measure); null for a share of a total. */
    val rateMinor: Long? = null,
    /** The derivation in Bulgarian, from the run's stored basis (PM-FEE-018); null when the basis has no line to trace it to. */
    val derivationBg: String? = null,
    /** The issued charge line's id — what a credit or debit note names (Rule: PM-FEE-015). */
    val chargeLineId: UUID,
    /** What stands of the charge: as issued (`amountMinor`), plus its debit notes, less its credit notes — payments do not lower it. */
    val correctedMinor: Long,
    /** The credit and debit notes against this line, oldest first; `amountMinor` above stays as issued. */
    val notes: List<StatementNote>,
)

/** A credit or debit note on a statement line (Rule: PM-FEE-015): which way, how much, on which day, and why — not who recorded it. */
data class StatementNote(val noteId: UUID, val kind: NoteKind, val amountMinor: Long, val valueDate: String, val reason: String)

/** A remission of the unit's debt (Rule: PM-DEBT-010): its date, what it remitted and the GA decision it cites — never a payment. */
data class RemissionLine(val valueDate: String, val amountMinor: Long, val decisionId: String)

/**
 * What a unit owes and why. `balanceMinor` is **derived from the ledger** — the sum of the unit's
 * receivable postings (ADR-006), so once payments post their credits the balance falls without
 * touching the immutable charge lines. `lines` itemise the charges behind it (PM-FEE-018).
 */
data class UnitStatement(
    val unitId: UUID,
    /** Null for a reader shown the unit's charges from a day only — an occupant: the unit's total is not theirs to see (Rule: PM-SEC-002). */
    val balanceMinor: Long?,
    val lines: List<StatementLine>,
    /** What the general assembly remitted, oldest first (Rule: PM-DEBT-010) — already out of `balanceMinor`, shown as itself. */
    val remissions: List<RemissionLine> = emptyList(),
    /** The unit's receivable postings that were lev amounts before the euro, oldest first (Rule: PM-FEE-016): each with both amounts. */
    val bgnHistory: List<BgnOriginLine> = emptyList(),
)

/**
 * A resident's itemised statement (Rule: PM-FEE-018). Reads only `money`'s own tables — the
 * receivable postings for the balance and the issued charge lines for the itemisation, dated by
 * their run. A unit with nothing billed owes nothing: an empty statement, not an error.
 */
@Service
class StatementService(
    private val postings: PostingRepository,
    private val chargeLines: ChargeLineRepository,
    private val chargeRuns: ChargeRunRepository,
    private val remissions: RemissionRepository,
    private val bgnOrigins: BgnOriginRepository,
    private val chargeNotes: ChargeNoteRepository,
) {
    @Transactional(readOnly = true)
    fun forUnit(unitId: UUID): UnitStatement {
        val receivables = postings.findByUnitIdAndAccount(unitId, Ledger.RECEIVABLE)
        return assemble(unitId, receivables.sumOf { it.amountMinor }, receivables, chargeLines.findByUnitId(unitId), remissions.findByUnitId(unitId))
    }

    /**
     * The unit's statement as an occupant reads it (Rule: PM-SEC-002): only what is dated from [since], the first day of
     * their stay, chosen in the queries — the charge lines of runs issued from that day, the receivables that are or settle
     * a debt dated from it, and a remission only if all it settled is. No total: the unit's total carries a previous
     * household's debts, and one over the stay alone would not be what the unit owes.
     */
    // Rule: PM-SEC-002
    @Transactional(readOnly = true)
    fun forUnitSince(unitId: UUID, since: LocalDate): UnitStatement {
        val older = postings.journalsSettlingBefore(unitId, Ledger.RECEIVABLE, since).toSet()
        val remitted = remissions.findByUnitId(unitId).filter { !it.valueDate.isBefore(since) && it.id !in older }
        return assemble(unitId, null, postings.findSettlingFrom(unitId, Ledger.RECEIVABLE, since), chargeLines.findByUnitIdIssuedFrom(unitId, since), remitted)
    }

    private fun assemble(unitId: UUID, owedMinor: Long?, receivables: List<PostingRow>, lines: List<ChargeLineRow>, remissionRows: List<RemissionRow>): UnitStatement {
        val runs = chargeRuns.findAllById(lines.map { it.chargeRunId }.distinct())
        val periodByRun = runs.associate { it.id to it.period }
        val basisByRun = runs.associate { it.id to DerivationBg.parse(it.basis.json) }
        // Rule: PM-FEE-015 — a correction is a note beside the charge, never an edit of it: each line shows its own.
        val notesByLine = chargeNotes.findByUnitId(unitId).sortedWith(compareBy({ it.valueDate }, { it.id.toString() })).groupBy { it.chargeLineId }
        val statementLines = lines
            .sortedWith(compareBy({ periodByRun[it.chargeRunId] ?: "?" }, { it.component }, { it.item ?: "" }))
            .map {
                val (rateMinor, derivationBg) = basisByRun[it.chargeRunId]?.let { b -> DerivationBg.of(it, b) } ?: (null to null)
                val onLine = notesByLine[it.id].orEmpty()
                StatementLine(
                    period = periodByRun[it.chargeRunId] ?: "?",
                    component = it.component,
                    allocationKey = it.allocationKey,
                    quantity = it.quantity,
                    amountMinor = it.amountMinor,
                    derivation = it.derivation,
                    item = it.item,
                    rateMinor = rateMinor,
                    derivationBg = derivationBg,
                    chargeLineId = it.id,
                    correctedMinor = ChargeNotes.standing(it.amountMinor, onLine),
                    notes = onLine.map { n -> StatementNote(n.id, NoteKind.valueOf(n.kind), n.amountMinor, n.valueDate.toString(), n.reason) },
                )
            }
        // Rule: PM-DEBT-010 — a remission is shown as a remission, with the decision it rests on.
        val remitted = remissionRows.sortedWith(compareBy({ it.valueDate }, { it.id.toString() }))
            .map { RemissionLine(it.valueDate.toString(), it.amountMinor, it.decisionId) }
        // Rule: PM-FEE-016 — a pre-2026 lev record is shown as it was and as it is in euro: read, never re-derived.
        val byId = receivables.associateBy { it.id }
        val bgn = (if (byId.isEmpty()) emptyList() else bgnOrigins.findAllById(byId.keys)).sortedWith(compareBy({ it.valueDate }, { it.postingId.toString() }))
            .map { BgnOriginLine.of(byId.getValue(it.postingId), it) }
        return UnitStatement(unitId, owedMinor, statementLines, remitted, bgn)
    }
}
