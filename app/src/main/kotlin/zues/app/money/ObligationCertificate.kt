package zues.app.money

import org.springframework.data.annotation.Id
import org.springframework.data.annotation.ReadOnlyProperty
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.policy.Asking
import zues.app.registry.Units
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** An issued certificate of a unit's outstanding obligations (Rule: PM-DEBT-007) — immutable; its figure frozen at issue. */
@Table("obligation_certificate")
data class ObligationCertificateRow(
    @Id val id: UUID,
    val entranceId: UUID,
    val unitId: UUID,
    val issuedOn: LocalDate,
    val totalMinor: Long,
    val advanceMinor: Long,
    val netMinor: Long,
    val basis: JsonbValue,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val idempotencyKey: String,
    val issuedBy: UUID?,
    @ReadOnlyProperty val issuedAt: Instant? = null,
)

interface ObligationCertificateRepository : ListCrudRepository<ObligationCertificateRow, UUID> {
    fun findByEntranceIdAndIdempotencyKey(entranceId: UUID, idempotencyKey: String): ObligationCertificateRow?
    fun findByUnitId(unitId: UUID): List<ObligationCertificateRow>
}

/** What was done with a unit's certificates (Rule: PM-DEBT-007, PM-SEC-004). */
enum class CertificateAct { ISSUE, READ }

/** One entry of the certificates' log (Rule: PM-DEBT-007, PM-SEC-004): an issue or a read, by whom, allowed by which rule. Insert-only. */
@Table("obligation_certificate_log")
data class ObligationCertificateLogRow(
    @Id val id: UUID,
    val entranceId: UUID,
    val unitId: UUID,
    val certificateId: UUID?,
    val act: String,
    val actor: UUID?,
    val loginIssuer: String?,
    val loginSubject: String?,
    val ruleId: String,
    @ReadOnlyProperty val at: Instant? = null,
)

/**
 * A certificate as issued (Rule: PM-DEBT-007): the unit, the day it was issued, who signed it, and the figure frozen
 * then — owed, the credit the unit held, and what it still owed after that credit — with what pins its basis.
 */
data class ObligationCertificateView(
    val certificateId: UUID, val entranceId: UUID, val unitId: UUID, val issuedOn: String,
    val totalMinor: Long, val advanceMinor: Long, val netMinor: Long,
    val issuedBy: UUID?, val issuedAt: Instant?, val basisHash: String, val lawVersion: String, val engineVersion: String,
) {
    companion object {
        fun of(r: ObligationCertificateRow) = ObligationCertificateView(
            r.id, r.entranceId, r.unitId, r.issuedOn.toString(), r.totalMinor, r.advanceMinor, r.netMinor,
            r.issuedBy, r.issuedAt, r.basisHash, r.lawVersion, r.engineVersion,
        )
    }
}

/**
 * Certificates of outstanding obligations (Rule: PM-DEBT-007). One is issued on today's legal date in Sofia (PM-SYS-004)
 * — never a date the caller picks — with the unit's arrears read on that date (PM-DEBT-001), and stored with that figure:
 * a later posting, even one value-dated on or before the issue day, never changes it. Every issue and every read is
 * entered in the log (PM-SEC-004).
 */
@Service
class ObligationCertificateService(
    private val certificates: ObligationCertificateRepository,
    private val arrears: ArrearsService,
    private val units: Units,
    private val aggregates: JdbcAggregateTemplate,
    private val jdbc: JdbcTemplate,
    private val clock: Clock,
) {
    // Rule: PM-DEBT-007
    @Transactional
    fun issue(entranceId: UUID, unitId: UUID, idempotencyKey: String, who: Asking, ruleId: String): ObligationCertificateView {
        require(idempotencyKey.isNotBlank()) { "an Idempotency-Key is required" }
        // The unit's payments take the same lock: the figure is the debt as it stands.
        jdbc.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?, 0))", Int::class.java, unitId.toString())

        certificates.findByEntranceIdAndIdempotencyKey(entranceId, idempotencyKey)?.let { prior ->
            if (prior.unitId != unitId) throw IdempotencyKeyReused("Idempotency-Key $idempotencyKey was used for another unit's certificate")
            logged(CertificateAct.READ, entranceId, unitId, prior.id, who, ruleId)   // served again: a read of it
            return ObligationCertificateView.of(prior)
        }

        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        if (units.forEntrance(entranceId, today).none { it.unitId == unitId }) throw NoSuchElementException("unit $unitId is not in entrance $entranceId")
        val owed = arrears.forUnit(unitId, today)
        val basis = BasisJson.canonical(
            sortedMapOf(
                "rule" to "PM-DEBT-007",
                "entranceId" to entranceId.toString(),
                "unitId" to unitId.toString(),
                "issuedOn" to today.toString(),
                "totalMinor" to owed.totalMinor,
                "advanceMinor" to owed.advanceMinor,
                "netMinor" to owed.netMinor,
                "remittedMinor" to owed.remittedMinor,
                "buckets" to owed.buckets.associate { it.band to it.amountMinor },
                "oldestDueOn" to owed.oldestDebt?.dueOn?.toString(),
                "dunningStep" to owed.dunningStep?.name,
            ),
        )
        val row = ObligationCertificateRow(
            UUID.randomUUID(), entranceId, unitId, today, owed.totalMinor, owed.advanceMinor, owed.netMinor,
            JsonbValue(basis), BasisJson.hash(basis), CATALOGUE_VERSION, ENGINE_VERSION, idempotencyKey, who.party,
        )
        aggregates.insert(row)
        logged(CertificateAct.ISSUE, entranceId, unitId, row.id, who, ruleId)
        return ObligationCertificateView.of(certificates.findById(row.id).orElse(row))   // with the database's timestamp
    }

    /** A unit's certificates, the latest first (Rule: PM-DEBT-007) — the read is logged (PM-SEC-004). */
    // Rule: PM-DEBT-007
    @Transactional
    fun list(entranceId: UUID, unitId: UUID, who: Asking, ruleId: String): List<ObligationCertificateView> {
        logged(CertificateAct.READ, entranceId, unitId, null, who, ruleId)
        return certificates.findByUnitId(unitId).filter { it.entranceId == entranceId }
            .sortedWith(compareByDescending<ObligationCertificateRow> { it.issuedOn }.thenByDescending { it.issuedAt })
            .map(ObligationCertificateView::of)
    }

    /** One certificate as issued (Rule: PM-DEBT-007) — the read is logged (PM-SEC-004); one not of this unit is not found. */
    // Rule: PM-DEBT-007
    @Transactional
    fun read(entranceId: UUID, unitId: UUID, certificateId: UUID, who: Asking, ruleId: String): ObligationCertificateView {
        val row = certificates.findById(certificateId).orElse(null)?.takeIf { it.entranceId == entranceId && it.unitId == unitId }
            ?: throw NoSuchElementException("no certificate $certificateId was issued for unit $unitId")
        logged(CertificateAct.READ, entranceId, unitId, row.id, who, ruleId)
        return ObligationCertificateView.of(row)
    }

    // Rule: PM-DEBT-007 — certificate generation is logged; Rule: PM-SEC-004 — and so is every read of one.
    private fun logged(act: CertificateAct, entranceId: UUID, unitId: UUID, certificateId: UUID?, who: Asking, ruleId: String) {
        aggregates.insert(
            ObligationCertificateLogRow(
                UUID.randomUUID(), entranceId, unitId, certificateId, act.name, who.party, who.login?.issuer, who.login?.subject, ruleId,
            ),
        )
    }
}
