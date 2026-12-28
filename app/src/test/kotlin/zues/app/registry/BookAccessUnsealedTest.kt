package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.jdbc.core.JdbcTemplate
import zues.app.FieldCipher
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** The access log when the cipher fails — a KMS that does not answer, an entrance with no key (PM-SEC-004, PM-BOOK-006). */
class BookAccessUnsealedTest {
    private val jdbc: JdbcTemplate = mock()
    private val cipher: FieldCipher = mock()
    private val log = JdbcBookAccess(jdbc, cipher)

    private fun row(outcome: BookAccessOutcome) = BookAccessRow(
        UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "кой живее при Анна Петрова", "BOOK_READ",
        LocalDate.parse("2026-09-01"), Instant.parse("2026-09-01T08:00:00Z"), outcome.name,
    )

    private fun written() = org.mockito.Mockito.mockingDetails(jdbc).invocations.map { call -> call.arguments.flatMap { if (it is Array<*>) it.toList() else listOf(it) } }

    @Test
    fun `PM-SEC-004 PM-BOOK-006 a refused read is entered when the cipher fails, with a marker and nothing typed`() {
        whenever(cipher.seal(any(), any(), any())).thenThrow(IllegalStateException("the KMS does not answer"))

        assertThat(log.insert(row(BookAccessOutcome.REFUSED)).purpose).isEqualTo("not sealed")

        val entry = written().single()
        assertThat(entry.first() as String).contains("'not sealed'")
        assertThat(entry.joinToString()).doesNotContain("Анна")
    }

    @Test
    fun `PM-SEC-010 a served read whose purpose cannot be sealed enters nothing, and so serves nothing`() {
        whenever(cipher.seal(any(), any(), any())).thenThrow(IllegalStateException("the KMS does not answer"))

        listOf(BookAccessOutcome.SERVED, BookAccessOutcome.OPEN).forEach {
            assertThatThrownBy { log.insert(row(it)) }.hasMessage("the KMS does not answer")
        }
        assertThat(written()).isEmpty()
    }
}
