package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.time.LocalDate
import java.util.UUID

class BookExtractTest {

    private val day = LocalDate.parse("2026-03-01")
    private val entranceId = UUID.randomUUID()

    private fun unit(designation: String, owner: String) = BookUnitEntry(
        unitId = UUID.randomUUID(), designation = designation, builtAreaM2 = "64.50", idealParts = "12.5000",
        parties = listOf(BookParty(UUID.randomUUID(), owner, "OWN", "1"), BookParty(UUID.randomUUID(), "Петя Ползва", "USR", "1")),
        householdCount = 1,
        household = listOf(BookMember(UUID.randomUUID(), null, "Мария Член", false, day, null)),
        nonUse = listOf(BookNonUse(day, day.plusDays(9))),
        complete = true,
        ownerUserRights = listOf(BookOwnerUserRights(UUID.randomUUID(), day, UUID.randomUUID(), owner, UUID.randomUUID(), "Петя Ползва", "паркомясто", "Д-1")),
        temporaryOccupants = listOf(BookTemporaryOccupant(UUID.randomUUID(), "Гост Временен", day, day.plusDays(3))),
    )

    private fun extract(vararg units: BookUnitEntry) = BookExtract.csv(CondominiumBook(entranceId, day, units.toList(), true), "Вход А")

    @Test
    fun `PM-BOOK-001 interim extract carries the not-approved title and the statute's fields - the approved layout is not built`() {
        val csv = extract(unit("Ап. 1", "Иван Собственик"))
        assertThat(csv).startsWith("\uFEFF\"Книга на етажната собственост — извлечение (не е утвърденият образец)\"\r\n")
        val lines = csv.split("\r\n")
        assertThat(lines[1]).isEqualTo("\"Вход\";\"Вход А\";\"$entranceId\"")
        assertThat(lines[2]).isEqualTo("\"Към дата\";\"2026-03-01\"")
        assertThat(lines[3]).isEqualTo("\"${BookExtract.LEFT_OUT}\"")
        assertThat(lines[4]).isEqualTo(
            "\"Самостоятелен обект\";\"Застроена площ (кв. м)\";\"Идеални части (%)\";\"Собственици\";\"Ползватели\";" +
                "\"Членове на домакинството\";\"Периоди на неползване\";\"Временно пребиваващи\";\"Договорени права между собственик и ползвател\"",
        )
        assertThat(lines[5]).isEqualTo(
            "\"Ап. 1\";\"64.50\";\"12.5000\";\"Иван Собственик (дял 1)\";\"Петя Ползва (дял 1)\";\"Мария Член (от 2026-03-01)\";" +
                "\"2026-03-01 – 2026-03-10\";\"Гост Временен (2026-03-01 – 2026-03-04)\";\"2026-03-01, Иван Собственик – Петя Ползва: паркомясто (документ: Д-1)\"",
        )
    }

    @Test
    fun `PM-BOOK-001 what was typed stays text — a quote is doubled and a formula is not run`() {
        val csv = extract(unit("=HYPERLINK(\"x\")", "Ана \"Аня\""))
        assertThat(csv).contains("\"'=HYPERLINK(\"\"x\"\")\"", "Ана \"\"Аня\"\" (дял 1)")
    }

    @ParameterizedTest
    @ValueSource(strings = ["=", "+", "-", "@", "\t", "\r"])
    fun `PM-BOOK-001 a value starting with a formula trigger is kept as text`(trigger: String) {
        assertThat(extract(unit("${trigger}1", "Иван"))).contains("\r\n\"'${trigger}1\";")
    }

    @ParameterizedTest
    @ValueSource(strings = ["=", "+", "-", "@"])
    fun `PM-BOOK-001 a formula trigger after a comma or a tab is kept as text`(trigger: String) {
        assertThat(extract(unit("а,${trigger}1", "Иван"))).contains("\"а,'${trigger}1\"")
        assertThat(extract(unit("а\t ${trigger}1", "Иван"))).contains("\"а\t '${trigger}1\"")
    }
}
