package zues.app.assembly

import com.fasterxml.jackson.annotation.JsonCreator
import com.fasterxml.jackson.annotation.JsonIgnore
import com.fasterxml.jackson.annotation.JsonProperty
import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/** What an idempotency hash names a standing authorisation by, apart from any other field (PM-SYS-014). */
internal const val STANDING = "standing"

/**
 * A decision's standing authorisation (Rule: PM-VOTE-009): the general assembly lets the management board decide urgent
 * repairs and non-deferrable expenses without a further meeting, up to [capMinor] in EUR minor units — required, whole
 * cents, more than nothing (PM-FEE-016) — and, where the assembly set one, until [validUntil], that day included. The cap
 * is the assembly's number, not the law's. Entered as the item is closed or the paper protocol is recorded, never edited.
 */
data class StandingAuthorisation(
    val capMinor: Long,
    val validUntil: LocalDate? = null,
    /**
     * The decision's canonical id, as [GaDecisions.standingAuthorisation] answers it (Rule: PM-VOTE-013): a sitting
     * decision's own id under it and under its absentee merge's, a paper decision's own. Spending is summed against the
     * cap by it, so a split across the two ids of one decision cannot pass it. None as entered or shown; never on the wire.
     */
    @get:JsonIgnore val decisionId: String? = null,
    /** The day the decision was taken — a sitting's day in Sofia, a paper protocol's date — from which it authorises. Port answer only. */
    @get:JsonIgnore val takenOn: LocalDate? = null,
) {
    init {
        require(capMinor > 0) { "a standing authorisation's cap is an amount in EUR cents, more than nothing (PM-VOTE-009)" }
    }

    /** Whether it authorises spending on [day]: from the day it was taken, through [validUntil] where one was set. */
    fun inForceOn(day: LocalDate): Boolean = (takenOn == null || !day.isBefore(takenOn)) && (validUntil == null || !day.isAfter(validUntil))

    /** As an idempotency hash takes it. */
    internal fun hashed(): String = "$capMinor/${validUntil ?: "-"}"

    /** Refused where it would authorise nothing: valid until a day before the decision is taken on [takenOn] (Rule: PM-VOTE-009). */
    internal fun requireFrom(takenOn: LocalDate) {
        if (validUntil != null && validUntil.isBefore(takenOn)) {
            throw LapsedAuthorisation("a standing authorisation valid until $validUntil lapses before its decision is taken on $takenOn (PM-VOTE-009)")
        }
    }

    companion object {
        /** As a request sends it: no cap, or a cap with a fraction of a cent, is refused — never cut to a whole one (PM-FEE-016). */
        @JvmStatic
        @JsonCreator
        fun of(@JsonProperty("capMinor") capMinor: BigDecimal?, @JsonProperty("validUntil") validUntil: LocalDate?): StandingAuthorisation {
            requireNotNull(capMinor) { "a standing authorisation names its cap in EUR cents (PM-VOTE-009)" }
            val whole = runCatching { capMinor.longValueExact() }.getOrElse { _ -> throw IllegalArgumentException("a standing authorisation's cap is whole EUR cents (PM-FEE-016)") }
            return StandingAuthorisation(whole, validUntil)
        }
    }
}

/** A standing authorisation that lapses before its decision is taken — it would authorise nothing: a 400. */
class LapsedAuthorisation(message: String) : IllegalArgumentException(message)

/** A standing authorisation as it is kept: of a sitting's decision or of a paper decision, never both, at most one each. */
@Table("standing_authorisation")
data class StandingAuthorisationRow(
    @Id val id: UUID,
    val decisionId: UUID?,
    val paperDecisionId: UUID?,
    val capMinor: Long,
    val validUntil: LocalDate?,
)

interface StandingAuthorisationRepository : ListCrudRepository<StandingAuthorisationRow, UUID> {
    fun findByDecisionId(decisionId: UUID): StandingAuthorisationRow?
    fun findByPaperDecisionId(paperDecisionId: UUID): StandingAuthorisationRow?
    fun findByDecisionIdIn(decisionIds: Collection<UUID>): List<StandingAuthorisationRow>
    fun findByPaperDecisionIdIn(paperDecisionIds: Collection<UUID>): List<StandingAuthorisationRow>
}

/** Keeps and reads standing authorisations (Rule: PM-VOTE-009): added with the decision, never changed. */
@Component
class StandingAuthorisations(private val aggregates: JdbcAggregateTemplate, private val rows: StandingAuthorisationRepository) {
    // Rule: PM-VOTE-009
    fun keep(mark: StandingAuthorisation?, decisionId: UUID? = null, paperDecisionId: UUID? = null) {
        mark?.let { aggregates.insert(StandingAuthorisationRow(UUID.randomUUID(), decisionId, paperDecisionId, it.capMinor, it.validUntil)) }
    }

    fun ofDecision(decisionId: UUID): StandingAuthorisation? = rows.findByDecisionId(decisionId)?.let(::markOf)

    fun ofPaper(paperDecisionId: UUID): StandingAuthorisation? = rows.findByPaperDecisionId(paperDecisionId)?.let(::markOf)

    /** Which of these sitting and paper decisions carry one — one read each, however many decisions are asked after. */
    fun marked(decisionIds: Collection<UUID>, paperDecisionIds: Collection<UUID>): List<UUID> =
        (if (decisionIds.isEmpty()) emptyList() else rows.findByDecisionIdIn(decisionIds).mapNotNull { it.decisionId }) +
            (if (paperDecisionIds.isEmpty()) emptyList() else rows.findByPaperDecisionIdIn(paperDecisionIds).mapNotNull { it.paperDecisionId })

    private fun markOf(row: StandingAuthorisationRow) = StandingAuthorisation(row.capMinor, row.validUntil)
}
