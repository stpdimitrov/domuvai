package zues.app.registry

import org.springframework.stereotype.Service
import zues.app.evidence.HandoverPart
import zues.app.evidence.HandoverRefused
import zues.app.evidence.HandoverSource
import zues.app.evidence.PackFile
import zues.app.identity_org.FirmContracts
import zues.app.identity_org.MandateAnswer
import zues.app.policy.Asking
import java.time.LocalDate
import java.util.UUID

/**
 * The registry's part of the handover pack (Rule: PM-PMC-010): the book as of the day, read on the record like any read
 * of it (PM-BOOK-007), and the contracts on file — the firm's contract in force and the complex's management contracts.
 */
@Service
class RegistryHandover(
    private val book: BookAccessService,
    private val contracts: ManagementContractRepository,
    private val clauses: ManagementContractClauseRepository,
    private val firm: FirmContracts,
) : HandoverSource {
    // Rule: PM-PMC-010
    override fun files(entranceId: UUID, on: LocalDate, who: Asking): List<PackFile> {
        val read = when (val answer = book.read(entranceId, on, who, PURPOSE)) {
            is BookAnswer.Served -> answer.value
            is BookAnswer.Refused -> throw HandoverRefused(answer.ruleId)
        }
        val standing = when (val answer = firm.read(who, entranceId, on)) {
            is MandateAnswer.Done -> answer.value
            is MandateAnswer.Refused -> throw HandoverRefused(answer.ruleId)
        }
        val onFile = contracts.findByEntranceId(entranceId).sortedBy { it.recordedAt }
        return listOf(
            PackFile(HandoverPart.BOOK, "book.json", read),
            PackFile(HandoverPart.CONTRACTS, "firm-contract.json", standing),
            PackFile(HandoverPart.CONTRACTS, "management-contracts.json", onFile),
            PackFile(
                HandoverPart.CONTRACTS, "management-contract-clauses.json",
                onFile.flatMap { contract -> clauses.findByContract(entranceId, contract.id).sortedBy { it.recordedAt } },
            ),
        )
    }

    companion object {
        const val PURPOSE = "handover pack (PM-PMC-010)"
    }
}
