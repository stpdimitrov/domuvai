package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.springframework.jdbc.core.JdbcTemplate
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Decision
import zues.app.policy.Policy
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class FilingTextTest {
    @Test
    fun `PM-REG-003 an identifier or a contact is kept trimmed, left out is absent, a blank or an over-long one is refused`() {
        assertThat(filingText("  68134.501.12 ", "the cadastral identifier")).isEqualTo("68134.501.12")
        assertThat(filingText(null, "the phone")).isNull()
        assertThatThrownBy { filingText("  ", "the phone") }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-REG-003")
        assertThatThrownBy { filingText("x".repeat(FILING_TEXT_MAX + 1), "the e-mail") }.isInstanceOf(IllegalArgumentException::class.java)
        assertThat(filingText("x".repeat(FILING_TEXT_MAX), "the e-mail")).hasSize(FILING_TEXT_MAX)
    }

    @Test
    fun `PM-BOOK-011 a caller the book's entry refuses writes no contact and reads nothing`() {
        val jdbc = mock<JdbcTemplate>()
        val policy = mock<Policy>()
        val cipher = mock<zues.app.FieldCipher>()
        whenever(policy.decide(any(), eq(Action.ENTER_BOOK), any(), any())).thenReturn(Decision(false, "PM-BOOK-005", null, 1))
        val entries = FilingParticularsEntries(jdbc, policy, Clock.fixed(Instant.parse("2026-12-19T10:00:00Z"), ZoneOffset.UTC), cipher)
        val owner = Asking(null, UUID.randomUUID())

        assertThatThrownBy { entries.contacts(UUID.randomUUID(), UUID.randomUUID(), EnterContacts("+359", null), owner) }
            .isInstanceOf(BookReadForbidden::class.java)
        assertThatThrownBy { entries.identifiers(UUID.randomUUID(), EnterIdentifiers("x"), owner) }
            .isInstanceOf(BookReadForbidden::class.java)
        verifyNoInteractions(jdbc, cipher)
    }
}
