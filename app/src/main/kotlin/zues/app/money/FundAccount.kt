package zues.app.money

import java.util.UUID

/**
 * A condominium's external bank account (Rule: PM-FUND-004). The **REPAIR_RENEWAL** fund is
 * the mandatory "Ремонт и обновяване" fund every entrance must keep (Rule: PM-FUND-001); an
 * **OPERATING** account is the everyday one it must stay distinct from.
 *
 * The platform never holds the money (ADR-007): this row carries no balance, only the account's
 * identity — its IBAN and who holds it. `holder_kind` says in whose name it is opened: the fund's
 * account is the **CONDOMINIUM**'s or the **ASSOCIATION**'s (чл. 50 ал. 3); **MANAGER** — the chair of
 * the board (manager) — stays only on rows recorded so, and on an operating account. Read and
 * written by [FundAccountRepository]: the holder's name is stored sealed, and is plaintext here only in memory.
 */
data class FundAccountRow(
    val id: UUID,
    val entranceId: UUID,
    val iban: String,
    val purpose: String,        // FundPurpose
    val holderName: String,
    val holderKind: String,     // HolderKind
    // The book party that holds the account — for the condominium's, the one who opened it for it — when it is a modelled party (Rule: PM-FUND-004).
    val holderParty: UUID? = null,
    // The mandate that party held when the fund's account was opened; none for any other account (Rule: PM-FUND-004).
    val mandateId: UUID? = null,
)

/** The account's purpose. The fund is REPAIR_RENEWAL; it must not equal the OPERATING account. */
enum class FundPurpose { REPAIR_RENEWAL, OPERATING }

/** In whose name the account is opened. The fund's: the condominium or the association, never the chair (Rule: PM-FUND-004). */
enum class HolderKind { MANAGER, ASSOCIATION, CONDOMINIUM }
