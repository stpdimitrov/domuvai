package zues.app.rail

import zues.app.UnitEntrance
import zues.app.money.FundAccountRow
import zues.app.money.FundPurpose
import zues.app.money.HolderKind
import java.util.UUID

/** The intent is refused before anything is stored or sent: the rule it would break is named. */
class IntentRefused(message: String) : RuntimeException(message)

/**
 * Where an intent pays: the entrance's own fund account, as `money` stores it (ADR-007 §4, enforcement 2). It is never
 * supplied by a caller — only [resolve] makes one, from the entrance's accounts — and it carries the entrance it belongs
 * to, so an intent built on it cannot name a second one. The full IBAN stays in `money`; rail keeps its last four.
 */
class Destination private constructor(val entranceId: UUID, val fundAccountId: UUID, val ibanLast4: String, val holderKind: String, val mandateId: UUID?) {
    companion object {
        // Rule: PM-FUND-004
        /**
         * The fund account of [entranceId] among [accounts] — the rows `money` publishes for that entrance. No fund
         * account, one in the chair's or the manager's name, a condominium's with no mandate recorded, or one equal to the
         * operating account: refused. An association's has no mandate, as `money` records none for it (the owner, 2026-11-01).
         * TODO(legal): PM-FUND-004 — the holder-kind cut-over (29.09.2023) stays where `money` keeps it; no date is read here.
         */
        fun resolve(entranceId: UUID, accounts: List<FundAccountRow>): Destination {
            val own = accounts.filter { it.entranceId == entranceId }   // Rule: PM-FUND-005 — never another entrance's row
            val funds = own.filter { it.purpose == FundPurpose.REPAIR_RENEWAL.name }
            if (funds.size > 1) {
                throw IntentRefused("entrance $entranceId has ${funds.size} fund accounts recorded: which one is the fund's is not chosen here (PM-FUND-004, PM-FUND-005)")
            }
            val fund = funds.singleOrNull()
                ?: throw IntentRefused("entrance $entranceId has no fund account recorded: nothing can be paid into it (PM-FUND-004)")
            // Before 29.09.2023 the fund's account could lawfully be in the chair's (manager's) name, and money keeps such a
            // row as recorded; its rows carry no opening date, and the cut-over is money's, not rail's. Every intent is
            // initiated today, after the cut-over, so a MANAGER-held fund account is refused whenever it was recorded: the
            // money must go to an account in the condominium's or the association's name (чл. 50 ал. 3, as in force today).
            if (fund.holderKind == HolderKind.MANAGER.name) {
                throw IntentRefused("the fund account of entrance $entranceId is in the name of the chair or the manager, not the condominium's or the association's (PM-FUND-004)")
            }
            if (fund.holderKind == HolderKind.CONDOMINIUM.name && fund.mandateId == null) {
                throw IntentRefused("the condominium's fund account of entrance $entranceId has no mandate recorded (PM-FUND-004)")
            }
            if (own.any { it.purpose == FundPurpose.OPERATING.name && it.iban == fund.iban }) {
                throw IntentRefused("the fund account of entrance $entranceId equals its operating account (PM-FUND-004)")
            }
            return Destination(entranceId, fund.id, fund.iban.takeLast(4), fund.holderKind, fund.mandateId)
        }
    }
}

/**
 * A payment from one unit's owner into their entrance's fund account (ADR-007: initiation only — rail holds no account,
 * no balance and no money). The entrance is the destination's: an intent names it once, so a transfer between two
 * entrances' accounts cannot be built (Rule: PM-PMC-008, PM-FUND-005). The amount is integer euro cents (Rule: PM-FEE-016).
 */
class PaymentIntent private constructor(val id: UUID, val unitId: UUID, val amountMinor: Long, val destination: Destination) {
    val entranceId: UUID get() = destination.entranceId
    val currency: String get() = CURRENCY

    companion object {
        const val CURRENCY = "EUR"

        // Rule: PM-PMC-008, PM-FUND-005, PM-FEE-016
        /** An intent from [unitId] into [destination]; the unit must be one the registry holds in the destination's entrance. */
        fun of(unitId: UUID, amountMinor: Long, destination: Destination, units: UnitEntrance, id: UUID = UUID.randomUUID()): PaymentIntent {
            if (amountMinor <= 0) throw IntentRefused("an amount is a positive number of euro cents, not $amountMinor (PM-FEE-016)")
            if (units.entranceOf(unitId) != destination.entranceId) {
                throw IntentRefused("unit $unitId is not in entrance ${destination.entranceId}: a unit pays only into its own entrance's fund (PM-PMC-008)")
            }
            return PaymentIntent(id, unitId, amountMinor, destination)
        }
    }
}
