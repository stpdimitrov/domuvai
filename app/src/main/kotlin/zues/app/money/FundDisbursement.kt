package zues.app.money

import org.springframework.data.annotation.Id
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import java.time.LocalDate
import java.util.UUID

/**
 * A disbursement from the repair and renewal fund (Rule: PM-FUND-006): its purpose, what authorises it —
 * a GA decision (Rule: PM-FUND-007), the board's urgent decision under a GA decision's standing authorisation with its
 * reason (Rule: PM-VOTE-009), or an emergency with its justification (Rule: PM-FUND-008) — and the
 * party who signed it off. COMMITTED until paid out or cancelled, and committed money is not available
 * (Rule: PM-FUND-009). A payout is dated on the bank's value date and names who recorded it; a cancellation records
 * who withdrew it and why. It closes once, and the table refuses reopening it or rewriting what was signed off.
 */
@Table("fund_disbursement")
data class FundDisbursementRow(
    @Id val id: UUID,
    val entranceId: UUID,
    val fundAccountId: UUID,
    val amountMinor: Long,
    val currency: String,
    val purpose: String,                    // DisbursementPurpose
    val decisionId: String?,
    val passportMeasure: String?,
    val emergencyJustification: String?,
    val authorisedBy: UUID,
    val status: String,                     // DisbursementStatus
    val committedOn: LocalDate,
    val paidOn: LocalDate? = null,
    val paidBy: UUID? = null,
    val cancelledOn: LocalDate? = null,
    val cancelledBy: UUID? = null,
    val cancelReason: String? = null,
    /** The management board's reason the expense is urgent, where it rests on [decisionId]'s standing authorisation (PM-VOTE-009). */
    val urgentReason: String? = null,
)

/** What fund money may be spent on (Rule: PM-FUND-006). */
enum class DisbursementPurpose {
    /** works under чл. 48–49 ЗУЕС, and equipment */
    WORKS,
    /** a measure the building's technical passport requires — its reference is then required */
    PASSPORT_MEASURE,
    /** another purpose the general assembly decided */
    GA_PURPOSE,
}

enum class DisbursementStatus { COMMITTED, PAID, CANCELLED }

interface FundDisbursementRepository : ListCrudRepository<FundDisbursementRow, UUID> {
    fun findByEntranceId(entranceId: UUID): List<FundDisbursementRow>
}
