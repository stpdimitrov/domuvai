package zues.app.intake

import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionalEventListener
import zues.app.EntranceScope

/**
 * The second step of a revert (STAGE1-ADDENDUM §1). A revert is carried out by the registry after the request has
 * answered, so the import waits as REVERTING until the registry reports back — with one of intake's own two events,
 * so the dependency still runs registry → intake only. Delivery is at least once: an outcome for an import that is
 * no longer waiting for it changes nothing. [ImportCommitOutcome] is the same for a commit; the two stay apart so
 * that a reaction keeps the name an undelivered publication was stored under.
 *
 * An application module listener in all but its transaction (RLS-06): delivered on another thread, it names the event's
 * entrance first, and only then does the service open its transaction — so the connection is scoped to that entrance.
 */
@Component
class ImportRevertOutcome(private val imports: ImportService) {

    // Rule: PM-PMC-007
    @Async
    @TransactionalEventListener
    fun on(event: ImportRevertApplied) = EntranceScope.within(EntranceScope.of(event.entranceId)) { imports.revertApplied(event.importId) }

    // Rule: PM-PMC-007
    @Async
    @TransactionalEventListener
    fun on(event: ImportRevertBlocked) = EntranceScope.within(EntranceScope.of(event.entranceId)) { imports.revertBlocked(event.importId, event.blockedBy) }
}
