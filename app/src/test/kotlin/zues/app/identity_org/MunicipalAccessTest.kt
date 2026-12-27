package zues.app.identity_org

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.util.UUID

/** The days a municipal access is in force — its first day through its last, and never past a recorded end. */
class MunicipalAccessTest {

    private fun access(from: String, last: String? = null, ended: String? = null) =
        MunicipalAccess(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), LocalDate.parse(from), last?.let(LocalDate::parse), ended?.let(LocalDate::parse))

    @Test
    fun `PM-SEC-001 a municipal access runs from its first day through its last day included, and an end recorded later cuts it short`() {
        val open = access("2027-01-10")
        assertThat(open.inForceOn(LocalDate.parse("2027-01-09"))).isFalse()
        assertThat(open.inForceOn(LocalDate.parse("2027-01-10"))).isTrue()
        assertThat(open.inForceOn(LocalDate.parse("2040-01-01"))).isTrue()

        val bounded = access("2027-01-10", last = "2027-03-31")
        assertThat(bounded.inForceOn(LocalDate.parse("2027-03-31"))).isTrue()
        assertThat(bounded.inForceOn(LocalDate.parse("2027-04-01"))).isFalse()

        val ended = access("2027-01-10", last = "2027-03-31", ended = "2027-02-14")
        assertThat(ended.inForceOn(LocalDate.parse("2027-02-14"))).isTrue()
        assertThat(ended.inForceOn(LocalDate.parse("2027-02-15"))).isFalse()
    }

    @Test
    fun `PM-SEC-001 a listed access is upcoming, active or ended on the day asked`() {
        val day = LocalDate.parse("2027-02-14")
        assertThat(access("2027-02-15").statusOn(day)).isEqualTo(MunicipalAccessStatus.UPCOMING)
        assertThat(access("2027-02-14").statusOn(day)).isEqualTo(MunicipalAccessStatus.ACTIVE)
        assertThat(access("2027-01-10", last = "2027-02-13").statusOn(day)).isEqualTo(MunicipalAccessStatus.ENDED)
        assertThat(access("2027-01-10", ended = "2027-02-13").statusOn(day)).isEqualTo(MunicipalAccessStatus.ENDED)
        // ended before it ever started: over, not upcoming
        assertThat(access("2027-03-01", ended = "2027-02-28").statusOn(day)).isEqualTo(MunicipalAccessStatus.ENDED)
    }
}
