package zues.app.maintenance

import org.springframework.stereotype.Component
import zues.app.identity_org.ServiceItem
import zues.app.identity_org.ServiceItemKind
import zues.app.identity_org.ServiceItems
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/**
 * Identity's [ServiceItems] port, answered from this module's own defect reports and work orders (ADR-003): a report
 * opens when recorded, is answered at its first step (triage), and resolved when marked resolved — a report converted
 * to an order stays open until then, and the order is judged as an order. An order opens when raised, is answered at
 * its first entry after that, and resolved when completed.
 */
@Component
class ServiceItemsAdapter(private val defects: DefectStore, private val orders: WorkOrderStore, private val clock: Clock) : ServiceItems {
    // Rule: PM-PMC-012
    override fun of(entranceId: UUID): List<ServiceItem> {
        val reportedAt = defects.reportedAt(entranceId)
        val reports = defects.reports(entranceId, LocalDate.parse(toSofiaDate(clock.instant()))).map { r ->
            ServiceItem(
                ServiceItemKind.DEFECT_REPORT, r.defectReportId, r.urgency?.name, reportedAt.getValue(r.defectReportId),
                r.history.firstOrNull()?.recordedAt, r.history.firstOrNull { it.status == DefectStatus.RESOLVED }?.recordedAt,
            )
        }
        val works = orders.orders(entranceId).map { o ->
            ServiceItem(
                ServiceItemKind.WORK_ORDER, o.workOrderId, o.workClass.name, o.history.first().recordedAt,
                o.history.drop(1).firstOrNull()?.recordedAt, o.history.firstOrNull { it.status == WorkStatus.COMPLETED }?.recordedAt,
            )
        }
        return reports + works
    }

    override fun classesOf(kind: ServiceItemKind): Set<String> = when (kind) {
        ServiceItemKind.DEFECT_REPORT -> UrgencyClass.entries.mapTo(mutableSetOf()) { it.name }
        ServiceItemKind.WORK_ORDER -> WorkClass.entries.mapTo(mutableSetOf()) { it.name }
    }
}
