package zues.app.assembly

import org.springframework.stereotype.Service
import zues.app.evidence.HandoverPart
import zues.app.evidence.HandoverSource
import zues.app.evidence.PackFile
import zues.app.policy.Asking
import zues.app.registry.BindingDecisions
import java.time.LocalDate
import java.util.UUID

/**
 * The assembly's part of the handover pack (Rule: PM-PMC-010): every decision the general assembly took — at a sitting
 * or on paper — with whether it stands. The protocols themselves are the evidence module's stored documents.
 */
@Service
class AssemblyHandover(private val decisions: BindingDecisions) : HandoverSource {
    // Rule: PM-PMC-010
    override fun files(entranceId: UUID, on: LocalDate, who: Asking): List<PackFile> =
        listOf(PackFile(HandoverPart.PROTOCOLS, "decisions.json", decisions.of(entranceId).sortedWith(compareBy({ it.decidedOn }, { it.id }))))
}
