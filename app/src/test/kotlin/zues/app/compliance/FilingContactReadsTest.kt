package zues.app.compliance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.app.policy.Asking
import zues.app.policy.Login
import zues.app.registry.FilingContacts
import zues.app.registry.FilingParticulars
import java.util.UUID

/** A management-body member's contacts in a filing packet are personal data: each serving is entered (PM-SEC-004, PM-REG-003). */
class FilingContactReadsTest {

    private val entrance = UUID.randomUUID()
    private val task = UUID.randomUUID()
    private val known = UUID.randomUUID()
    private val unknown = UUID.randomUUID()
    private val reader = Asking(Login("https://id.example.test", "login-controller"), UUID.randomUUID())
    private val particulars = mock<FilingParticulars>()
    private val aggregates = mock<JdbcAggregateTemplate>()
    private val reads = FilingContactReads(particulars, aggregates)

    @Test
    fun `PM-SEC-004 each member's contacts read for a filing packet is entered with whose, who read them and the allowing rule`() {
        whenever(particulars.contacts(entrance, known)).thenReturn(FilingContacts("+359 888 000 000", null))

        val served = reads.of(entrance, task, setOf(known, unknown), reader, "PM-GOV-008")

        assertThat(served).containsOnlyKeys(known)
        assertThat(served[known]?.phone).isEqualTo("+359 888 000 000")
        val entries = argumentCaptor<FilingContactReadRow>()
        verify(aggregates, times(2)).insert(entries.capture())
        assertThat(entries.allValues.map { it.partyId }).containsExactlyInAnyOrder(known, unknown)
        assertThat(entries.allValues).allSatisfy {
            assertThat(it.entranceId).isEqualTo(entrance)
            assertThat(it.taskId).isEqualTo(task)
            assertThat(it.actor).isEqualTo(reader.party)
            assertThat(it.loginIssuer).isEqualTo("https://id.example.test")
            assertThat(it.loginSubject).isEqualTo("login-controller")
            assertThat(it.ruleId).isEqualTo("PM-GOV-008")
        }
    }

    @Test
    fun `PM-SEC-004 no member to reach is no read and no entry`() {
        assertThat(reads.of(entrance, task, emptySet(), reader, "PM-GOV-008")).isEmpty()
        verify(aggregates, never()).insert(any<FilingContactReadRow>())
        verify(particulars, never()).contacts(any(), any())
    }
}
