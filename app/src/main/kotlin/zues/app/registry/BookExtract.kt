package zues.app.registry

/**
 * An archival extract of the book as CSV (PM-BOOK-001). It is NOT the ministry-approved layout, which we do not have
 * (docs/legal/assumptions-2026-12-30.md §A6 — our assumption), and its first line says so. The columns are the fields
 * чл. 7 ал. 2 lists, in the order PM-BOOK-002 gives them; it carries nothing the book read does not (PM-BOOK-011).
 * UTF-8 with a BOM, so Excel reads the Cyrillic; `;` between cells, which a Bulgarian Excel splits on.
 */
object BookExtract {
    const val TITLE = "Книга на етажната собственост — извлечение (не е утвърденият образец)"

    const val LEFT_OUT = "Не включва: отбелязването за дете под 6 години и животните (отделен раздел на книгата)"

    /** Where a reader splitting on a comma, a tab or a line break would start a new cell with a formula. */
    private val FORMULA_INSIDE = Regex("""([,\t\r\n] *)(?=[=+\-@])""")

    val COLUMNS = listOf(
        "Самостоятелен обект", "Застроена площ (кв. м)", "Идеални части (%)", "Собственици", "Ползватели",
        "Членове на домакинството", "Периоди на неползване", "Временно пребиваващи", "Договорени права между собственик и ползвател",
    )

    // Rule: PM-BOOK-001, PM-BOOK-002
    fun csv(book: CondominiumBook, entranceLabel: String): String {
        val lines = listOf(
            listOf(TITLE),
            listOf("Вход", entranceLabel, book.entranceId.toString()),
            listOf("Към дата", book.asOf.toString()),
            // Rule: PM-BOOK-005 — the animals are not in the extract, and it says so
            listOf(LEFT_OUT),
            COLUMNS,
        ) + book.units.sortedWith(compareBy({ it.designation }, { it.unitId.toString() })).map(::row)
        return "\uFEFF" + lines.joinToString("") { line -> line.joinToString(";", postfix = "\r\n", transform = ::cell) }
    }

    private fun row(unit: BookUnitEntry) = listOf(
        unit.designation,
        unit.builtAreaM2.orEmpty(),
        unit.idealParts,
        holders(unit, TitleRole.OWN),
        holders(unit, TitleRole.USR),
        unit.household.joinToString("; ") { "${it.name ?: "(без вписано име)"} (от ${it.from}${it.to?.let { to -> " до $to" }.orEmpty()})" },
        unit.nonUse.sortedBy { it.from }.joinToString("; ") { "${it.from} – ${it.to}" },
        unit.temporaryOccupants.joinToString("; ") { "${it.displayName ?: "(без вписано име)"} (${it.from} – ${it.to})" },
        unit.ownerUserRights.joinToString("; ") {
            "${it.agreedOn}, ${it.ownerName.orEmpty()} – ${it.userName.orEmpty()}: ${it.terms}${it.documentRef?.let { ref -> " (документ: $ref)" }.orEmpty()}"
        },
    )

    private fun holders(unit: BookUnitEntry, role: TitleRole) =
        unit.parties.filter { it.role == role.name }.joinToString("; ") { "${it.name} (дял ${it.share})" }

    /** Always quoted. A value a spreadsheet would run as a formula — names and terms are typed by people — is kept as text. */
    private fun cell(value: String): String {
        val safe = value.replace(FORMULA_INSIDE, "$1'")
        val text = if (safe.isNotEmpty() && safe.first() in "=+-@\t\r\n") "'$safe" else safe
        return "\"" + text.replace("\"", "\"\"") + "\""
    }
}
