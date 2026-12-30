package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import zues.law.constantOn
import zues.law.statutoryDeadline

/** The protocol's posting as the notice that the minutes were drawn up: where it was posted, and the last day to challenge. */
class ProtocolNoticeTest {

    @Test
    fun `PM-GA-020 a posting names its place - none or a blank one is refused - and its last day to seek annulment is the law's GA_ANNULMENT_DAYS through the one deadline utility`() {
        for (none in listOf(null, "", "   ")) {
            assertThatThrownBy { noticePlace(none) }.isInstanceOf(NoticeWithoutPlace::class.java).hasMessageContaining("PM-GA-020")
        }
        assertThat(noticePlace("  the notice board by the lift ")).isEqualTo("the notice board by the lift")

        for (posted in listOf("2026-11-03", "2026-11-05", "2026-11-24")) {
            val days = constantOn("GA_ANNULMENT_DAYS", posted).value.toInt()                    // the law's number, never a literal here
            assertThat(annulmentCloses(posted)).isEqualTo(statutoryDeadline(posted, days, posted))
        }
        assertThat(annulmentCloses("2026-11-03")).isEqualTo("2026-12-03")                     // a Thursday: as counted
        assertThat(annulmentCloses("2026-11-05")).isEqualTo("2026-12-07")                     // the last day a Saturday → Monday
        assertThat(annulmentCloses("2026-11-24")).isEqualTo("2026-12-29")                     // Christmas Eve → past Christmas and Monday 28th, standing in for Saturday 26th
    }

    @Test
    fun `PM-GA-023 the posting's last day to seek annulment is the day the decision's countdown ends`() {
        for ((decided, posted) in listOf("2026-11-02" to "2026-11-03", "2026-11-02" to "2026-11-05", "2026-11-23" to "2026-11-24", "2026-11-24" to "2026-11-24")) {
            assertThat(annulmentCloses(posted)).isEqualTo(standing(decided, posted, posted).annulmentCloses)
        }
    }
}
