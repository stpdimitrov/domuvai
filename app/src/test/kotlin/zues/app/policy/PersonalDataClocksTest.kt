package zues.app.policy

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate

/** The request's clock, pure: its due day in Sofia calendar days. */
class PersonalDataClocksTest {

    @Test
    fun `PM-SEC-007 a request is due 30 calendar days after its receipt, rolled off a weekend to the next working day`() {
        assertThat(subjectRequestDueOn(LocalDate.parse("2026-03-02"))).isEqualTo(LocalDate.parse("2026-04-01"))   // a Wednesday
        assertThat(subjectRequestDueOn(LocalDate.parse("2026-03-05"))).isEqualTo(LocalDate.parse("2026-04-06"))   // 04-04 is a Saturday
        assertThat(subjectRequestDueOn(LocalDate.parse("2026-11-25"))).isEqualTo(LocalDate.parse("2026-12-28"))   // 12-25 is Christmas, the 26th and 27th a weekend
    }
}
