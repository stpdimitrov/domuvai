package zues.app.agent

import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import zues.app.EntranceScope
import zues.app.FieldCipher
import org.mockito.kotlin.verifyNoInteractions
import zues.app.PlaintextToSeal
import zues.app.agent.internal.InteractionsToSeal
import zues.app.agent.internal.ModeReasonsToSeal
import zues.app.agent.internal.ProposalsToSeal
import java.sql.ResultSet
import java.util.UUID

/** The one-off sealing command (PM-SEC-010) when a table lets a row's change through to nothing. AgentSealingIT runs it on Postgres. */
class AgentFieldsToSealTest {

    private val words = "Иван Петров от ап. 5"

    private fun stops(sealer: (JdbcTemplate, FieldCipher) -> PlaintextToSeal) {
        val id = UUID.randomUUID()
        val row = mock<ResultSet> {
            on { getObject(1, UUID::class.java) } doReturn id
            on { getObject(2, UUID::class.java) } doReturn UUID.randomUUID()
            on { getString(any<Int>()) } doReturn words
        }
        val jdbc = mock<JdbcTemplate>()
        whenever(jdbc.query(any<String>(), any<RowMapper<Any>>())).thenAnswer { listOf(it.getArgument<RowMapper<Any>>(1).mapRow(row, 0)) }
        // jdbc.update answers 0: the row let nothing through
        val cipher = mock<FieldCipher> {
            on { seal(any(), any(), any()) } doReturn byteArrayOf(1, 2, 3)
            on { open(any(), any(), any()) } doReturn words
        }
        assertThatThrownBy { EntranceScope.within(EntranceScope.System("test: the one-off sealing")) { sealer(jdbc, cipher).sealExisting() } }
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining(id.toString())
            .hasMessageNotContaining("Иван").hasMessageNotContaining("Петров")
    }

    @Test
    fun `PM-SEC-010 outside a SYSTEM scope no sealer reads a row or uses a key`() {
        listOf<(JdbcTemplate, FieldCipher) -> PlaintextToSeal>(::InteractionsToSeal, ::ProposalsToSeal, ::ModeReasonsToSeal).forEach { make ->
            val (jdbc, cipher) = mock<JdbcTemplate>() to mock<FieldCipher>()
            listOf(EntranceScope.of(UUID.randomUUID()), EntranceScope.None).forEach { scope ->
                assertThatThrownBy { EntranceScope.within(scope) { make(jdbc, cipher).sealExisting() } }
                    .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("SYSTEM scope only")
            }
            verifyNoInteractions(jdbc, cipher)
        }
    }

    @Test
    fun `PM-SEC-010 an interaction the table lets no change through stops the sealing command`() = stops(::InteractionsToSeal)

    @Test
    fun `PM-SEC-010 a proposal the table lets no change through stops the sealing command`() = stops(::ProposalsToSeal)

    @Test
    fun `PM-SEC-010 a processing mode the table lets no change through stops the sealing command`() = stops(::ModeReasonsToSeal)
}
