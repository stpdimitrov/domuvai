package zues.app.identity_org

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/**
 * The persons an entrance's staff assignments name — every assignment on record, running or ended — for a module that
 * must know who serves the entrance for a firm, as registry's retention does (Rule: PM-BOOK-010): a person a firm put
 * on the entrance has a basis there of their own. Ids only. Read in the caller's scope: one that does not cover the
 * entrance sees none of its assignments.
 */
@Service
class StaffStanding(private val assignments: StaffAssignmentStore) {

    // Rule: PM-BOOK-010
    @Transactional(readOnly = true)
    fun personsAssigned(entranceId: UUID): Set<UUID> = assignments.ofEntrance(entranceId).mapTo(mutableSetOf()) { it.personId }
}
