package zues.app.registry

import org.springframework.stereotype.Service
import zues.app.identity_org.TitleHolders
import java.time.LocalDate
import java.util.UUID

/**
 * The answer [TitleHolders] asks for, from the registry's published [Holdings]: a title of either role in force on the
 * day asked (Rule: PM-ORG-011), whatever its share. An over-held unit's holders still hold their titles.
 */
@Service
class TitleHoldersAdapter(private val holdings: Holdings) : TitleHolders {
    // Rule: PM-GOV-006
    override fun holdsTitle(entranceId: UUID, partyId: UUID, on: LocalDate): Boolean =
        TitleRole.entries.any { role -> holdings.inForce(entranceId, on, role).holdings.any { it.partyId == partyId } }
}
