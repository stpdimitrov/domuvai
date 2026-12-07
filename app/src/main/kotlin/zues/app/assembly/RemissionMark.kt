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
import java.util.UUID

/** A unit whose debt a decision remits, and up to how much in EUR minor units where the assembly voted a ceiling (Rule: PM-DEBT-010). */
data class RemittedUnit(val unitId: UUID, val ceilingMinor: Long? = null) {
    init {
        require(ceilingMinor == null || ceilingMinor > 0) { "a remission ceiling is an amount in EUR cents, more than nothing (PM-DEBT-010)" }
    }

    companion object {
        /** As a request sends it: a ceiling with a fraction of a cent is refused, never cut to a whole one (PM-FEE-016). */
        @JvmStatic
        @JsonCreator
        fun of(@JsonProperty("unitId") unitId: UUID, @JsonProperty("ceilingMinor") ceilingMinor: BigDecimal?): RemittedUnit =
            RemittedUnit(unitId, ceilingMinor?.let { runCatching { it.longValueExact() }.getOrElse { _ -> throw IllegalArgumentException("a remission ceiling is whole EUR cents (PM-FEE-016)") } })
    }
}

/**
 * A decision's remission mark (Rule: PM-DEBT-010), entered as its item is closed or its paper protocol is recorded, and
 * never edited: the units whose debt it remits, each once, and for each a ceiling only where the assembly voted one.
 */
data class RemissionMark(
    val units: List<RemittedUnit>,
    /**
     * The decision's canonical id, as [GaDecisions.remission] answers it (Rule: PM-VOTE-013): a sitting decision's own
     * id under it and under its absentee merge's, a paper decision's own. Remissions are summed against a ceiling by it.
     * None on a mark as entered or shown; never on the wire.
     */
    @get:JsonIgnore val decisionId: String? = null,
) {
    init {
        require(units.isNotEmpty()) { "a remission mark names the units it remits (PM-DEBT-010)" }
        require(units.map { it.unitId }.toSet().size == units.size) { "a remission mark names each unit once (PM-DEBT-010)" }
    }

    /** What the mark remits for [unitId]; none where it does not name the unit. */
    fun of(unitId: UUID): RemittedUnit? = units.firstOrNull { it.unitId == unitId }

    /** As an idempotency hash takes it: the order the units were sent in does not make another request. */
    internal fun hashed(): String = units.sortedBy { it.unitId }.joinToString(";") { "${it.unitId}=${it.ceilingMinor ?: "-"}" }
}

/** One unit of a decision's remission mark as it is kept: of a sitting's decision or of a paper decision, never both. */
@Table("remission_mark")
data class RemissionMarkLine(
    @Id val id: UUID,
    val decisionId: UUID?,
    val paperDecisionId: UUID?,
    val unitId: UUID,
    val ceilingMinor: Long?,
)

interface RemissionMarkLineRepository : ListCrudRepository<RemissionMarkLine, UUID> {
    fun findByDecisionId(decisionId: UUID): List<RemissionMarkLine>
    fun findByPaperDecisionId(paperDecisionId: UUID): List<RemissionMarkLine>
}

/** Keeps and reads remission marks (Rule: PM-DEBT-010): a line per unit remitted, added with the decision and never changed. */
@Component
class RemissionMarks(private val aggregates: JdbcAggregateTemplate, private val lines: RemissionMarkLineRepository) {
    // Rule: PM-DEBT-010
    fun keep(mark: RemissionMark?, decisionId: UUID? = null, paperDecisionId: UUID? = null) {
        mark?.units?.forEach { aggregates.insert(RemissionMarkLine(UUID.randomUUID(), decisionId, paperDecisionId, it.unitId, it.ceilingMinor)) }
    }

    fun ofDecision(decisionId: UUID): RemissionMark? = markOf(lines.findByDecisionId(decisionId))

    fun ofPaper(paperDecisionId: UUID): RemissionMark? = markOf(lines.findByPaperDecisionId(paperDecisionId))

    private fun markOf(kept: List<RemissionMarkLine>): RemissionMark? =
        kept.takeIf { it.isNotEmpty() }?.let { l -> RemissionMark(l.sortedBy { it.unitId }.map { RemittedUnit(it.unitId, it.ceilingMinor) }) }
}
