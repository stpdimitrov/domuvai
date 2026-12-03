package zues.app.identity_org

import java.time.LocalDate
import java.util.UUID

/**
 * Whether a party holds a title in the entrance on a day — as an owner (OWN) or a holder of a right of use (USR) of one
 * of its units, the title in force that day. Only such a party sits on the management or control board (Rule: PM-GOV-006).
 *
 * Declared here, answered by the registry, which keeps the titles: this module cannot depend on it (ADR-003).
 */
// Rule: PM-GOV-006
fun interface TitleHolders {
    fun holdsTitle(entranceId: UUID, partyId: UUID, on: LocalDate): Boolean
}
