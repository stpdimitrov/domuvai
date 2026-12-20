package zues.app.identity_org

import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import zues.app.EntranceScope
import java.util.UUID

/**
 * The policy's own read of the entrance it is asked about (RLS-04; ADR-002 §2). Who holds an office in an entrance is
 * read to decide a question about that entrance — and the question may come from a request whose path names no entrance
 * (an entrance named in a body, an import found by its id, the entrances a person is asked about one by one). There the
 * request's scope sees no mandate, and every officer would be refused. So the read runs in the scope of exactly the
 * entrance asked about: never SYSTEM, never wider — and what leaves it is a role, not a row.
 *
 * Where the thread's scope already covers the entrance, the read simply joins the work under way. Otherwise it takes its
 * own connection — a scope is set on a connection when it is taken — in a read-only transaction of its own.
 */
@Component
class AskedEntrance(transactions: PlatformTransactionManager) {
    private val apart = TransactionTemplate(transactions).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
        isReadOnly = true
    }

    // Rule: PM-PMC-007
    // Rule: PM-SEC-001
    fun <T> read(entranceId: UUID, work: () -> T): T {
        val scope = EntranceScope.current()
        if (scope is EntranceScope.System || (scope is EntranceScope.Entrances && entranceId in scope.ids)) return work()
        return EntranceScope.within(EntranceScope.of(entranceId)) {
            @Suppress("UNCHECKED_CAST")
            apart.execute { work() } as T
        }
    }
}
