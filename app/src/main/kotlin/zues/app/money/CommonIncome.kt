package zues.app.money

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.assembly.GaDecisions
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/** What the common parts earned from (Rule: PM-FEE-020). */
enum class CommonIncomeKind { LETTING, ADVERTISING }

/**
 * An income from letting or advertising on common parts (Rule: PM-FEE-020) — the entrance's, never a firm's; it cites
 * its source contract, the GA decision that let the part, or both. Its id is its journal's. Never rewritten.
 */
@Table("common_income")
data class CommonIncomeRow(
    @Id val id: UUID,
    val entranceId: UUID,
    val kind: String,
    val amountMinor: Long,
    val currency: String,
    val valueDate: LocalDate,
    val receivedInto: String,
    val contractRef: String?,
    val decisionId: String?,
    val basis: JsonbValue,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val idempotencyKey: String,
    val recordedBy: UUID?,
)

/** A use of the common parts' income (Rule: PM-FEE-020), citing the passed GA decision that decided it. Its id is its journal's. */
@Table("common_income_use")
data class CommonIncomeUseRow(
    @Id val id: UUID,
    val entranceId: UUID,
    val amountMinor: Long,
    val currency: String,
    val valueDate: LocalDate,
    val paidFrom: String,
    val decisionId: String,
    val purpose: String,
    val basis: JsonbValue,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val idempotencyKey: String,
    val recordedBy: UUID?,
)

interface CommonIncomeRepository : ListCrudRepository<CommonIncomeRow, UUID> {
    fun findByEntranceId(entranceId: UUID): List<CommonIncomeRow>
    fun findByEntranceIdAndIdempotencyKey(entranceId: UUID, idempotencyKey: String): CommonIncomeRow?
}

interface CommonIncomeUseRepository : ListCrudRepository<CommonIncomeUseRow, UUID> {
    fun findByEntranceId(entranceId: UUID): List<CommonIncomeUseRow>
    fun findByEntranceIdAndIdempotencyKey(entranceId: UUID, idempotencyKey: String): CommonIncomeUseRow?
}

/** An income to record: its kind, amount, day, the account it landed in, and its source — a contract, a GA decision, or both. */
data class RecordCommonIncome(
    val kind: String,
    val amountMinor: Long,
    val valueDate: String,
    val receivedInto: String,
    val contractRef: String? = null,
    val decisionId: String? = null,
)

/** A use to record: how much, on which day, from which account, the passed GA decision that decided it, and its purpose. */
data class RecordCommonIncomeUse(val amountMinor: Long, val valueDate: String, val paidFrom: String, val decisionId: String, val purpose: String)

/** A recorded income or use, and what of the common parts' income stands unspent after it (EUR cents). */
data class CommonIncomeView(val id: UUID, val entranceId: UUID, val amountMinor: Long, val valueDate: String, val basisHash: String, val unspentMinor: Long)

enum class CommonIncomeEntryType { INCOME, USE }

/**
 * A recorded income or use as listed (Rule: PM-FEE-020), its basis as stored. [account] is where an income landed or a
 * use was paid from. An income has its [kind] and cites [contractRef], [decisionId] or both; a use cites its
 * [decisionId] and [purpose]. Who recorded it is not listed.
 */
data class CommonIncomeEntry(
    val id: UUID,
    val type: CommonIncomeEntryType,
    val amountMinor: Long,
    val currency: String,
    val valueDate: String,
    val account: String,
    val kind: String?,
    val contractRef: String?,
    val decisionId: String?,
    val purpose: String?,
    val basis: String,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
)

/** An entrance's common parts' income and its uses, newest day first (Rule: PM-FEE-020). */
data class CommonIncomeList(val entranceId: UUID, val entries: List<CommonIncomeEntry>)

/** A use past what the common parts earned by its day and is not yet spent — a 409. */
class CommonIncomeExceeded(message: String) : RuntimeException(message)

/**
 * Rule: PM-FEE-020 — revenue from advertising or letting of common parts is credited to the condominium, and its use
 * follows a GA decision. An income is posted into the entrance's own ledger only; a use is recorded only against a
 * passed decision of the entrance, and never spends more than the common parts earned by its day less what earlier
 * uses spent. Both sit under the entrance's lock, so two uses cannot both spend the same income.
 */
@Service
class CommonIncomeService(
    private val incomes: CommonIncomeRepository,
    private val uses: CommonIncomeUseRepository,
    private val postings: PostingRepository,
    private val decisions: GaDecisions,
    private val aggregates: JdbcAggregateTemplate,
    private val jdbc: JdbcTemplate,
    private val clock: Clock,
) {
    // Rule: PM-FEE-020
    @Transactional
    fun record(entranceId: UUID, idempotencyKey: String, request: RecordCommonIncome, recordedBy: UUID?, by: PostingActor): CommonIncomeView {
        require(idempotencyKey.isNotBlank()) { "an Idempotency-Key is required" }
        lock(entranceId)
        incomes.findByEntranceIdAndIdempotencyKey(entranceId, idempotencyKey)?.let { prior ->
            val same = prior.kind == request.kind && prior.amountMinor == request.amountMinor && prior.valueDate.toString() == request.valueDate &&
                prior.receivedInto == request.receivedInto && prior.contractRef == request.contractRef?.takeIf { it.isNotBlank() } &&
                prior.decisionId == request.decisionId?.takeIf { it.isNotBlank() }
            if (!same) throw IdempotencyKeyReused("Idempotency-Key $idempotencyKey was used for a different income")
            return CommonIncomeView(prior.id, entranceId, prior.amountMinor, prior.valueDate.toString(), prior.basisHash, unspent(entranceId, null))
        }
        val kind = enumOf<CommonIncomeKind>(request.kind, "kind")
        val into = enumOf<ReceivedInto>(request.receivedInto, "receivedInto")
        require(request.amountMinor > 0) { "an income must be a positive amount" }
        val valueDate = dated(request.valueDate)
        val contract = request.contractRef?.takeIf { it.isNotBlank() }
        val decision = request.decisionId?.takeIf { it.isNotBlank() }
        require(contract != null || decision != null) {
            "an income from common parts cites its source: the letting or advertising contract, or the GA decision (PM-FEE-020)"
        }
        decision?.let { require(decisions.passed(entranceId, it)) { "no passed GA decision of this entrance is $it (PM-FEE-020)" } }
        val basis = BasisJson.canonical(
            sortedMapOf(
                "rule" to "PM-FEE-020", "kind" to kind.name, "amountMinor" to request.amountMinor, "valueDate" to valueDate.toString(),
                "receivedInto" to into.name, "contractRef" to contract, "decisionId" to decision,
            ),
        )
        val row = CommonIncomeRow(
            UUID.randomUUID(), entranceId, kind.name, request.amountMinor, "EUR", valueDate, into.name, contract, decision,
            JsonbValue(basis), BasisJson.hash(basis), CATALOGUE_VERSION, ENGINE_VERSION, idempotencyKey, recordedBy,
        )
        aggregates.insert(row)
        Ledger.forCommonIncome(row, by).forEach { aggregates.insert(it) }                       // Rule: PM-PMC-013
        return CommonIncomeView(row.id, entranceId, row.amountMinor, valueDate.toString(), row.basisHash, unspent(entranceId, null))
    }

    // Rule: PM-FEE-020
    @Transactional
    fun use(entranceId: UUID, idempotencyKey: String, request: RecordCommonIncomeUse, recordedBy: UUID?, by: PostingActor): CommonIncomeView {
        require(idempotencyKey.isNotBlank()) { "an Idempotency-Key is required" }
        lock(entranceId)
        uses.findByEntranceIdAndIdempotencyKey(entranceId, idempotencyKey)?.let { prior ->
            val same = prior.amountMinor == request.amountMinor && prior.valueDate.toString() == request.valueDate &&
                prior.paidFrom == request.paidFrom && prior.decisionId == request.decisionId && prior.purpose == request.purpose
            if (!same) throw IdempotencyKeyReused("Idempotency-Key $idempotencyKey was used for a different use")
            return CommonIncomeView(prior.id, entranceId, prior.amountMinor, prior.valueDate.toString(), prior.basisHash, unspent(entranceId, null))
        }
        val from = enumOf<ReceivedInto>(request.paidFrom, "paidFrom")
        require(request.amountMinor > 0) { "a use must be a positive amount" }
        require(request.purpose.isNotBlank()) { "a use of the common parts' income states its purpose" }
        val valueDate = dated(request.valueDate)
        require(request.decisionId.isNotBlank() && decisions.passed(entranceId, request.decisionId)) {
            "no passed GA decision of this entrance is '${request.decisionId}': the common parts' income is used only as a GA decision decides (PM-FEE-020)"
        }
        val unspent = unspent(entranceId, valueDate)
        if (request.amountMinor > unspent) {
            throw CommonIncomeExceeded("the common parts' income unspent on $valueDate is $unspent; a use of ${request.amountMinor} exceeds it (PM-FEE-020)")
        }
        val basis = BasisJson.canonical(
            sortedMapOf(
                "rule" to "PM-FEE-020", "decisionId" to request.decisionId, "purpose" to request.purpose, "amountMinor" to request.amountMinor,
                "valueDate" to valueDate.toString(), "paidFrom" to from.name, "unspentMinor" to unspent,
            ),
        )
        val row = CommonIncomeUseRow(
            UUID.randomUUID(), entranceId, request.amountMinor, "EUR", valueDate, from.name, request.decisionId, request.purpose,
            JsonbValue(basis), BasisJson.hash(basis), CATALOGUE_VERSION, ENGINE_VERSION, idempotencyKey, recordedBy,
        )
        aggregates.insert(row)
        Ledger.forCommonIncomeUse(row, by).forEach { aggregates.insert(it) }                    // Rule: PM-PMC-013
        return CommonIncomeView(row.id, entranceId, row.amountMinor, valueDate.toString(), row.basisHash, unspent - request.amountMinor)
    }

    /** Rule: PM-FEE-020 — the entrance's recorded incomes and uses, as stored; nothing is recomputed. */
    @Transactional(readOnly = true)
    fun list(entranceId: UUID): CommonIncomeList {
        val earned = incomes.findByEntranceId(entranceId).map {
            CommonIncomeEntry(
                it.id, CommonIncomeEntryType.INCOME, it.amountMinor, it.currency, it.valueDate.toString(), it.receivedInto,
                it.kind, it.contractRef, it.decisionId, null, it.basis.json, it.basisHash, it.lawVersion, it.engineVersion,
            )
        }
        val spent = uses.findByEntranceId(entranceId).map {
            CommonIncomeEntry(
                it.id, CommonIncomeEntryType.USE, it.amountMinor, it.currency, it.valueDate.toString(), it.paidFrom,
                null, null, it.decisionId, it.purpose, it.basis.json, it.basisHash, it.lawVersion, it.engineVersion,
            )
        }
        // ISO dates sort as text; the id only keeps a day's entries in one order between reads
        return CommonIncomeList(entranceId, (earned + spent).sortedWith(compareByDescending<CommonIncomeEntry> { it.valueDate }.thenBy { it.id.toString() }))
    }

    /**
     * The common parts' income credited by [on] (every day where null), less every use already recorded, whatever its
     * day — the strict reading: income that arrives later does not fund a use dated before it.
     */
    private fun unspent(entranceId: UUID, on: LocalDate?): Long {
        val earned = postings.findByEntranceIdAndAccount(entranceId, Ledger.incomeAccount(Ledger.COMMON_PARTS))
            .filter { on == null || !it.valueDate.isAfter(on) }.sumOf { -it.amountMinor }
        val spent = postings.findByEntranceIdAndAccount(entranceId, Ledger.expenseAccount(Ledger.COMMON_PARTS)).sumOf { it.amountMinor }
        return earned - spent
    }

    private fun lock(entranceId: UUID) {
        jdbc.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?, 0))", Int::class.java, "common-income:$entranceId")
    }

    private fun dated(text: String): LocalDate {
        val date = LocalDate.parse(text)
        val today = LocalDate.parse(toSofiaDate(clock.instant()))                               // Rule: PM-SYS-004
        require(!date.isAfter(today)) { "a posting cannot be dated after today ($today)" }
        return date
    }

    private inline fun <reified E : Enum<E>> enumOf(value: String, field: String): E =
        enumValues<E>().firstOrNull { it.name == value } ?: throw IllegalArgumentException("$field is one of ${enumValues<E>().joinToString()}, not '$value'")
}
