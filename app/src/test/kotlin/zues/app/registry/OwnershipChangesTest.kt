package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/** Which days were ownership changes, over titles in memory (PM-ORG-007). */
class OwnershipChangesTest {
    private val entrance = UUID.randomUUID()
    private val unitA = UUID.randomUUID()
    private val unitB = UUID.randomUUID()

    private fun title(unit: UUID, role: TitleRole, from: String, to: String? = null) =
        Title(UUID.randomUUID(), entrance, unit, UUID.randomUUID(), role.name, BigDecimal.ONE, LocalDate.parse(from), to?.let(LocalDate::parse))

    @Test
    fun `PM-ORG-007 a later owner's title is a change, the first owners and a right of use are not`() {
        val titles = listOf(
            title(unitA, TitleRole.OWN, "2026-01-01", "2026-03-10"),
            title(unitA, TitleRole.OWN, "2026-03-10"),                 // a later buyer
            title(unitB, TitleRole.OWN, "2026-02-01"),                 // the unit's first owner, entered late
            title(unitB, TitleRole.USR, "2026-04-01"),                 // a right of use, not ownership
            title(unitB, TitleRole.OWN, "2026-05-05"),                 // co-owner added later: a change
        )
        assertThat(OwnershipChangeDays.of(titles, LocalDate.parse("2026-12-31")))
            .containsExactly(LocalDate.parse("2026-03-10"), LocalDate.parse("2026-05-05"))
        assertThat(OwnershipChangeDays.of(titles, LocalDate.parse("2026-04-30"))).containsExactly(LocalDate.parse("2026-03-10"))
    }
}
