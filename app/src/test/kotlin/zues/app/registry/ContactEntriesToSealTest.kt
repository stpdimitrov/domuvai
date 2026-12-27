package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyVararg
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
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

    @Test
    fun `PM-SEC-010 a legacy party with no entrance is left in plaintext, sealed under no key`() {
        val row = mock<ResultSet> {
            on { getObject(1, UUID::class.java) } doReturn UUID.randomUUID()
            on { getString(3) } doReturn """{"phone": "+359 2 000 000"}"""
        }
        val jdbc = mock<JdbcTemplate>()
        whenever(jdbc.query(any<String>(), any<RowMapper<Any>>())).thenAnswer { listOf(it.getArgument<RowMapper<Any>>(1).mapRow(row, 0)) }
        val cipher = mock<FieldCipher>()
        assertThat(PartyContactToSeal(jdbc, cipher).sealExisting()).isZero()
        verify(jdbc, never()).update(any<String>(), anyVararg<Any>())
        verifyNoInteractions(cipher)
    }

    @Test
    fun `PM-SEC-010 a party whose name and number the table lets no change through stops the sealing command`() {
        val id = UUID.randomUUID()
        val row = mock<ResultSet> {
            on { getObject(1, UUID::class.java) } doReturn id
            on { getObject(2, UUID::class.java) } doReturn UUID.randomUUID()
            on { getString(3) } doReturn "Анна Петрова"
            on { getString(4) } doReturn "EGN"
            on { getString(5) } doReturn "7501010010"
        }
        val jdbc = mock<JdbcTemplate>()
        whenever(jdbc.query(any<String>(), any<RowMapper<Any>>())).thenAnswer { listOf(it.getArgument<RowMapper<Any>>(1).mapRow(row, 0)) }
        // jdbc.update answers 0: the row let nothing through
        val cipher = mock<FieldCipher> {
            on { seal(any(), any(), any()) } doReturn byteArrayOf(1, 2, 3)
            on { open(any(), eq(PARTY_NAME), any()) } doReturn "Анна Петрова"
            on { open(any(), eq(PARTY_ID_VALUE), any()) } doReturn "7501010010"
            on { index(any(), any(), any()) } doReturn byteArrayOf(4, 5, 6)
        }
        assertThatThrownBy { PartyIdentityToSeal(jdbc, cipher).sealExisting() }
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining(id.toString())
            .hasMessageNotContaining("Анна").hasMessageNotContaining("Петрова").hasMessageNotContaining("7501010010")
    }

    @Test
    fun `PM-SEC-010 a legacy party with no entrance keeps its name and number in plaintext, sealed under no key`() {
        val row = mock<ResultSet> {
            on { getObject(1, UUID::class.java) } doReturn UUID.randomUUID()
            on { getString(3) } doReturn "Анна Петрова"
            on { getString(5) } doReturn "7501010010"
        }
        val jdbc = mock<JdbcTemplate>()
        whenever(jdbc.query(any<String>(), any<RowMapper<Any>>())).thenAnswer { listOf(it.getArgument<RowMapper<Any>>(1).mapRow(row, 0)) }
        val cipher = mock<FieldCipher>()
        assertThat(PartyIdentityToSeal(jdbc, cipher).sealExisting()).isZero()
        verify(jdbc, never()).update(any<String>(), anyVararg<Any>())
        verifyNoInteractions(cipher)
    }

    @Test
    fun `PM-SEC-010 the Party entity maps no contact, name or identity number, so no repository save writes them past the sealing gate`() {
        // the gate reads SQL text; a mapped property would be written by Spring Data with no SQL in the sources
        assertThat(Party::class.java.declaredFields.map { it.name.lowercase() })
            .noneMatch { field -> listOf("contact", "fullname", "full_name", "name", "idvalue", "id_value").any { field.startsWith(it) } }
        assertThat(Party::class.java.getAnnotation(org.springframework.data.relational.core.mapping.Table::class.java).value).isEqualTo("party")
    }

    @Test
    fun `PM-SEC-010 a temporary occupant or a disclosure the table lets no change through stops the sealing command`() {
        val id = UUID.randomUUID()
        val row = mock<ResultSet> {
            on { getObject(1, UUID::class.java) } doReturn id
            on { getObject(2, UUID::class.java) } doReturn UUID.randomUUID()
            on { getString(3) } doReturn "Анна Петрова"
        }
        val jdbc = mock<JdbcTemplate>()
        whenever(jdbc.query(any<String>(), any<RowMapper<Any>>())).thenAnswer { listOf(it.getArgument<RowMapper<Any>>(1).mapRow(row, 0)) }
        // jdbc.update answers 0: the trigger let nothing through
        val cipher = mock<FieldCipher> {
            on { seal(any(), any(), any()) } doReturn byteArrayOf(1, 2, 3)
            on { open(any(), any(), any()) } doReturn "Анна Петрова"
        }
        listOf(TemporaryOccupantsToSeal(jdbc, cipher), DisclosureOfficersToSeal(jdbc, cipher)).forEach { sealing ->
            assertThatThrownBy { sealing.sealExisting() }
                .isInstanceOf(IllegalStateException::class.java).hasMessageContaining(id.toString())
                .hasMessageNotContaining("Анна").hasMessageNotContaining("Петрова")
        }
    }
}
