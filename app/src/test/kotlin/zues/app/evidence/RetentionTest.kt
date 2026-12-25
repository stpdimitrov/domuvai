package zues.app.evidence

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import zues.law.Constant
import zues.law.documentRetentionCode
import zues.law.documentRetentionOn
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class RetentionTest {

    private fun document(storedAt: String, mark: LocalDate? = null): StoredDocument {
        val id = UUID.randomUUID()
        return StoredDocument(
            id, UUID.randomUUID(), "assembly:$id", DocumentKind.PROTOCOL, "0".repeat(64), "application/pdf", UUID.randomUUID(),
            Instant.parse(storedAt), id, 1, null, null, mark, null, null, null,
        )
    }

    private fun period(months: String) = Constant(documentRetentionCode("PROTOCOL"), months, "2009-01-01", "a test's source", false, rule = "PM-DOC-005")

    @Test
    fun `PM-DOC-005 a document may go once its kind's period has passed since the Sofia day it was stored, never earlier than its mark`() {
        // stored late on 31 January UTC: already 1 February in Sofia, so the period runs from 1 February
        val stored = document("2026-01-31T23:30:00Z")
        assertThat(deletableFrom(stored, period("12"))).isEqualTo(LocalDate.parse("2027-02-01"))
        // a later mark holds it longer; an earlier one does not shorten the period
        assertThat(deletableFrom(document("2026-01-31T23:30:00Z", LocalDate.parse("2030-01-01")), period("12"))).isEqualTo(LocalDate.parse("2030-01-01"))
        assertThat(deletableFrom(document("2026-01-31T23:30:00Z", LocalDate.parse("2026-06-01")), period("12"))).isEqualTo(LocalDate.parse("2027-02-01"))
        // a kind with no period in force is never deleted, marked or not
        assertThat(deletableFrom(stored, null)).isNull()
        assertThat(deletableFrom(document("2026-01-31T23:30:00Z", LocalDate.parse("2026-06-01")), null)).isNull()
    }

    @Test
    fun `PM-DOC-005 every kind of document has a retention code in the law, and none has a period yet`() {
        DocumentKind.entries.forEach { assertThat(documentRetentionOn(it.name, "2026-12-25")).isNull() }
    }
}
