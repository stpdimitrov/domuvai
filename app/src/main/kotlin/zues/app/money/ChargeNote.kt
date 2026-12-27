package zues.app.money

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.identity_org.Deployment
import zues.app.identity_org.DeploymentMode
import zues.app.intake.GoLiveGate
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/** Which way a note corrects its charge (Rule: PM-FEE-015): a credit note lowers it, a debit note adds to it. */
enum class NoteKind { CREDIT, DEBIT }

/**
 * A credit or debit note against one issued charge line (Rule: PM-FEE-015) — immutable, citing the line it corrects and
 * why. Its id is the journal id of its postings; `basis` records the rule, the line and what stood of it (ADR-006).
 */
@Table("charge_note")
data class ChargeNoteRow(
    @Id val id: UUID,
    val entranceId: UUID,
    val chargeLineId: UUID,
    val unitId: UUID,
    val kind: String,
    val amountMinor: Long,
    val currency: String,
    val valueDate: LocalDate,
    val reason: String,
    val basis: JsonbValue,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val idempotencyKey: String,
    val recordedBy: UUID?,
)

interface ChargeNoteRepository : ListCrudRepository<ChargeNoteRow, UUID> {
    fun findByEntranceIdAndIdempotencyKey(entranceId: UUID, idempotencyKey: String): ChargeNoteRow?
    fun findByChargeLineId(chargeLineId: UUID): List<ChargeNoteRow>
    fun findByUnitId(unitId: UUID): List<ChargeNoteRow>
}

/** A note to issue: the charge line it corrects, which way, how much, on which day, and why. */
data class IssueChargeNoteRequest(val chargeLineId: UUID, val kind: NoteKind, val amountMinor: Long, val valueDate: String, val reason: String)

/** An issued note, and what now stands of the charge it corrects: the line as issued, with every note on it applied. */
data class ChargeNoteView(
    val noteId: UUID,
    val entranceId: UUID,
    val chargeLineId: UUID,
    val unitId: UUID,
    val kind: NoteKind,
    val amountMinor: Long,
    val valueDate: String,
    val reason: String,
    val issuedMinor: Long,
    val correctedMinor: Long,
)

/** A credit note larger than what still stands of its charge, or a note on a run not yet issued — a 409: a note corrects an issued charge, it never turns it negative. */
class CreditNoteExceedsCharge(message: String) : RuntimeException(message)

/**
 * Issues credit and debit notes (Rule: PM-FEE-015). An issued charge line is never rewritten — the database keeps it
 * from UPDATE and DELETE — so a correction is a note citing it, with its own balanced journal:
 * - a **credit note** debits the line's income stream back and credits the unit's receivable, settling the debts that
 *   line raised (the charge's own and its debit notes'), oldest first; what was already paid of them goes to the unit's
 *   ADVANCE — a correction of a paid bill leaves the owner in credit, never a negative debt. Never more than what still
 *   stands of the line: as issued, plus its debit notes, less its credit notes.
 * - a **debit note** debits the unit's receivable with a new debt dated on the note — never back-dated onto the bill,
 *   so no arrear is aged from a day nothing was billed — and credits the line's income stream.
 * A note is dated on or after its charge and never after today; it takes the unit's lock, as a payment does.
 * In a PROFESSIONAL deployment a debit note is refused until the entrance's fee sheet has reproduced (ADR-012 §7), as a
 * charge run is; a credit note is never gated.
 */
@Service
class ChargeNoteService(
    private val notes: ChargeNoteRepository,
    private val chargeLines: ChargeLineRepository,
    private val chargeRuns: ChargeRunRepository,
    private val postings: PostingRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val jdbc: JdbcTemplate,
    private val clock: Clock,
    private val goLive: GoLiveGate,
    private val deployment: Deployment,
) {
    // Rule: PM-FEE-015
    @Transactional
    fun issue(entranceId: UUID, idempotencyKey: String, request: IssueChargeNoteRequest, recordedBy: UUID?, by: PostingActor): ChargeNoteView {
        require(idempotencyKey.isNotBlank()) { "an Idempotency-Key is required" }
        val line = chargeLines.findById(request.chargeLineId).orElse(null)?.takeIf { it.entranceId == entranceId }
            ?: throw NoSuchElementException("charge line ${request.chargeLineId} is not a charge of entrance $entranceId")
        // The unit's payments and remissions take the same lock: a note and a payment must not both settle one debt.
        jdbc.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?, 0))", Int::class.java, line.unitId.toString())

        notes.findByEntranceIdAndIdempotencyKey(entranceId, idempotencyKey)?.let { prior ->
            if (prior.chargeLineId != request.chargeLineId || prior.kind != request.kind.name || prior.amountMinor != request.amountMinor ||
                prior.valueDate.toString() != request.valueDate || prior.reason != request.reason
            ) throw IdempotencyKeyReused("Idempotency-Key $idempotencyKey was used for a different note")
            return view(prior, line)
        }

        // Rule: PM-FEE-014 — ADR-012 §7: a debit note bills for real, so it waits as a charge run does; a credit note never does
        if (request.kind == NoteKind.DEBIT && deployment.mode == DeploymentMode.PROFESSIONAL && !goLive.reproducedFor(entranceId)) {
            throw NotReproducedYet()
        }

        require(request.amountMinor > 0) { "a note must be a positive amount" }
        require(request.reason.isNotBlank()) { "a note states why it corrects the charge (PM-FEE-015)" }
        val run = chargeRuns.findById(line.chargeRunId).orElseThrow()
        if (run.status != RUN_ISSUED) throw CreditNoteExceedsCharge("charge run ${run.id} is not issued; only an issued charge is corrected by a note")
        val valueDate = LocalDate.parse(request.valueDate)
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        require(!valueDate.isAfter(today)) { "a note cannot be dated after today ($today)" }
        require(!valueDate.isBefore(run.legalDate)) { "a note cannot be dated before the charge it corrects (${run.legalDate})" }

        val earlier = notes.findByChargeLineId(line.id)
        val standing = ChargeNotes.standing(line.amountMinor, earlier)
        if (request.kind == NoteKind.CREDIT && request.amountMinor > standing) {
            throw CreditNoteExceedsCharge("charge line ${line.id} stands at $standing; a credit note of ${request.amountMinor} exceeds it (PM-FEE-015)")
        }
        val debtDates = ChargeNotes.debtDates(run.legalDate, earlier)
        val debts = Ledger.openDebts(postings.findByUnitIdAndAccount(line.unitId, Ledger.RECEIVABLE), valueDate).filter { it.valueDate in debtDates }
        val basis = BasisJson.canonical(
            sortedMapOf(
                "rule" to "PM-FEE-015",
                "chargeLineId" to line.id.toString(),
                "chargeRunId" to run.id.toString(),
                "component" to line.component,
                "kind" to request.kind.name,
                "amountMinor" to request.amountMinor,
                "valueDate" to valueDate.toString(),
                "reason" to request.reason,
                "issuedMinor" to line.amountMinor,
                "standingMinor" to standing,
                "openDebts" to debts.sortedBy { it.valueDate }
                    .map { sortedMapOf("debtDate" to it.valueDate.toString(), "outstandingMinor" to it.outstandingMinor) },
            ),
        )
        val note = ChargeNoteRow(
            UUID.randomUUID(), entranceId, line.id, line.unitId, request.kind.name, request.amountMinor, "EUR", valueDate, request.reason,
            JsonbValue(basis), BasisJson.hash(basis), CATALOGUE_VERSION, ENGINE_VERSION, idempotencyKey, recordedBy,
        )
        aggregates.insert(note)
        val settles = if (request.kind == NoteKind.CREDIT) PaymentAllocation.allocate(debts, request.amountMinor) else null
        Ledger.forNote(note, line.component, settles, by).forEach { aggregates.insert(it) }                 // Rule: PM-PMC-013
        return view(note, line)
    }

    private fun view(note: ChargeNoteRow, line: ChargeLineRow) = ChargeNoteView(
        note.id, note.entranceId, note.chargeLineId, note.unitId, NoteKind.valueOf(note.kind), note.amountMinor, note.valueDate.toString(),
        note.reason, line.amountMinor, ChargeNotes.standing(line.amountMinor, notes.findByChargeLineId(line.id)),
    )
}

/** Pure arithmetic of notes on one line (Rule: PM-FEE-015) — no clock, no I/O. */
object ChargeNotes {
    /** What stands of a charge line: as issued, plus its debit notes, less its credit notes. */
    fun standing(issuedMinor: Long, notes: List<ChargeNoteRow>): Long =
        issuedMinor + notes.sumOf { if (it.kind == NoteKind.DEBIT.name) it.amountMinor else -it.amountMinor }

    /** The dates of the debts a line raised: its run's legal date, and each of its debit notes' dates. */
    fun debtDates(chargeDate: LocalDate, notes: List<ChargeNoteRow>): Set<LocalDate> =
        setOf(chargeDate) + notes.filter { it.kind == NoteKind.DEBIT.name }.map { it.valueDate }
}
