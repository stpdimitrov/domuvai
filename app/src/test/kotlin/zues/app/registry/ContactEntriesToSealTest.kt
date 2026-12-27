package zues.app.registry

import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import zues.app.FieldCipher
import java.sql.ResultSet
import java.util.UUID

/** The one-off sealing command (PM-SEC-010) when the table lets a row's change through to nothing. ContactSealingIT runs it on Postgres. */
class ContactEntriesToSealTest {

    @Test
    fun `PM-SEC-010 a row the table lets no change through stops the sealing command`() {
        val id = UUID.randomUUID()
        val entrance = UUID.randomUUID()
        val row = mock<ResultSet> {
            on { getObject(1, UUID::class.java) } doReturn id
            on { getObject(2, UUID::class.java) } doReturn entrance
            on { getString(3) } doReturn "+359 2 000 000"
        }
        val jdbc = mock<JdbcTemplate>()
        whenever(jdbc.query(any<String>(), any<RowMapper<Any>>())).thenAnswer { listOf(it.getArgument<RowMapper<Any>>(1).mapRow(row, 0)) }
        // jdbc.update answers 0: the trigger let nothing through
        val cipher = mock<FieldCipher> {
            on { seal(any(), any(), any()) } doReturn byteArrayOf(1, 2, 3)
            on { open(any(), any(), any()) } doReturn "+359 2 000 000"
        }
        assertThatThrownBy { ContactEntriesToSeal(jdbc, cipher).sealExisting() }
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining(id.toString()).hasMessageNotContaining("000 000")
    }

    @Test
    fun `PM-SEC-010 a party the table lets no change through stops the sealing command`() {
        val id = UUID.randomUUID()
        val entrance = UUID.randomUUID()
        val row = mock<ResultSet> {
            on { getObject(1, UUID::class.java) } doReturn id
            on { getObject(2, UUID::class.java) } doReturn entrance
            on { getString(3) } doReturn """{"phone": "+359 2 000 000"}"""
        }
        val jdbc = mock<JdbcTemplate>()
        whenever(jdbc.query(any<String>(), any<RowMapper<Any>>())).thenAnswer { listOf(it.getArgument<RowMapper<Any>>(1).mapRow(row, 0)) }
        val cipher = mock<FieldCipher> {
            on { seal(any(), any(), any()) } doReturn byteArrayOf(1, 2, 3)
            on { open(any(), any(), any()) } doReturn """{"phone": "+359 2 000 000"}"""
        }
        assertThatThrownBy { PartyContactToSeal(jdbc, cipher).sealExisting() }
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining(id.toString()).hasMessageNotContaining("000 000")
    }
}
