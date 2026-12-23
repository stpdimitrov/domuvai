package zues.app.maintenance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class DefectReportTest {

    private fun sla(u: UrgencyClass, from: String, days: Int, at: String = "2026-01-01T10:00:00Z") = DefectSla(UUID.randomUUID(), u, LocalDate.parse(from), days, Instant.parse(at))
    private fun d(s: String) = LocalDate.parse(s)

    @Test
    fun `PM-MNT-014 ticket SLA per urgency class — due and overdue in calendar days from the day reported`() {
        val all = listOf(sla(UrgencyClass.EMERGENCY, "2026-01-01", 1), sla(UrgencyClass.ROUTINE, "2026-01-01", 30), sla(UrgencyClass.ROUTINE, "2026-03-01", 14, "2026-02-01T10:00:00Z"))
        val emergency = defectSlaOn(all, UrgencyClass.EMERGENCY, d("2026-02-27"))
        assertThat(defectDue(d("2026-02-27"), emergency, null, d("2026-02-28"))).isEqualTo(d("2026-02-28") to false)
        assertThat(defectDue(d("2026-02-27"), emergency, null, d("2026-03-01"))).isEqualTo(d("2026-02-28") to true)
        // each class its own number: routine on the same day is due a month on, and the setting in force on the day reported applies
        assertThat(defectDue(d("2026-02-27"), defectSlaOn(all, UrgencyClass.ROUTINE, d("2026-02-27")), null, d("2026-03-20"))).isEqualTo(d("2026-03-29") to false)
        assertThat(defectDue(d("2026-03-02"), defectSlaOn(all, UrgencyClass.ROUTINE, d("2026-03-02")), null, d("2026-03-20"))).isEqualTo(d("2026-03-16") to true)
        // resolved: measured to the day resolved, not to today
        assertThat(defectDue(d("2026-02-27"), emergency, d("2026-02-28"), d("2026-12-31"))).isEqualTo(d("2026-02-28") to false)
        assertThat(defectDue(d("2026-02-27"), emergency, d("2026-03-02"), d("2026-12-31")).second).isTrue()
        // no setting for the class, or not yet in force: no due day, never overdue
        assertThat(defectSlaOn(all, UrgencyClass.URGENT, d("2026-12-31"))).isNull()
        assertThat(defectSlaOn(all, UrgencyClass.ROUTINE, d("2025-12-31"))).isNull()
        assertThat(defectDue(d("2026-02-27"), null, null, d("2026-12-31"))).isEqualTo(null to false)
    }
}
