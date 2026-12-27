package zues.app.money

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.repository.query.Query
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import zues.app.policy.Login
import zues.charges.ChargeRun
import zues.law.CostStream
import java.time.LocalDate
import java.util.UUID

/**
 * A double-entry posting (ADR-006): a signed amount against an account, in a journal that
 * must sum to zero. Immutable — a posted line is never rewritten (a `DO INSTEAD NOTHING`
 * rule on the table). `posted_at` is left to the database default. A receivable credit from a
 * payment names the debt it settled in `settlesValueDate`; every other leg leaves it null. Every posting names who made
 * it (Rule: PM-PMC-013) — null only on postings stored before that rule was built; the database refuses a new one without.
 */
@Table("posting")
data class PostingRow(
    @Id val id: UUID,
    val entranceId: UUID,
    val journalId: UUID,
    val account: String,
    val unitId: UUID?,
    val amountMinor: Long,
    val currency: String,
    val valueDate: LocalDate,
    val settlesValueDate: LocalDate? = null,
    val actingUserIssuer: String? = null,
    val actingUserId: String? = null,
) {
    fun by(actor: PostingActor) = copy(actingUserIssuer = actor.issuer, actingUserId = actor.subject)
}

/**
 * Rule: PM-PMC-013 — who made a posting: the named individual's sign-in (its issuer and subject, the identity the audit
 * trail records), never the firm. [SYSTEM] is the platform's own fixed actor, for a posting no person asked for.
 */
data class PostingActor(val issuer: String, val subject: String) {
    init {
        require(issuer.isNotBlank() && subject.isNotBlank()) { "a posting names who made it (PM-PMC-013)" }
    }

    companion object {
        /** Nobody signed in — sign-in switched off, or a job the platform runs. Named, never null. */
        val SYSTEM = PostingActor("zues", "system")

        fun of(login: Login) = PostingActor(login.issuer, login.subject)
    }
}

interface PostingRepository : ListCrudRepository<PostingRow, UUID> {
    fun findByJournalId(journalId: UUID): List<PostingRow>
    fun findByUnitIdAndAccount(unitId: UUID, account: String): List<PostingRow>

    /** The unit's postings to [account] that are, or settle, a debt dated from [since] on (Rule: PM-SEC-002). */
    @Query("SELECT * FROM posting WHERE unit_id = :unitId AND account = :account AND COALESCE(settles_value_date, value_date) >= :since")
    fun findSettlingFrom(unitId: UUID, account: String, since: LocalDate): List<PostingRow>

    /** The journals with a posting to the unit's [account] that is, or settles, a debt dated before [since] (Rule: PM-SEC-002). */
    @Query("SELECT DISTINCT journal_id FROM posting WHERE unit_id = :unitId AND account = :account AND COALESCE(settles_value_date, value_date) < :since")
    fun journalsSettlingBefore(unitId: UUID, account: String, since: LocalDate): List<UUID>
    fun findByEntranceIdAndAccount(entranceId: UUID, account: String): List<PostingRow>

    /** The entrance's postings dated from [from] to [to], both included. */
    fun findByEntranceIdAndValueDateBetween(entranceId: UUID, from: LocalDate, to: LocalDate): List<PostingRow>

    /** The entrance's postings dated up to [to], included. */
    fun findByEntranceIdAndValueDateLessThanEqual(entranceId: UUID, to: LocalDate): List<PostingRow>
}

/**
 * Turns a computed run into the postings that record it. Pure — no clock, no I/O — so the
 * double-entry can be proved without a database. Each unit's charge is a debit to its
 * receivable; the income is credited to the condominium's ledger, split by cost stream and
 * carrying no unit (Rule: PM-FEE-020). Debits and credits are equal, so the journal balances
 * to zero (ADR-006), which the database enforces again with a deferred trigger.
 */
object Ledger {
    const val RECEIVABLE = "RECEIVABLE"
    const val ADVANCE = "ADVANCE"

    /** What the general assembly remitted of a unit's debt (Rule: PM-DEBT-010) — the debit beside a remission's receivable credits. */
    const val REMITTED = "REMITTED"
    fun incomeAccount(stream: String) = "INCOME:$stream"
    fun expenseAccount(stream: String) = "EXPENSE:$stream"

    /** The kinds whose expenses money posts: only the fund's, by [forPayout]. Management and maintenance expenses are not recorded yet. */
    val EXPENSES_POSTED = setOf(CostStream.REPAIR_FUND.name, COMMON_PARTS)

    /** Rule: PM-FEE-020 — the condominium's income from letting or advertising on common parts, and what its GA decisions spent of it. */
    const val COMMON_PARTS = "COMMON_PARTS"

    /** The account a payment landed in: one of the entrance's bank accounts, or the cash box. */
    fun receivedAccount(into: ReceivedInto) = if (into == ReceivedInto.CASH) "CASH" else "BANK:${into.name}"

    /** The debt a receivable posting belongs to: a charge's own date, or the one a credit settled. */
    fun debtDate(posting: PostingRow): LocalDate = posting.settlesValueDate ?: posting.valueDate

    /**
     * A unit's debts still open for a payment made [on] that date (Rule: PM-DEBT-008): each charge
     * raised by then, less every credit already recorded against it. Each payment credit names the debt it settled, so
     * this is exact whichever rule allocated it — no replay needed. A debt raised after [on] did not
     * exist when the money arrived, so a payment never reaches it.
     */
    fun openDebts(receivables: List<PostingRow>, on: LocalDate): List<PaymentAllocation.OutstandingDebt> =
        receivables.filter { it.amountMinor < 0 || !it.valueDate.isAfter(on) }
            .groupBy(::debtDate)
            .filterKeys { !it.isAfter(on) }
            .map { (date, ps) -> PaymentAllocation.OutstandingDebt(date, ps.sumOf { it.amountMinor }) }
            .filter { it.outstandingMinor > 0 }

    /**
     * Turns an allocated payment into its journal (Rule: PM-DEBT-008). Every leg is dated on the
     * payment's value date — a journal has one date. The money received is debited to the account
     * it landed in; each settled debt gets a RECEIVABLE credit naming that debt, so arrears ageing
     * (PM-DEBT-001) bands it with its debt; an overpayment is credited to the unit's ADVANCE. The
     * journal id is the payment's id, and the legs balance to zero (ADR-006).
     */
    fun forPayment(payment: PaymentRow, allocation: PaymentAllocation.Allocation, by: PostingActor): List<PostingRow> {
        fun leg(account: String, unitId: UUID?, amountMinor: Long, settles: LocalDate? = null) = PostingRow(
            id = UUID.randomUUID(),
            entranceId = payment.entranceId,
            journalId = payment.id,
            account = account,
            unitId = unitId,
            amountMinor = amountMinor,
            currency = "EUR",
            valueDate = payment.valueDate,
            settlesValueDate = settles,
        ).by(by)
        val received = leg(receivedAccount(ReceivedInto.valueOf(payment.receivedInto)), null, payment.amountMinor)
        val settled = allocation.entries.map { leg(RECEIVABLE, payment.unitId, -it.amountMinor, settles = it.debtDate) }
        val advance = allocation.unallocatedMinor.takeIf { it > 0 }
            ?.let { listOf(leg(ADVANCE, payment.unitId, -it)) } ?: emptyList()
        return listOf(received) + settled + advance
    }

    /**
     * Turns a disbursement's payout into its journal (Rule: PM-FUND-009): the fund's bank account is
     * credited and the fund's spending debited, both on the bank's value date. The journal id is the
     * disbursement's own, so its payout is found by it; the legs balance to zero (ADR-006).
     */
    fun forPayout(disbursement: FundDisbursementRow, paidOn: LocalDate, by: PostingActor): List<PostingRow> =
        listOf(
            receivedAccount(ReceivedInto.REPAIR_RENEWAL) to -disbursement.amountMinor,
            expenseAccount(CostStream.REPAIR_FUND.name) to disbursement.amountMinor,
        ).map { (account, amountMinor) ->
            PostingRow(UUID.randomUUID(), disbursement.entranceId, disbursement.id, account, null, amountMinor, disbursement.currency, paidOn).by(by)
        }

    fun forRun(run: ChargeRun, entranceId: UUID, journalId: UUID, valueDate: LocalDate, by: PostingActor): List<PostingRow> {
        val debits = run.charges.flatMap { charge ->
            charge.lines.map { line ->
                PostingRow(
                    id = UUID.randomUUID(),
                    entranceId = entranceId,
                    journalId = journalId,
                    account = RECEIVABLE,
                    unitId = UUID.fromString(charge.unitId),
                    amountMinor = line.amount.amountMinor,
                    currency = "EUR",
                    valueDate = valueDate,
                ).by(by)
            }
        }
        val credits = run.charges.flatMap { it.lines }
            .groupBy { it.stream.name }
            .map { (stream, lines) ->
                PostingRow(
                    id = UUID.randomUUID(),
                    entranceId = entranceId,
                    journalId = journalId,
                    account = incomeAccount(stream),
                    unitId = null,
                    amountMinor = -lines.sumOf { it.amount.amountMinor },
                    currency = "EUR",
                    valueDate = valueDate,
                ).by(by)
            }
        return debits + credits
    }

    /**
     * Turns a remission into its journal (Rule: PM-DEBT-010): each remitted debt gets a RECEIVABLE credit naming that
     * debt, as a payment's does, so arrears band it with its debt (PM-DEBT-001); the whole is debited to the unit's
     * REMITTED, never to a bank account — no money arrived. Every leg is dated on the remission's value date; the journal
     * id is the remission's, and the legs balance to zero (ADR-006).
     */
    fun forRemission(remission: RemissionRow, allocation: PaymentAllocation.Allocation, by: PostingActor): List<PostingRow> {
        check(allocation.unallocatedMinor == 0L) { "a remission never exceeds the debt it remits" }
        fun leg(account: String, amountMinor: Long, settles: LocalDate? = null) = PostingRow(
            UUID.randomUUID(), remission.entranceId, remission.id, account, remission.unitId, amountMinor, "EUR", remission.valueDate, settles,
        ).by(by)
        return listOf(leg(REMITTED, remission.amountMinor)) + allocation.entries.map { leg(RECEIVABLE, -it.amountMinor, settles = it.debtDate) }
    }

    /**
     * Turns a credit or debit note into its journal (Rule: PM-FEE-015), every leg dated on the note, the journal id the
     * note's, the legs balancing to zero (ADR-006). A debit note raises a new receivable on the unit and credits the
     * line's income stream. A credit note debits that stream back and credits the receivable, naming each debt it
     * settled ([settles]); what found no open debt — already paid — is credited to the unit's ADVANCE.
     */
    fun forNote(note: ChargeNoteRow, component: String, settles: PaymentAllocation.Allocation?, by: PostingActor): List<PostingRow> {
        fun leg(account: String, unitId: UUID?, amountMinor: Long, settlesDate: LocalDate? = null) = PostingRow(
            UUID.randomUUID(), note.entranceId, note.id, account, unitId, amountMinor, "EUR", note.valueDate, settlesDate,
        ).by(by)
        if (note.kind == NoteKind.DEBIT.name) {
            check(settles == null) { "a debit note settles no debt" }
            return listOf(leg(RECEIVABLE, note.unitId, note.amountMinor), leg(incomeAccount(component), null, -note.amountMinor))
        }
        val allocation = checkNotNull(settles) { "a credit note names the debts it settles" }
        val settled = allocation.entries.map { leg(RECEIVABLE, note.unitId, -it.amountMinor, settlesDate = it.debtDate) }
        val advance = allocation.unallocatedMinor.takeIf { it > 0 }?.let { listOf(leg(ADVANCE, note.unitId, -it)) } ?: emptyList()
        return listOf(leg(incomeAccount(component), null, note.amountMinor)) + settled + advance
    }

    /**
     * Turns an income from letting or advertising on common parts into its journal (Rule: PM-FEE-020): the entrance's
     * own account it landed in is debited and the condominium's INCOME:COMMON_PARTS credited — no unit, no firm. The
     * journal id is the income's; the legs balance to zero (ADR-006).
     */
    fun forCommonIncome(income: CommonIncomeRow, by: PostingActor): List<PostingRow> =
        listOf(receivedAccount(ReceivedInto.valueOf(income.receivedInto)) to income.amountMinor, incomeAccount(COMMON_PARTS) to -income.amountMinor)
            .map { (account, amountMinor) -> PostingRow(UUID.randomUUID(), income.entranceId, income.id, account, null, amountMinor, "EUR", income.valueDate).by(by) }

    /** A use of that income a GA decision decided (Rule: PM-FEE-020): EXPENSE:COMMON_PARTS debited, the account it was paid from credited. */
    fun forCommonIncomeUse(use: CommonIncomeUseRow, by: PostingActor): List<PostingRow> =
        listOf(receivedAccount(ReceivedInto.valueOf(use.paidFrom)) to -use.amountMinor, expenseAccount(COMMON_PARTS) to use.amountMinor)
            .map { (account, amountMinor) -> PostingRow(UUID.randomUUID(), use.entranceId, use.id, account, null, amountMinor, "EUR", use.valueDate).by(by) }
}
