package zues.app.money

import org.springframework.stereotype.Service
import zues.app.evidence.HandoverPart
import zues.app.evidence.HandoverSource
import zues.app.evidence.PackFile
import zues.app.policy.Asking
import java.time.LocalDate
import java.util.UUID

/**
 * The money module's part of the handover pack (Rule: PM-PMC-010): every journal of the entrance to the day, each whole,
 * and the fund as it stands — its balance, what is committed, its disbursements. An entrance with no fund account yet
 * hands over that it has none, never nothing.
 */
@Service
class MoneyHandover(private val ledger: LedgerReads, private val fund: FundService) : HandoverSource {
    // Rule: PM-PMC-010
    override fun files(entranceId: UUID, on: LocalDate, who: Asking): List<PackFile> {
        val standing: Any = try { fund.view(entranceId) } catch (e: NoSuchElementException) { mapOf("entranceId" to entranceId, "fundAccount" to null, "note" to e.message) }
        return listOf(
            PackFile(HandoverPart.LEDGERS, "journal.json", ledger.journal(entranceId, FIRST_DAY, on)),
            PackFile(HandoverPart.FUND_BALANCE, "fund.json", mapOf("onDate" to on, "fund" to standing)),
        )
    }

    private companion object {
        /** Before any record the platform can hold: the whole journal, pre-2026 BGN postings included. */
        val FIRST_DAY: LocalDate = LocalDate.of(1900, 1, 1)
    }
}
