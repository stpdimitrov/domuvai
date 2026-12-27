package zues.app.money

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.repository.query.Query
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.assembly.GaDecisions
import zues.app.registry.Units
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/**
 * A recorded remission (Rule: PM-DEBT-010) — immutable, citing the GA decision that remitted the debt. Its id is the
 * journal id of its postings; `basis` records the rule, the decision and the debts it saw (ADR-006). `recorded_at` is
 * left to the database default.
 */
@Table("remission")
data class RemissionRow(
    @Id val id: UUID,
    val entranceId: UUID,
    val unitId: UUID,
    val amountMinor: Long,
    val currency: String,
    val valueDate: LocalDate,
    val decisionId: String,
    val basis: JsonbValue,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val idempotencyKey: String,
    val recordedBy: UUID?,
)

interface RemissionRepository : ListCrudRepository<RemissionRow, UUID> {
    fun findByEntranceIdAndIdempotencyKey(entranceId: UUID, idempotencyKey: String): RemissionRow?
    fun findByUnitId(unitId: UUID): List<RemissionRow>

    /**
     * The unit's remissions none of whose receivable legs settles a debt dated before [since] (Rule: PM-SEC-002). One
     * dated before that day is among them never: a remission settles only debts dated up to its own day.
     */
    @Query(
        """SELECT * FROM remission r WHERE r.unit_id = :unitId AND NOT EXISTS (SELECT 1 FROM posting p WHERE p.journal_id = r.id
           AND p.unit_id = :unitId AND p.account = 'RECEIVABLE' AND COALESCE(p.settles_value_date, p.value_date) < :since)""",
    )
    fun findByUnitIdSettlingFrom(unitId: UUID, since: LocalDate): List<RemissionRow>
}

/** A remission to record: the unit, how much of its debt, on which day, and the GA decision (its protocol) that remitted it. */
data class RecordRemissionRequest(val unitId: UUID, val amountMinor: Long, val valueDate: String, val decisionId: String)

/** A remission and the debts it settled, oldest first (Rule: PM-DEBT-010) — built from its journal, so every read is the same. */
data class RemissionView(
    val remissionId: UUID,
    val entranceId: UUID,
    val unitId: UUID,
    val amountMinor: Long,
    val valueDate: String,
    val decisionId: String,
    val allocation: List<AllocatedPart>,
) {
    companion object {
        fun of(r: RemissionRow, journal: List<PostingRow>) = RemissionView(
            r.id, r.entranceId, r.unitId, r.amountMinor, r.valueDate.toString(), r.decisionId,
            journal.filter { it.account == Ledger.RECEIVABLE }.sortedBy(Ledger::debtDate)
                .map { AllocatedPart(Ledger.debtDate(it).toString(), -it.amountMinor) },
        )
    }
}

/** A remission larger than what the unit owes on its date — a 409: a remission settles debt, it never makes an advance. */
class RemissionExceedsDebt(message: String) : RuntimeException(message)

/** A remission that, with the unit's earlier ones under the same decision, would pass the ceiling it voted — a 409. */
class RemissionOverCeiling(message: String) : RuntimeException(message)

/**
 * Records remissions (Rule: PM-DEBT-010). The general assembly may remit a unit's obligations; a write-off is recorded
 * only against a passed decision of the entrance, and only as a balanced journal — the ledger is append-only, and there
 * is no other way to lower what a unit owes than money arriving (PM-DEBT-008) or this. A remission settles the unit's
 * open debts in the order a payment does — oldest first (PaymentAllocation) — and never more than they total. The
 * decision must carry a remission mark naming the unit ([GaDecisions.remission]); where it voted a ceiling for the unit,
 * the unit's remissions under that decision — summed by its canonical id, whichever of its ids each cited — stay within it.
 */
@Service
class RemissionService(
    private val remissions: RemissionRepository,
    private val postings: PostingRepository,
    private val units: Units,
    private val decisions: GaDecisions,
    private val aggregates: JdbcAggregateTemplate,
    private val jdbc: JdbcTemplate,
    private val clock: Clock,
) {
    // Rule: PM-DEBT-010
    @Transactional
    fun record(entranceId: UUID, idempotencyKey: String, request: RecordRemissionRequest, recordedBy: UUID?, by: PostingActor): RemissionView {
        require(idempotencyKey.isNotBlank()) { "an Idempotency-Key is required" }
        // The unit's payments take the same lock: a payment and a remission must not both settle one debt.
        jdbc.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?, 0))", Int::class.java, request.unitId.toString())

        remissions.findByEntranceIdAndIdempotencyKey(entranceId, idempotencyKey)?.let { prior ->
            if (prior.unitId != request.unitId || prior.amountMinor != request.amountMinor ||
                prior.valueDate.toString() != request.valueDate || prior.decisionId != request.decisionId
            ) throw IdempotencyKeyReused("Idempotency-Key $idempotencyKey was used for a different remission")
            return RemissionView.of(prior, postings.findByJournalId(prior.id))
        }

        require(request.amountMinor > 0) { "a remission must be a positive amount" }
        val valueDate = LocalDate.parse(request.valueDate)
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        require(!valueDate.isAfter(today)) { "a remission cannot be dated after today ($today)" }
        if (units.forEntrance(entranceId, valueDate).none { it.unitId == request.unitId }) {
            throw NoSuchElementException("unit ${request.unitId} is not in entrance $entranceId")
        }
        require(decisions.passed(entranceId, request.decisionId)) {
            "no passed GA decision of this entrance is ${request.decisionId}: a write-off requires a protocol reference (PM-DEBT-010)"
        }
        val mark = requireNotNull(decisions.remission(entranceId, request.decisionId)) {
            "decision ${request.decisionId} carries no remission mark: it remits no unit's debt (PM-DEBT-010)"
        }
        val remitted = requireNotNull(mark.of(request.unitId)) {
            "decision ${request.decisionId} does not remit the debt of unit ${request.unitId} (PM-DEBT-010)"
        }

        val debts = Ledger.openDebts(postings.findByUnitIdAndAccount(request.unitId, Ledger.RECEIVABLE), valueDate)
        val owed = debts.sumOf { it.outstandingMinor }
        if (request.amountMinor > owed) {
            throw RemissionExceedsDebt("unit ${request.unitId} owes $owed on $valueDate; a remission of ${request.amountMinor} exceeds it")
        }
        remitted.ceilingMinor?.let { ceiling -> withinCeiling(entranceId, request, checkNotNull(mark.decisionId), ceiling) }
        val allocation = PaymentAllocation.allocate(debts, request.amountMinor)
        val basis = BasisJson.canonical(
            sortedMapOf(
                "rule" to "PM-DEBT-010",
                "decisionId" to request.decisionId,
                "allocationRule" to allocation.rule,
                "amountMinor" to request.amountMinor,
                "valueDate" to valueDate.toString(),
                "openDebts" to debts.sortedBy { it.valueDate }
                    .map { sortedMapOf("debtDate" to it.valueDate.toString(), "outstandingMinor" to it.outstandingMinor) },
            ),
        )
        val remission = RemissionRow(
            UUID.randomUUID(), entranceId, request.unitId, request.amountMinor, "EUR", valueDate, request.decisionId,
            JsonbValue(basis), BasisJson.hash(basis), CATALOGUE_VERSION, ENGINE_VERSION, idempotencyKey, recordedBy,
        )
        aggregates.insert(remission)
        val journal = Ledger.forRemission(remission, allocation, by)                 // Rule: PM-PMC-013
        journal.forEach { aggregates.insert(it) }
        return RemissionView.of(remission, journal)
    }

    /**
     * The unit's remissions under [decisionId] — each cited id asked once for its decision's canonical id (PM-VOTE-013),
     * the id as cited where none answers — and this one, never past the [ceiling] the decision voted. Read under the
     * unit's lock, so two remissions cannot both fit the same room.
     */
    // Rule: PM-DEBT-010
    private fun withinCeiling(entranceId: UUID, request: RecordRemissionRequest, decisionId: String, ceiling: Long) {
        val earlier = remissions.findByUnitId(request.unitId).filter { it.entranceId == entranceId }
        val canonical = earlier.map { it.decisionId }.distinct().associateWith { decisions.remission(entranceId, it)?.decisionId ?: it }
        val already = earlier.filter { canonical.getValue(it.decisionId) == decisionId }.sumOf { it.amountMinor }
        if (already + request.amountMinor > ceiling) {
            throw RemissionOverCeiling(
                "decision $decisionId remits at most $ceiling of unit ${request.unitId}'s debt; $already is remitted, ${request.amountMinor} more passes it (PM-DEBT-010)",
            )
        }
    }
}
