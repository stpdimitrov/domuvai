package zues.app.money

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Money's answer to whether a party has handed the fund over (PM-GOV-018), read from the stored statements only. */
class FundHandoversTest {

    private val statements: FundHandoverRepository = mock()
    private val entrance = UUID.randomUUID()
    private val ivan = UUID.randomUUID()
    private val maria = UUID.randomUUID()

    private fun row(outgoing: UUID, handoverOn: String, issuedAt: String) = FundHandoverRow(
        UUID.randomUUID(), entrance, UUID.randomUUID(), null, LocalDate.parse(handoverOn), outgoing, UUID.randomUUID(),
        0, 0, 0, 0, 0, 0, "EUR", JsonbValue("{}"), "h", "v", "e", LocalDate.parse(issuedAt.take(10)), Instant.parse(issuedAt),
    )

    @Test
    fun `PM-GOV-018 the first handover naming the party as outgoing, from the office's first day, answers — an earlier term's or another's does not`() {
        val earlierTerm = row(ivan, "2021-12-31", "2022-01-05T10:00:00Z")
        val another = row(maria, "2024-06-01", "2024-06-01T10:00:00Z")
        val first = row(ivan, "2024-05-10", "2024-05-12T10:00:00Z")
        val correction = row(ivan, "2024-05-10", "2024-05-20T10:00:00Z")
        whenever(statements.findByEntranceIdOrderByIssuedAtDesc(entrance)).thenReturn(listOf(correction, another, first, earlierTerm))
        val handovers = FundHandovers(statements)

        assertThat(handovers.firstBy(entrance, ivan, LocalDate.parse("2022-03-01"))).isEqualTo(HandedOver(first.id, LocalDate.parse("2024-05-10"), LocalDate.parse("2024-05-12")))
        assertThat(handovers.firstBy(entrance, ivan, LocalDate.parse("2024-06-01"))).isNull()
        assertThat(handovers.firstBy(entrance, UUID.randomUUID(), LocalDate.parse("2020-01-01"))).isNull()
    }
}
