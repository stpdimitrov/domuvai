package zues.app.policy

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate

/** The two clocks, pure: a request's due day in Sofia calendar days, a breach's reportable-by moment in elapsed hours. */
class PersonalDataClocksTest {

    @Test
    fun `PM-SEC-007 a request is due 30 calendar days after its receipt, rolled off a weekend to the next working day`() {
        assertThat(subjectRequestDueOn(LocalDate.parse("2026-03-02"))).isEqualTo(LocalDate.parse("2026-04-01"))   // a Wednesday
        assertThat(subjectRequestDueOn(LocalDate.parse("2026-03-05"))).isEqualTo(LocalDate.parse("2026-04-06"))   // 04-04 is a Saturday
        assertThat(subjectRequestDueOn(LocalDate.parse("2026-11-25"))).isEqualTo(LocalDate.parse("2026-12-29"))   // 12-25 is Christmas, the 26th and 27th a weekend, the 28th stands in for the 26th
    }

    @Test
    fun `PM-SEC-008 a breach is reportable 72 hours after its detection - elapsed hours, across a weekend and the clock change alike`() {
        assertThat(breachReportableBy(Instant.parse("2026-03-27T22:30:00Z"))).isEqualTo(Instant.parse("2026-03-30T22:30:00Z"))   // Sofia moves to summer time on the 29th
        assertThat(breachReportableBy(Instant.parse("2026-07-03T09:15:00Z"))).isEqualTo(Instant.parse("2026-07-06T09:15:00Z"))   // a Saturday is no pause
    }
}
