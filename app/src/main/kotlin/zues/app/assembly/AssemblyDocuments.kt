package zues.app.assembly

import zues.kernel.toSofiaDate
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * The five papers of an assembly — notice, attendance sheet, ballot, protocol, decision extract — each a rendering of
 * one stored dataset (Rule: PM-GA-026): the assembly's date and place, its agenda items, the sitting's register with the
 * ideal parts each line brought, and the decision stored as each item closed. Nothing in any of them is typed twice: the
 * protocol's agenda is the notice's agenda, byte for byte, because both are [agendaText] of the same items.
 */
data class AssemblyDocuments(
    val notice: String,
    val attendanceSheet: String,
    /** One per item of the agenda, in its order. */
    val ballots: List<ItemDocument>,
    val protocol: String,
    /** One per item the sitting decided, in the agenda's order; none for an item still open. */
    val extracts: List<ItemDocument>,
)

/** A paper about one item of the agenda. */
data class ItemDocument(val agendaItemId: UUID, val ordinal: Int, val text: String)

private val SOFIA: ZoneId = ZoneId.of("Europe/Sofia")

/** The agenda as every paper states it — the notice's posting act keeps exactly this (PM-GA-006), the protocol repeats it. */
// Rule: PM-GA-026
internal fun agendaText(items: List<AgendaItem>): String = items.sortedBy { it.ordinal }.joinToString("\n") { "${it.ordinal}. ${it.text}" }

/** The date and the Sofia hour of an instant, the date through the one shared utility (PM-SYS-004). */
private fun sofiaDateTime(at: Instant): String = "${toSofiaDate(at)} ${at.atZone(SOFIA).toLocalTime()}"

/** The line a decision's stored basis opens with — its result, as the minutes show it (PM-GA-021). */
internal fun resultOf(decision: Decision): String = decision.basis.lines().first().substringAfter(": ")

private fun ballot(item: AgendaItem): String =
    "БЮЛЕТИНА\nТочка ${item.ordinal}. ${item.text}\n" + VoteChoice.entries.joinToString("  ") { "[ ] ${it.name}" }

/**
 * Every paper of the assembly from [scheduledAt] — the date and hour the notice states — and the minutes' own dataset
 * [of]. A paper never takes a field of its own: change an item's wording in the dataset once and every paper carries it.
 */
// Rule: PM-GA-026
fun renderDocuments(scheduledAt: Instant, of: MinutesContent): AssemblyDocuments {
    val items = of.agenda.map { it.item }
    val agenda = agendaText(items)
    val notice = "ПОКАНА\nДата и час: ${sofiaDateTime(scheduledAt)}\nМясто: ${of.place}\nДневен ред:\n$agenda"
    val register = of.attendance.joinToString("\n") { line ->
        val p = line.present
        "${p.attendance.attendeePartyId} · ${p.attendance.channel} · ${if (p.counted) "отчетен" else "неотчетен"} · ${line.idealParts?.percent() ?: "—"}"
    }
    val sheet = "ПРИСЪСТВЕН СПИСЪК\nЗаседание ${of.sessionNo} · ${of.date} · ${of.place}\n$register"
    val decided = of.agenda.mapNotNull { line -> line.decision?.let { line.item to it } }.sortedBy { it.first.ordinal }
    fun decisionLine(item: AgendaItem, d: Decision) = "По точка ${item.ordinal}. ${item.text}\nРешение: ${resultOf(d)} (${d.outcome})"
    val protocol = listOf(
        "ПРОТОКОЛ",
        "Заседание ${of.sessionNo} · ${of.decidingBody}",
        "Дата: ${of.date}",
        "Място: ${of.place}",
        "Представени идеални части: ${of.representedPct?.percent() ?: "—"}",
        "Дневен ред:\n$agenda",
        "Присъствали:\n$register",
        "Решения:\n" + decided.joinToString("\n") { (item, d) -> decisionLine(item, d) },
    ).joinToString("\n")
    val extracts = decided.map { (item, d) ->
        ItemDocument(item.id, item.ordinal, "ИЗВЛЕЧЕНИЕ ОТ ПРОТОКОЛ\nЗаседание ${of.sessionNo} · ${of.date} · ${of.place}\n${decisionLine(item, d)}")
    }
    return AssemblyDocuments(notice, sheet, items.sortedBy { it.ordinal }.map { ItemDocument(it.id, it.ordinal, ballot(it)) }, protocol, extracts)
}
