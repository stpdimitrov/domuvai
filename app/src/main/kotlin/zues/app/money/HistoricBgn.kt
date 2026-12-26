package zues.app.money

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.law.BgnConversion
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import zues.law.bgnToEur
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/**
 * Where a euro posting came from when it was a lev amount before the euro (Rule: PM-FEE-016): the original stotinki,
 * the rate row it was converted at (its value exact, its first day) and the cents it became — the posting's own amount,
 * which the database ties to it. Added to, never changed.
 */
@Table("posting_bgn_origin")
data class BgnOriginRow(
    @Id val postingId: UUID,
    val entranceId: UUID,
    val originalMinor: Long,
    val originalCurrency: String,
    val rate: BigDecimal,
    val rateInForceFrom: LocalDate,
    val convertedMinor: Long,
    val valueDate: LocalDate,
    val lawVersion: String,
    val engineVersion: String,
)

interface BgnOriginRepository : ListCrudRepository<BgnOriginRow, UUID>

/** One leg of a lev journal: a signed amount in stotinki — a debit above zero, a credit below. */
data class BgnLeg(val account: String, val unitId: UUID?, val originalMinor: Long)

/** A lev journal that does not sum to zero — in leva, or in euro once each leg is converted (ADR-006). */
class BgnJournalUnbalanced(message: String) : IllegalArgumentException(message)

/** A posting converted from leva and its origin, stored together. */
data class BgnPosting(val posting: PostingRow, val origin: BgnOriginRow)

/** What a statement shows of a lev record (Rule: PM-FEE-016): both amounts, and the rate as text — never a float. */
data class BgnOriginLine(
    val valueDate: String,
    val account: String,
    val originalMinor: Long,
    val originalCurrency: String,
    val rate: String,
    val convertedMinor: Long,
) {
    companion object {
        fun of(posting: PostingRow, origin: BgnOriginRow) = BgnOriginLine(
            origin.valueDate.toString(), posting.account, origin.originalMinor, origin.originalCurrency,
            origin.rate.toPlainString(), origin.convertedMinor,
        )
    }
}

object HistoricBgn {
    const val BGN = "BGN"

    /**
     * Rule: PM-FEE-016 — a journal recorded in leva, dated before the euro, as euro postings each keeping its origin.
     * Every leg converts on its own through [bgnToEur]; the journal must balance in leva and again in euro. Rounding
     * leg by leg can leave a cent over: such a journal is refused, never balanced by a cent put somewhere no rule names.
     */
    // Rule: PM-FEE-016
    fun journal(entranceId: UUID, journalId: UUID, valueDate: LocalDate, legs: List<BgnLeg>, by: PostingActor): List<BgnPosting> {
        require(legs.isNotEmpty()) { "a journal has legs (ADR-006)" }
        if (legs.sumOf { it.originalMinor } != 0L) throw BgnJournalUnbalanced("the journal does not balance in leva (ADR-006)")
        val converted: List<Pair<BgnLeg, BgnConversion>> = legs.map { it to bgnToEur(it.originalMinor, valueDate.toString()) }
        val cents = converted.sumOf { it.second.convertedMinor }
        if (cents != 0L) {
            throw BgnJournalUnbalanced("converted leg by leg the journal is $cents cents off zero; split its legs so each converts whole (PM-FEE-016)")
        }
        return converted.map { (leg, c) ->
            val posting = PostingRow(
                id = UUID.randomUUID(), entranceId = entranceId, journalId = journalId, account = leg.account,
                unitId = leg.unitId, amountMinor = c.convertedMinor, currency = "EUR", valueDate = valueDate,
            ).by(by)
            BgnPosting(
                posting,
                BgnOriginRow(
                    posting.id, entranceId, c.originalMinor, BGN, BigDecimal(c.rate.value), LocalDate.parse(c.changeover),
                    c.convertedMinor, valueDate, CATALOGUE_VERSION, ENGINE_VERSION,
                ),
            )
        }
    }
}

/** Records lev journals (Rule: PM-FEE-016): the postings in euro, each with its origin, in one transaction. */
@Service
class HistoricBgnService(private val aggregates: JdbcAggregateTemplate) {
    // Rule: PM-FEE-016
    @Transactional
    fun post(entranceId: UUID, valueDate: LocalDate, legs: List<BgnLeg>, by: PostingActor): List<BgnPosting> {
        val journal = HistoricBgn.journal(entranceId, UUID.randomUUID(), valueDate, legs, by)
        journal.forEach { aggregates.insert(it.posting) }
        journal.forEach { aggregates.insert(it.origin) }
        return journal
    }
}
