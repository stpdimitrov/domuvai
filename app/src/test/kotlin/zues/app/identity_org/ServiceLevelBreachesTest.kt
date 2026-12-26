package zues.app.identity_org

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** A firm's tier against an entrance's open items (PM-PMC-012), with no database: past due, due within a day, or off the report. */
class ServiceLevelBreachesTest {

    private val now = Instant.parse("2026-06-10T09:00:00Z")   // 12:00 in Sofia
    private fun item(kind: ServiceItemKind, cls: String?, opened: String, responded: String? = null, resolved: String? = null) =
        ServiceItem(kind, UUID.randomUUID(), cls, Instant.parse(opened), responded?.let(Instant::parse), resolved?.let(Instant::parse))

    private val emergency = ServiceLevel("Авария", ServiceItemKind.DEFECT_REPORT, "EMERGENCY", ServiceTarget.RESPONSE, 4, TargetUnit.HOURS)
    private val anyDefect = ServiceLevel("Отстраняване", ServiceItemKind.DEFECT_REPORT, null, ServiceTarget.RESOLUTION, 3, TargetUnit.DAYS)
    private val orders = ServiceLevel("Поръчка", ServiceItemKind.WORK_ORDER, null, ServiceTarget.RESOLUTION, 48, TargetUnit.HOURS)

    @Test
    fun `PM-PMC-012 SLA breach visible before the client raises it - past due is breached, due within the next day is reported due soon`() {
        val late = item(ServiceItemKind.DEFECT_REPORT, "EMERGENCY", "2026-06-10T04:00:00Z")          // 4 h response due 08:00Z: past
        val soon = item(ServiceItemKind.WORK_ORDER, "URGENT", "2026-06-08T20:00:00Z")                // 48 h due 06-10T20:00Z: within a day
        val far = item(ServiceItemKind.WORK_ORDER, "URGENT", "2026-06-10T08:00:00Z")                 // due 06-12T08:00Z: more than a day away
        val today = item(ServiceItemKind.DEFECT_REPORT, "ROUTINE", "2026-06-06T22:30:00Z")           // Sofia 06-07, 3 days → due 06-10: today
        val report = ServiceLevelBreaches.of(listOf(emergency, anyDefect, orders), listOf(late, soon, far, today), now)

        assertThat(report.map { it.itemId to it.state }).containsExactlyInAnyOrder(
            late.itemId to BreachState.BREACHED, soon.itemId to BreachState.DUE_SOON, today.itemId to BreachState.DUE_SOON,
        )
        assertThat(report.first { it.itemId == late.itemId }.dueAt).isEqualTo(Instant.parse("2026-06-10T08:00:00Z"))
        assertThat(report.first { it.itemId == today.itemId }.dueOn).describedAs("days count on the Sofia day it opened").isEqualTo(LocalDate.parse("2026-06-10"))
        assertThat(report.first().state).describedAs("breaches first").isEqualTo(BreachState.BREACHED)
    }

    @Test
    fun `PM-PMC-012 a target met or an item resolved is off the report, and a class names only its own items`() {
        val answered = item(ServiceItemKind.DEFECT_REPORT, "EMERGENCY", "2026-06-01T04:00:00Z", responded = "2026-06-01T05:00:00Z")
        val resolved = item(ServiceItemKind.WORK_ORDER, "URGENT", "2026-06-01T04:00:00Z", resolved = "2026-06-09T05:00:00Z")
        val routine = item(ServiceItemKind.DEFECT_REPORT, "ROUTINE", "2026-06-10T04:00:00Z")
        val untriaged = item(ServiceItemKind.DEFECT_REPORT, null, "2026-06-01T04:00:00Z")
        val report = ServiceLevelBreaches.of(listOf(emergency, anyDefect, orders), listOf(answered, resolved, routine, untriaged), now)

        assertThat(report.map { it.itemId to it.service }).containsExactlyInAnyOrder(
            answered.itemId to "Отстраняване",   // answered in time, but still unresolved past its 3 days
            untriaged.itemId to "Отстраняване",  // no class yet: only the service for any class reaches it
        )
        assertThat(report).allMatch { it.state == BreachState.BREACHED }
    }

    @Test
    fun `PM-PMC-012 a tier in force is the latest begun by the day - none before the first`() {
        val mandate = UUID.randomUUID()
        val first = ServiceTier(mandate, LocalDate.parse("2026-01-01"), "Базов", listOf(orders))
        val later = ServiceTier(mandate, LocalDate.parse("2026-07-01"), "Премиум", listOf(emergency))
        val tiers = listOf(first, later, ServiceTier(UUID.randomUUID(), LocalDate.parse("2026-01-01"), "Друг", listOf(orders)))
        assertThat(ServiceTier.inForceOn(tiers, mandate, LocalDate.parse("2025-12-31"))).isNull()
        assertThat(ServiceTier.inForceOn(tiers, mandate, LocalDate.parse("2026-06-30"))).isEqualTo(first)
        assertThat(ServiceTier.inForceOn(tiers, mandate, LocalDate.parse("2026-07-01"))).isEqualTo(later)
    }
}
