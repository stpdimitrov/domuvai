package zues.app.maintenance

import org.springframework.stereotype.Component
import zues.app.evidence.BreachRegister
import zues.app.evidence.RecordedBreach
import java.util.UUID

/**
 * The violation register as evidence asks it for a constative protocol (Rule: PM-DOC-003): a violation as recorded,
 * its kind named as the register names it, and whether it is still open (PM-MNT-011). Read only; the caller has decided.
 */
@Component
class ViolationBreaches(private val store: ViolationStore) : BreachRegister {
    // Rule: PM-DOC-003
    override fun recorded(entranceId: UUID, violationId: UUID): RecordedBreach? =
        store.violations(entranceId).firstOrNull { it.violationId == violationId }?.let { v ->
            RecordedBreach(v.violationId, v.kind.name, v.description, v.observedOn, v.photoDocumentIds, v.houseRules?.number, v.status == ViolationStatus.OPEN)
        }
}
