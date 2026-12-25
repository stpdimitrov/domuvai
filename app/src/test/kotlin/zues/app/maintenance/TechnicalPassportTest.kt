package zues.app.maintenance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import zues.app.compliance.PassportOnDay
import zues.app.compliance.PassportState
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

class TechnicalPassportTest {

    private val entrance = UUID.randomUUID()
    private val issued = LocalDate.of(2026, 3, 1)

    private fun passport(issuedOn: LocalDate, validUntil: LocalDate?, at: Instant = Instant.parse("2026-03-02T10:00:00Z")) =
        TechnicalPassport(UUID.randomUUID(), "GA-7", issuedOn, "инж. Тодорова", UUID.randomUUID(), validUntil, at, emptyList())

    @Test
    fun `PM-MNT-005 passport existence and validity are tracked on the legal date - none, valid, expired`() {
        assertThat(passportStanding(entrance, emptyList(), issued).status).isEqualTo(PassportStatus.NONE)
        val stated = passport(issued, LocalDate.of(2031, 2, 28))
        assertThat(passportStanding(entrance, listOf(stated), LocalDate.of(2031, 2, 28)).status).isEqualTo(PassportStatus.VALID)
        assertThat(passportStanding(entrance, listOf(stated), LocalDate.of(2031, 3, 1)).status).isEqualTo(PassportStatus.EXPIRED)
        // a passport that states no validity is valid: no statutory period is read into it
        assertThat(passportStanding(entrance, listOf(passport(issued, null)), LocalDate.of(2060, 1, 1)).status).isEqualTo(PassportStatus.VALID)
        // the latest issued counts: a renewed passport makes the entrance valid again; one not yet issued on the day does not
        val renewed = passport(LocalDate.of(2031, 4, 1), null)
        val after = passportStanding(entrance, listOf(stated, renewed), LocalDate.of(2031, 4, 1))
        assertThat(after.status).isEqualTo(PassportStatus.VALID)
        assertThat(after.current).isEqualTo(renewed.passportId)
        val before = passportStanding(entrance, listOf(stated, renewed), LocalDate.of(2031, 3, 15))
        assertThat(before.status).isEqualTo(PassportStatus.EXPIRED)
        assertThat(before.current).isEqualTo(stated.passportId)
    }

    @Test
    fun `PM-MNT-005 each passport measure becomes a scheduled compliance task with a fund estimate`() {
        val id = UUID.randomUUID()
        val document = UUID.randomUUID()
        val measure = PassportMeasure(2, "Укрепване на козирката над входа", LocalDate.of(2027, 6, 30), 1_250_000, UUID(0, 0))
        val task = measureTask(id, "GA-7", issued, "инж. Тодорова", document, 2, measure)
        assertThat(task.ruleId).isEqualTo("PM-MNT-005")
        assertThat(task.subject).isEqualTo("$id/2")
        assertThat(task.dueOn).isEqualTo(LocalDate.of(2027, 6, 30))   // the passport's own deadline, never a computed one
        assertThat(task.basis).contains("fund estimate 1250000 EUR minor units", "Укрепване на козирката", "decision GA-7", "document $document", "due 2027-06-30")
    }

    @Test
    fun `PM-MNT-005 PM-SYS-008 the standing is published to legal health on the date it asks, ungated, with the validity it states`() {
        val store = mock<PassportStore>()
        val stated = passport(issued, LocalDate.of(2031, 2, 28))
        whenever(store.passports(entrance)).thenReturn(listOf(stated))
        val source = PassportHealthSource(store)
        assertThat(source.standingOn(entrance, LocalDate.of(2026, 2, 28))).isEqualTo(PassportOnDay(LocalDate.of(2026, 2, 28), PassportState.NONE, null))
        assertThat(source.standingOn(entrance, LocalDate.of(2031, 2, 28))).isEqualTo(PassportOnDay(LocalDate.of(2031, 2, 28), PassportState.VALID, LocalDate.of(2031, 2, 28)))
        assertThat(source.standingOn(entrance, LocalDate.of(2031, 3, 1))).isEqualTo(PassportOnDay(LocalDate.of(2031, 3, 1), PassportState.EXPIRED, LocalDate.of(2031, 2, 28)))
    }
}
