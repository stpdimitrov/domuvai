package zues.app.maintenance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class TenderTest {

    private fun setting(from: String, threshold: Long, quotes: Int, at: String = "2026-01-01T10:00:00Z") =
        TenderSetting(UUID.randomUUID(), LocalDate.parse(from), threshold, quotes, Instant.parse(at))

    @Test
    fun `PM-MNT-013 approval above the entrance's threshold requires its number of quotes attached`() {
        val s = setting("2026-01-01", 500_000, 3)
        assertThat(quotesShort(500_001, 2, s)).isEqualTo(1)
        assertThat(quotesShort(500_001, 1, s)).isEqualTo(2)
        assertThat(quotesShort(500_001, 3, s)).isZero()
        assertThat(quotesShort(500_000, 1, s)).isZero()   // at the threshold, not above it
        assertThat(quotesShort(9_000_000, 1, null)).isZero()   // no setting in force: no minimum
    }

    @Test
    fun `PM-MNT-013 the setting in force is the latest effective by the day, the later recorded on a tie`() {
        val first = setting("2026-01-01", 100, 2)
        val later = setting("2026-06-01", 200, 3)
        val tie = setting("2026-06-01", 300, 4, "2026-05-02T10:00:00Z")
        val all = listOf(first, later, tie)
        assertThat(tenderSettingOn(all, LocalDate.parse("2025-12-31"))).isNull()
        assertThat(tenderSettingOn(all, LocalDate.parse("2026-05-31"))).isEqualTo(first)
        assertThat(tenderSettingOn(all, LocalDate.parse("2026-06-01"))).isEqualTo(tie)
    }
}
