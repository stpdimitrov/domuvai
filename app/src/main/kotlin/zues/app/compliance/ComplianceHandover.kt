package zues.app.compliance

import org.springframework.stereotype.Service
import zues.app.evidence.HandoverPart
import zues.app.evidence.HandoverSource
import zues.app.evidence.PackFile
import zues.app.policy.Asking
import java.time.LocalDate
import java.util.UUID

/**
 * The compliance module's part of the handover pack (Rule: PM-PMC-010): the municipal filing tasks, open and met, and
 * every documented deviation from a statutory precondition — read through this module's own reads.
 */
@Service
class ComplianceHandover(private val tasks: FilingTasks, private val deviations: Deviations) : HandoverSource {
    // Rule: PM-PMC-010
    override fun files(entranceId: UUID, on: LocalDate, who: Asking): List<PackFile> = listOf(
        PackFile(HandoverPart.COMPLIANCE_HISTORY, "filing-tasks.json", tasks.of(entranceId, who)),
        PackFile(HandoverPart.COMPLIANCE_HISTORY, "deviations.json", deviations.of(entranceId, who)),
    )
}
