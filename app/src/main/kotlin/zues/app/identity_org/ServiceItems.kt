package zues.app.identity_org

import java.time.Instant
import java.util.UUID

/** What a firm's service covers: a reported defect or a work order (Rule: PM-PMC-012). */
enum class ServiceItemKind { DEFECT_REPORT, WORK_ORDER }

/**
 * One item of an entrance a firm's service level is judged on (Rule: PM-PMC-012): its [kind], its [itemClass] — a
 * defect's urgency once triaged, an order's class of works — when it was opened, first answered and resolved.
 */
data class ServiceItem(
    val kind: ServiceItemKind, val itemId: UUID, val itemClass: String?, val openedAt: Instant, val respondedAt: Instant?, val resolvedAt: Instant?,
)

/**
 * The entrance's defect reports and work orders, as a firm's service levels read them (Rule: PM-PMC-012).
 *
 * Declared here, answered by maintenance, which keeps them: this module cannot depend on it, since maintenance depends
 * on this one (ADR-003: a cycle fails the boundary check).
 */
// Rule: PM-PMC-012
interface ServiceItems {
    fun of(entranceId: UUID): List<ServiceItem>

    /** The classes an item of [kind] can carry: a service names one of them, or none for every class. */
    fun classesOf(kind: ServiceItemKind): Set<String>
}
