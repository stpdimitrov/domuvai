package zues.app.money

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.Optional
import java.util.UUID

/** A handover to state the fund for (Rule: PM-FUND-010): who hands over to whom, on which day, and the bank's own balance. */
data class IssueHandover(
    val handoverOn: LocalDate,
    val from: LocalDate?,
    val outgoingPartyId: UUID,
    val incomingPartyId: UUID,
    val bankBalanceMinor: Long,
    val recordedBy: UUID? = null,
)

/** A signed-off disbursement still unpaid at the handover: the incoming side inherits it (Rule: PM-FUND-010). */
data class InheritedDisbursement(
    val disbursementId: UUID,
    val amountMinor: Long,
    val purpose: String,
    val decisionId: String?,
    val emergencyJustification: String?,
    val passportMeasure: String?,
    val committedOn: LocalDate,
)

/**
 * The fund's reconciled balance statement at a handover (Rule: PM-FUND-010) — all it says, so all its hash covers.
 * [closingMinor] is [openingMinor] + [receivedMinor] − [paidOutMinor] by construction. [differenceMinor] is the
 * bank's balance less [closingMinor] — positive when the bank shows more — and the statement is [reconciled]
 * only when it is zero. The two parties are null only on an owner's redacted copy, which is never hashed (#253).
 */
data class HandoverStatement(
    val entranceId: UUID,
    val fundAccountId: UUID,
    val iban: String,
    val holderName: String,
    val from: LocalDate?,
    val handoverOn: LocalDate,
    val outgoingPartyId: UUID?,
    val incomingPartyId: UUID?,
    val openingMinor: Long,
    val receivedMinor: Long,
    val paidOutMinor: Long,
    val closingMinor: Long,
    val bankBalanceMinor: Long,
    val differenceMinor: Long,
    val reconciled: Boolean,
    val committedMinor: Long,
    val availableMinor: Long,
    val inherited: List<InheritedDisbursement>,
    val issuedOn: LocalDate,
    val issuedAt: Instant,
) {
    /**
     * The canonical basis — keys sorted, dates, times and ids as text — so its hash is byte-stable (ADR-006).
     * The holder's name is personal data (PM-SEC-010): a stored basis carries [holderSealed], the name sealed, under
     * `holderNameSealed` and no plaintext name — and an inherited disbursement's emergency justification likewise, under
     * `emergencyJustificationSealed`, from [justificationsSealed]. None only for a statement issued before the value was
     * sealed, whose basis keeps the text it was hashed with.
     */
    // Rule: PM-SEC-010
    fun basisJson(holderSealed: String?, justificationsSealed: Map<UUID, String> = emptyMap()): String = BasisJson.canonical(
        sortedMapOf(
            "entranceId" to entranceId.toString(), "fundAccountId" to fundAccountId.toString(), "iban" to iban,
            holderSealed?.let { "holderNameSealed" to it } ?: ("holderName" to holderName), "from" to from?.toString(), "handoverOn" to handoverOn.toString(),
            "outgoingPartyId" to outgoingPartyId?.toString(), "incomingPartyId" to incomingPartyId?.toString(),
            "openingMinor" to openingMinor, "receivedMinor" to receivedMinor, "paidOutMinor" to paidOutMinor,
            "closingMinor" to closingMinor, "bankBalanceMinor" to bankBalanceMinor, "differenceMinor" to differenceMinor,
            "reconciled" to reconciled, "committedMinor" to committedMinor, "availableMinor" to availableMinor,
            "inherited" to inherited.map {
                sortedMapOf(
                    "disbursementId" to it.disbursementId.toString(), "amountMinor" to it.amountMinor, "purpose" to it.purpose,
                    "decisionId" to it.decisionId,
                    justificationsSealed[it.disbursementId]?.let { sealed -> "emergencyJustificationSealed" to sealed }
                        ?: ("emergencyJustification" to it.emergencyJustification),
                    "passportMeasure" to it.passportMeasure, "committedOn" to it.committedOn.toString(),
                )
            },
            "issuedOn" to issuedOn.toString(), "issuedAt" to issuedAt.toString(),
        ),
    )

    companion object {
        /**
         * The statement from the fund's bank-account postings and its disbursements as recorded when it is issued, up to
         * and including the handover day (Rule: PM-FUND-010): the balance before the period (zero without a start),
         * what was paid out within it — the disbursements' payout journals — and what was received, net, and the
         * closing balance beside the bank's. A disbursement signed off by the handover day, and neither paid out nor
         * cancelled by then, is inherited.
         */
        fun of(
            fund: FundAccountRow, bank: List<PostingRow>, disbursements: List<FundDisbursementRow>, command: IssueHandover, issuedAt: Instant,
        ): HandoverStatement {
            val on = command.handoverOn
            val (before, within) = bank.filter { !it.valueDate.isAfter(on) }
                .partition { command.from != null && it.valueDate.isBefore(command.from) }
            val payouts = disbursements.map { it.id }.toSet()                          // a payout's journal is its disbursement's id
            val opening = before.sumOf { it.amountMinor }
            val paidOut = -within.filter { it.journalId in payouts }.sumOf { it.amountMinor }
            val received = within.filter { it.journalId !in payouts }.sumOf { it.amountMinor }
            val closing = opening + received - paidOut
            val inherited = disbursements
                .filter { !it.committedOn.isAfter(on) && it.paidOn?.isAfter(on) != false && it.cancelledOn?.isAfter(on) != false }
                .sortedWith(compareBy({ it.committedOn }, { it.id }))
                .map { InheritedDisbursement(it.id, it.amountMinor, it.purpose, it.decisionId, it.emergencyJustification, it.passportMeasure, it.committedOn) }
            val committed = inherited.sumOf { it.amountMinor }
            return HandoverStatement(
                fund.entranceId, fund.id, fund.iban, fund.holderName, command.from, on, command.outgoingPartyId, command.incomingPartyId,
                opening, received, paidOut, closing, command.bankBalanceMinor, command.bankBalanceMinor - closing,
                command.bankBalanceMinor == closing, committed, closing - committed, inherited,
                LocalDate.parse(toSofiaDate(issuedAt)), issuedAt,                          // a Sofia calendar day (PM-SYS-004)
            )
        }
    }
}

/**
 * A statement as it was issued (Rule: PM-FUND-010), with [basis] — the exact canonical text its [basisHash] covers
 * (the holder's name in it sealed, PM-SEC-010; [statement] carries it opened),
 * which both parties will sign (the signing itself is the evidence lane's) — so anyone can check the one against the other.
 * [recordedBy] is who issued it, the sign-in's party: outside the basis, which is what the two sides sign, and null for a
 * statement issued before it was kept or with sign-in off.
 */
data class HandoverStatementView(
    val id: UUID,
    val statement: HandoverStatement,
    val basis: String?,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val recordedBy: UUID? = null,
) {
    /** Rule: PM-SEC-002 — the statement as an owner reads it: every figure, nobody it names. The basis names the two parties, so it goes too; its hash stays (#253). */
    fun withoutParties() = copy(statement = statement.copy(outgoingPartyId = null, incomingPartyId = null), basis = null, recordedBy = null)
}

/** A stored handover statement (Rule: PM-FUND-010). Insert-only: the table ignores updates and deletes. */
@Table("fund_handover_statement")
data class FundHandoverRow(
    @Id val id: UUID,
    val entranceId: UUID,
    val fundAccountId: UUID,
    val periodFrom: LocalDate?,
    val handoverOn: LocalDate,
    val outgoingParty: UUID,
    val incomingParty: UUID,
    val openingMinor: Long,
    val receivedMinor: Long,
    val paidOutMinor: Long,
    val closingMinor: Long,
    val bankMinor: Long,
    val committedMinor: Long,
    val currency: String,
    val basis: JsonbValue,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val issuedOn: LocalDate,
    val issuedAt: Instant,
    val recordedBy: UUID? = null,
)

/** Reads only: a statement is written once, through the aggregate template, and never saved over or deleted. */
interface FundHandoverRepository : Repository<FundHandoverRow, UUID> {
    fun findById(id: UUID): Optional<FundHandoverRow>
    fun findByEntranceIdOrderByIssuedAtDesc(entranceId: UUID): List<FundHandoverRow>
}

/** A stored statement whose basis no longer matches the hash it was issued with. */
class StatementTampered(message: String) : IllegalStateException(message)

/**
 * The fund's handover statements (Rule: PM-FUND-010). The fund account and its ledger stay with the entrance
 * (ADR-005) whoever manages it; re-titling the account to the incoming holder, who then signs, is not done here.
 * On a handover the fund's statement is issued and stored as issued; a correction is a new statement, never an edit.
 */
@Service
class FundHandoverService(
    private val aggregates: JdbcAggregateTemplate,
    private val accounts: FundAccountRepository,
    private val disbursements: FundDisbursementRepository,
    private val postings: PostingRepository,
    private val statements: FundHandoverRepository,
    private val keys: FundRequestKeys,
    private val json: ObjectMapper,
    private val clock: Clock,
    private val cipher: FieldCipher,
) {
    /**
     * Rule: PM-FUND-010 — one snapshot, so a payout cannot fall between the ledger and the disbursements it reads.
     * A repeat with the same key and request returns the statement as first issued, and stores no second one (DEVBRIEF §8).
     */
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    fun issue(entranceId: UUID, idempotencyKey: String, command: IssueHandover): HandoverStatementView {
        keys.prior(entranceId, idempotencyKey, FundOperation.HANDOVER, command.asRequest())?.let { return asIssued(statements.findById(it).orElseThrow()) }
        val issuedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)                  // as the database keeps it
        val today = LocalDate.parse(toSofiaDate(issuedAt))                             // a Sofia calendar day (PM-SYS-004)
        require(!command.handoverOn.isAfter(today)) { "a handover statement cannot be dated after today ($today)" }
        require(command.from?.isAfter(command.handoverOn) != true) { "the period starts on or before the handover date" }
        require(command.outgoingPartyId != command.incomingPartyId) { "the outgoing and incoming sides are two different parties (PM-FUND-010)" }
        val fund = accounts.findByEntranceId(entranceId).firstOrNull { it.purpose == FundPurpose.REPAIR_RENEWAL.name }
            ?: throw NoSuchElementException("entrance $entranceId has no repair and renewal fund account (PM-FUND-001)")
        val bank = postings.findByEntranceIdAndAccount(entranceId, Ledger.receivedAccount(ReceivedInto.REPAIR_RENEWAL))
        val statement = HandoverStatement.of(fund, bank, disbursements.findByEntranceId(entranceId), command, issuedAt)
        // Rule: PM-SEC-010 — the name goes into the append-only, hashed basis only sealed under the entrance's key
        val basis = statement.basisJson(
            Base64.getEncoder().encodeToString(cipher.seal(entranceId, HOLDER_NAME, statement.holderName)),
            statement.inherited.mapNotNull { d ->
                d.emergencyJustification?.let { d.disbursementId to Base64.getEncoder().encodeToString(cipher.seal(entranceId, EMERGENCY_JUSTIFICATION, it)) }
            }.toMap(),
        )
        val row = aggregates.insert(
            FundHandoverRow(
                UUID.randomUUID(), entranceId, fund.id, command.from, command.handoverOn, command.outgoingPartyId, command.incomingPartyId,
                statement.openingMinor, statement.receivedMinor, statement.paidOutMinor, statement.closingMinor,
                statement.bankBalanceMinor, statement.committedMinor, "EUR",
                JsonbValue(basis), BasisJson.hash(basis), CATALOGUE_VERSION, ENGINE_VERSION, statement.issuedOn, issuedAt, command.recordedBy,
            ),
        )
        keys.keep(entranceId, idempotencyKey, FundOperation.HANDOVER, command.asRequest(), row.id)
        return HandoverStatementView(row.id, statement, basis, row.basisHash, row.lawVersion, row.engineVersion, row.recordedBy)
    }

    /** Rule: PM-FUND-010 — a statement read back as it was issued: from its stored basis, checked against its hash, never recomputed. */
    @Transactional(readOnly = true)
    fun find(entranceId: UUID, statementId: UUID): HandoverStatementView =
        statements.findById(statementId).orElse(null)?.takeIf { it.entranceId == entranceId }?.let(::asIssued)
            ?: throw NoSuchElementException("entrance $entranceId has no handover statement $statementId")

    /** Rule: PM-FUND-010 — every statement issued for the entrance, newest first: a correction never hides the one it corrects. */
    @Transactional(readOnly = true)
    fun list(entranceId: UUID): List<HandoverStatementView> =
        statements.findByEntranceIdOrderByIssuedAtDesc(entranceId).map(::asIssued)

    /** What the request asked, field by field, for its Idempotency-Key's hash (DEVBRIEF §8). */
    private fun IssueHandover.asRequest() = mapOf(
        "handoverOn" to handoverOn.toString(), "from" to from?.toString(), "outgoingPartyId" to outgoingPartyId.toString(),
        "incomingPartyId" to incomingPartyId.toString(), "bankBalanceMinor" to bankBalanceMinor, "recordedBy" to recordedBy?.toString(),
    )

    /** The stored basis with the holder's name and the inherited justifications opened for the read; the hash is checked over what is stored (PM-SEC-010). */
    // Rule: PM-SEC-010
    private fun asIssued(row: FundHandoverRow): HandoverStatementView {
        fun unreadable(e: Throwable) = StatementTampered("handover statement ${row.id} cannot be read back as issued: ${e.message}")
        val stored = runCatching { json.readTree(row.basis.json) as ObjectNode }.getOrElse { throw unreadable(it) }
        val sealed = stored.remove("holderNameSealed")?.asText()
        // a basis carries one of the two: a plaintext name added beside the sealed one would else be dropped unnoticed
        if (sealed != null && stored.has("holderName")) throw StatementTampered("handover statement ${row.id} carries the holder's name twice")
        // outside runCatching: a key that will not open says so itself, it is not a changed statement
        fun open(field: PersonalField, value: String) =
            cipher.open(row.entranceId, field, runCatching { Base64.getDecoder().decode(value) }.getOrElse { throw unreadable(it) })
        if (sealed != null) stored.put("holderName", open(HOLDER_NAME, sealed))
        val justifications = mutableMapOf<UUID, String>()
        stored.path("inherited").filterIsInstance<ObjectNode>().forEach { inherited ->
            val value = inherited.remove("emergencyJustificationSealed")?.asText() ?: return@forEach
            if (inherited.has("emergencyJustification")) throw StatementTampered("handover statement ${row.id} carries a justification twice")
            justifications[runCatching { UUID.fromString(inherited.path("disbursementId").asText()) }.getOrElse { throw unreadable(it) }] = value
            inherited.put("emergencyJustification", open(EMERGENCY_JUSTIFICATION, value))
        }
        val statement = runCatching { json.treeToValue(stored, HandoverStatement::class.java) }.getOrElse { throw unreadable(it) }
        val basis = statement.basisJson(sealed, justifications)
        if (BasisJson.hash(basis) != row.basisHash) {
            throw StatementTampered("handover statement ${row.id} no longer matches the hash it was issued with")
        }
        return HandoverStatementView(row.id, statement, basis, row.basisHash, row.lawVersion, row.engineVersion, row.recordedBy)
    }
}

/** A handover statement that names a party as handing over: its id, the handover day, and the day it was recorded. */
data class HandedOver(val statementId: UUID, val handoverOn: LocalDate, val recordedOn: LocalDate)

/**
 * Whether a party has handed the fund over (Rule: PM-GOV-018) — money's published answer, so that compliance asks it
 * instead of reading the statements' table: the first statement recorded for the entrance that names [outgoingPartyId]
 * as the outgoing side, with a handover day on or after [from] — the first day of the office it hands over, so that a
 * handover from an earlier term does not answer for a later one. Null when there is none.
 */
@Service
class FundHandovers(private val statements: FundHandoverRepository) {

    // Rule: PM-GOV-018
    @Transactional(readOnly = true)
    fun firstBy(entranceId: UUID, outgoingPartyId: UUID, from: LocalDate): HandedOver? =
        statements.findByEntranceIdOrderByIssuedAtDesc(entranceId)
            .filter { it.outgoingParty == outgoingPartyId && !it.handoverOn.isBefore(from) }
            .minByOrNull { it.issuedAt }
            ?.let { HandedOver(it.id, it.handoverOn, it.issuedOn) }
}
