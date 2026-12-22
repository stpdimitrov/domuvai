package zues.app.law

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** The watcher's decisions, without a database. */
class LawWatcherTest {

    @Test
    fun `PM-LAW-004 a new hash is a change, the same hash is not, and the first read is the baseline`() {
        assertThat(LawWatcher.changed(null, "a")).isFalse()
        assertThat(LawWatcher.changed("a", "a")).isFalse()
        assertThat(LawWatcher.changed("a", "b")).isTrue()
    }

    @Test
    fun `PM-LAW-008 a source is dead at the configured run count, raised once, and an empty answer is a failure`() {
        assertThat(LawWatcher.dead(failedRuns = 2, deadAfter = 3, incidentOpen = false)).isFalse()
        assertThat(LawWatcher.dead(failedRuns = 3, deadAfter = 3, incidentOpen = false)).isTrue()
        assertThat(LawWatcher.dead(failedRuns = 5, deadAfter = 3, incidentOpen = true)).isFalse()
        assertThatThrownBy { Fetched.Content(ByteArray(0), null) }.isInstanceOf(IllegalArgumentException::class.java)
    }
}
