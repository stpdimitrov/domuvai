package zues.app.money

import org.springframework.beans.factory.annotation.Value
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.identity_org.Deployment
import zues.app.identity_org.DeploymentMode
import zues.app.intake.GoLiveGate
import zues.app.registry.UnitForCharging
import zues.law.AllocationKey
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/** What issuing a run returns. */
data class ChargeRunIssued(
    val chargeRunId: UUID,
    val entranceId: UUID,
    val period: String,
    val totalMinor: Long,
    val lineCount: Int,
)

/** Raised after a run is stored — the outbox event other modules can react to. */
data class ChargeRunPersisted(val chargeRunId: UUID, val entranceId: UUID, val period: String)

/** A run already exists for this entrance and period (PM-FEE-015: bills are not reissued). */
class ChargeRunAlreadyIssued(message: String) : RuntimeException(message)

/** The entrance's fee sheet has not reproduced to the cent, so a firm does not bill it yet, by a run or a debit note (ADR-012 §7). */
class NotReproducedYet : RuntimeException(
    "no real charge run until a fee sheet of this entrance has reproduced to the cent through the dry-run " +
        "(ADR-012 §7, PM-FEE-014): record the reproduction, then issue",
)

/**
 * Issues a charge run: compute it from registry units, then store the header and its lines as
 * immutable rows carrying the basis that produced them (PM-FEE-014). The whole issue is one
 * transaction. A period is billed once — a second attempt is refused (PM-FEE-015), never a
 * silent second bill. In a PROFESSIONAL deployment nothing is billed before the entrance's sheet has reproduced
 * (ADR-012 §7); a SELF_MANAGED owner-manager has no firm's sheet to reproduce and is not gated. Previews never pass here.
 */
@Service
class ChargeRunStore(
    private val runs: ChargeRunService,
    private val chargeRuns: ChargeRunRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val events: ApplicationEventPublisher,
    private val goLive: GoLiveGate,
    private val deployment: Deployment,
    @Value("\${domuvai.money.sale-split:BY_DUE_DAY}") private val saleSplit: SaleSplit = SaleSplit.BY_DUE_DAY,
) {
    // Rule: PM-FEE-012
    @Transactional
    fun issue(entranceId: UUID, request: StoredChargeRunRequest, by: PostingActor): ChargeRunIssued {
        // Rule: PM-FEE-014 — ADR-012 §7: a firm bills nothing for real until the sheet reproduces
        if (deployment.mode == DeploymentMode.PROFESSIONAL && !goLive.reproducedFor(entranceId)) throw NotReproducedYet()
        if (chargeRuns.existsByEntranceIdAndPeriod(entranceId, request.period)) {
            throw ChargeRunAlreadyIssued("entrance $entranceId already has a charge run for ${request.period}")
        }
        val computed = runs.compute(entranceId, request)
        computed.belowFloor?.let { throw it }                                           // Rule: PM-FUND-002 — nothing is stored
        computed.version.basisSupersededBy?.let { correction ->                         // Rule: PM-FEE-012 — billed on the decision in force (DEC-02)
            throw IllegalArgumentException(
                "the tariff version in force in ${request.period} rests on decision ${computed.version.basisRef()}, superseded by its correction " +
                    "$correction: record a version under $correction before issuing; nothing issued is changed (PM-FEE-012)",
            )
        }
        val run = computed.run
        if (run.missingReadings.isNotEmpty()) {                                         // Rule: PM-FEE-017
            // An issued period is final (PM-FEE-015): a unit left unread would stay unbilled for good. The preview
            // lists what is missing; issuing waits for the readings, or for the item to leave the run.
            throw IllegalArgumentException(
                "no reading for " + run.missingReadings.joinToString { "${it.item} of unit ${it.unitId}" } +
                    " — record it before issuing; nothing is estimated (PM-FEE-017)",
            )
        }
        val unitsById = computed.units.associateBy { it.unitId.toString() }
        val runId = UUID.randomUUID()

        val basisJson = BasisJson.of(run, computed.version.id, computed.counting, saleSplit, runFloorBasis(computed.floor), computed.version.contractClause)   // Rule: PM-FEE-012, PM-FEE-005, PM-ORG-011, PM-FUND-002
        aggregates.insert(
            ChargeRunRow(
                id = runId,
                entranceId = entranceId,
                period = run.period,
                legalDate = LocalDate.parse(run.legalDate),
                basis = JsonbValue(basisJson),
                basisHash = BasisJson.hash(basisJson),
                lawVersion = run.lawVersion,
                engineVersion = run.engineVersion,
                status = RUN_ISSUED,
            ),
        )

        var lineCount = 0
        run.charges.forEach { charge ->
            val unit = unitsById.getValue(charge.unitId)
            charge.lines.forEach { line ->
                aggregates.insert(
                    ChargeLineRow(
                        id = UUID.randomUUID(),
                        entranceId = entranceId,
                        chargeRunId = runId,
                        unitId = UUID.fromString(charge.unitId),
                        component = line.stream.name,
                        allocationKey = line.key.name,
                        quantity = if (line.key == AllocationKey.METERED) {           // Rule: PM-FEE-017 — the reading itself
                            readingQuantity(run.basis.units.first { it.unitId == charge.unitId }.readings.getValue(line.item!!))
                        } else {
                            quantityFor(line.key, unit, charge.persons)
                        },
                        amountMinor = line.amount.amountMinor,
                        currency = "EUR",
                        derivation = line.derivation,
                        decisionId = line.decisionId,
                        item = line.item?.name,
                    ),
                )
                lineCount++
            }
        }

        // The double-entry side: one journal per run (its id is the run's), debits and credits
        // balancing to zero — checked here in code and again by the deferred DB trigger.
        Ledger.forRun(run, entranceId, runId, LocalDate.parse(run.legalDate), by)   // Rule: PM-PMC-013
            .forEach { aggregates.insert(it) }

        events.publishEvent(ChargeRunPersisted(runId, entranceId, run.period))
        return ChargeRunIssued(runId, entranceId, run.period, run.total.amountMinor, lineCount)
    }

    /** The quantity of the allocation key this line covers for the unit (numeric(12,6)). */
    private fun quantityFor(key: AllocationKey, unit: UnitForCharging, persons: BigDecimal): BigDecimal = when (key) {
        AllocationKey.BY_IDEAL_PARTS -> BigDecimal(unit.idealParts).setScale(6)
        AllocationKey.PER_UNIT -> BigDecimal.ONE.setScale(6)
        AllocationKey.PER_PERSON -> persons.setScale(6)
        AllocationKey.METERED -> throw IllegalStateException("a metered line's quantity is its reading (PM-FEE-017)")
    }
}
