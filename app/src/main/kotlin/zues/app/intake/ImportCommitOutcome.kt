package zues.app.intake

import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionalEventListener
import zues.app.EntranceScope

/**
 * The second step of a commit (STAGE1-ADDENDUM §1, step 6). The registry adopts the import's rows after the request
 * has answered, so the import waits as COMMITTING until the registry reports back — with one of intake's own two
 * events, so the dependency still runs registry → intake only. Delivery is at least once: an outcome for an import
 * that is no longer waiting for it changes nothing.
 *
 * An application module listener in all but its transaction (RLS-06): delivered on another thread, it names the event's
 * entrance first, and only then does the service open its transaction — so the connection is scoped to that entrance.
 */
@Component
class ImportCommitOutcome(private val imports: ImportService) {

    // Rule: PM-PMC-007
    @Async
    @TransactionalEventListener
    fun on(event: ImportCommitApplied) = EntranceScope.within(EntranceScope.of(event.entranceId)) { imports.commitApplied(event.importId) }

    // Rule: PM-PMC-007
    @Async
    @TransactionalEventListener
    fun on(event: ImportCommitBlocked) = EntranceScope.within(EntranceScope.of(event.entranceId)) { imports.commitBlocked(event.importId, event.blockedBy) }
}
