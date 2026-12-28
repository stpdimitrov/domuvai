package zues.app.assembly

import zues.kernel.Language
import zues.kernel.assertStatutoryLanguage
import zues.kernel.toSofiaDate
import zues.law.Comparison
import zues.law.Denominator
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
internal fun agendaText(items: List<AgendaItem>): String = items.sortedBy { it.ordinal }.joinToString("\n") { "${it.ordinal}. ${it.words}" }

/** The date and the Sofia hour of an instant, the date through the one shared utility (PM-SYS-004). */
private fun sofiaDateTime(at: Instant): String = "${toSofiaDate(at)} ${at.atZone(SOFIA).toLocalTime()}"

/** The line a decision's stored basis opens with — its result, as the minutes show it (PM-GA-021). */
internal fun resultOf(decision: Decision): String = decision.basis.lines().first().substringAfter(": ")

/** The Bulgarian words a paper prints for the stored codes: a paper shows no code (PM-GA-026). */
// Rule: PM-GA-026
private object Labels {
    fun choice(c: VoteChoice) = when (c) {
        VoteChoice.FOR -> "За"
        VoteChoice.AGAINST -> "Против"
        VoteChoice.ABSTAIN -> "Въздържал се"
    }

    fun channel(code: String) = when (AttendanceChannel.valueOf(code)) {
        AttendanceChannel.IN_PERSON -> "лично"
        AttendanceChannel.VIDEO -> "чрез видеоконферентна връзка"
    }

    fun body(code: String) = when (DecidingBody.valueOf(code)) {
        DecidingBody.GENERAL_ASSEMBLY -> "Общо събрание"
        DecidingBody.ASSOCIATION -> "Сдружение на собствениците"
    }

    fun outcome(code: String) = when (code) {
        "PASSED" -> "прието"
        "NOT_PASSED" -> "неприето"
        else -> error("no label for the outcome $code")
    }

    fun denominator(code: String) = when (Denominator.valueOf(code)) {
        Denominator.TOTAL -> "от всички идеални части"
        Denominator.REPRESENTED -> "от представените идеални части"
    }

    fun comparison(code: String) = when (Comparison.valueOf(code)) {
        Comparison.MORE_THAN -> "повече от"
        Comparison.AT_LEAST -> "най-малко"
    }
}

/** Stands where a name is not given: a paper never falls back to the party's id (PM-GA-026). */
private const val UNNAMED = "(име не е налично)"

private const val RESPONDENT_EXCLUDED = "excluded from both sides"

/** The result of a stored decision in words: the parts voted each way, the majority applied to them and the outcome. */
// Rule: PM-GA-026
// Rule: PM-GA-021
private fun resultInWords(d: Decision): String =
    "представени при гласуването: ${d.represented.percent()} ид.ч.; за: ${d.tallyFor.percent()} ид.ч., против: ${d.tallyAgainst.percent()} ид.ч., въздържали се: ${d.tallyAbstain.percent()} ид.ч.; " +
        "необходимо мнозинство: ${Labels.comparison(d.comparison)} ${d.thresholdPct.percent()}% ${Labels.denominator(d.denominator)}" +
        // the stored basis alone says that the respondent's parts left both sides (PM-VOTE-006); the paper says so too
        (if (RESPONDENT_EXCLUDED in resultOf(d)) ", без идеалните части на лицето, срещу което е гласуването" else "") +
        " — ${Labels.outcome(d.outcome)}"

private fun ballot(item: AgendaItem): String =
    "БЮЛЕТИНА\nТочка ${item.ordinal}. ${item.words}\n" + VoteChoice.entries.joinToString("  ") { "[ ] ${Labels.choice(it)}" }

/** The parties the papers name: each person on the register and each owner their presence brings. */
internal fun namedOnPapers(of: MinutesContent): List<UUID> = of.attendance.flatMap { listOf(it.present.attendance.attendeePartyId) + it.present.brings }

/**
 * Every paper of the assembly from [scheduledAt] — the date and hour the notice states — and the minutes' own dataset
 * [of]. A paper never takes a field of its own: change an item's wording in the dataset once and every paper carries it.
 * [names] are the book's names of [namedOnPapers] as given to this reader; no paper prints a party id.
 * All five are statutory documents, so they are produced in Bulgarian and refused in any other [language].
 */
// Rule: PM-GA-026
// Rule: PM-GA-017
// Rule: PM-SYS-003
fun renderDocuments(scheduledAt: Instant, of: MinutesContent, names: Map<UUID, String>?, language: Language = Language.BG): AssemblyDocuments {
    assertStatutoryLanguage(language)
    fun name(party: UUID) = names?.get(party) ?: UNNAMED
    val items = of.agenda.map { it.item }
    val agenda = agendaText(items)
    val notice = "ПОКАНА\nДата и час: ${sofiaDateTime(scheduledAt)}\nМясто: ${of.place}\nДневен ред:\n$agenda"
    val register = of.attendance.joinToString("\n") { line ->
        val p = line.present
        val attendee = p.attendance.attendeePartyId
        val proxyFor = (p.brings - attendee).map(::name).sorted()
        "${name(attendee)} · ${Labels.channel(p.attendance.channel)} · ${if (p.counted) "отчетен" else "неотчетен"} · ${line.idealParts?.percent() ?: "—"}" +
            if (proxyFor.isEmpty()) "" else " · пълномощник на ${proxyFor.joinToString(", ")}"
    }
    val sheet = "ПРИСЪСТВЕН СПИСЪК\nЗаседание ${of.sessionNo} · ${of.date} · ${of.place}\n$register"
    val decided = of.agenda.mapNotNull { line -> line.decision?.let { line.item to it } }.sortedBy { it.first.ordinal }
    // the protocol records the assembly's decision to hold absentee voting on the item, without which no ballot counts (PM-GA-017)
    fun decisionLine(item: AgendaItem, d: Decision) = "По точка ${item.ordinal}. ${item.words}\nРешение: ${resultInWords(d)}" +
        if (d.absenteeHeld) "\nОбщото събрание реши по точката да се проведе неприсъствено гласуване (чл. 17а ал. 1 ЗУЕС)" else ""
    val protocol = listOf(
        "ПРОТОКОЛ",
        "Заседание ${of.sessionNo} · ${Labels.body(of.decidingBody)}",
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
