package zues.app.law

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** The watcher's decisions, without a database. */
class LawWatcherTest {

    @Test
    fun `PM-LAW-010 the bills that touch the statute are picked by the configured keywords, one entry each`() {
        val page = """<ul>
              <li><a href="/1">Законопроект за изменение на Закона за управление на
                  <b>етажната</b> собственост</a> <span>№ 51-054-01-1</span></li>
              <li><a href="/2">Законопроект за горите</a></li>
              <li><a href="/3">Изменение на &#1047;&#1059;&#1045;&#1057;</a></li>
              <li><a href="/3">Изменение на ЗУЕС</a></li>
            </ul><script>var q = "ЗУЕС";</script>"""
        val keywords = listOf("Етажната  собственост", "ЗУЕС")

        assertThat(Bills.matching(page.toByteArray(), "text/html", keywords)).containsExactly(
            "Законопроект за изменение на Закона за управление на етажната собственост", "Изменение на ЗУЕС")
        assertThat(Bills.matching(page.toByteArray(charset("windows-1251")), "text/html; charset=windows-1251", listOf("горите")))
            .containsExactly("Законопроект за горите")
        assertThatThrownBy { WatchedSource("b", "bills", "https://example.invalid", "0 0 8 * * 1", kind = SourceKind.BILLS) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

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
