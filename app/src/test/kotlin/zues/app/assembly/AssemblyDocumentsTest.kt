package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.core.type.filter.AnnotationTypeFilter
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import zues.kernel.Language
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/** The five papers of an assembly, each rendered from the one dataset (PM-GA-026). */
class AssemblyDocumentsTest {

    private val entranceId = UUID.randomUUID()
    private val assemblyId = UUID.randomUUID()
    private val at = Instant.parse("2026-11-20T16:00:00Z")                                          // 18:00 on 20 November in Sofia
    private val owner = UUID.randomUUID()

    private fun item(n: Int, text: String) = AgendaItem(UUID.randomUUID(), entranceId, assemblyId, n, text, "ORDINARY", "ORDINARY@2009-05-01")
    private val first = item(1, "Отчет на управителя")
    private val second = item(2, "Ремонт на покрива")

    private fun decided(of: AgendaItem) = Decision(
        UUID.randomUUID(), entranceId, assemblyId, of.id, 1, of.majorityRuleId, "REPRESENTED", "MORE_THAN", BigDecimal("50"), BigDecimal("60"), BigDecimal("40"),
        BigDecimal("15"), BigDecimal("5"), "PASSED", "PROVISIONAL", "item ${of.ordinal} at sitting 1: FOR 66.67% — PASSED\nmore", "hash", "v1.3", "engine", at, owner, "issuer", "subject",
    )

    private val line = Present(Attendance(UUID.randomUUID(), entranceId, assemblyId, 1, owner, "IN_PERSON", owner, "issuer", "subject", at), null, setOf(owner))

    private fun dataset(vararg items: AgendaItem) = MinutesContent(
        1, "2026-11-20", "фоайето", BigDecimal("60"), listOf(MinutesAttendance(line, BigDecimal("60"))),
        items.map { MinutesItem(it, if (it.ordinal == 1) decided(it) else null) }, scheduledAt = at,
    )

    private fun agendaOf(paper: String) = paper.substringAfter("Дневен ред:\n").lines().takeWhile { Regex("^\\d+\\. ").containsMatchIn(it) }.joinToString("\n")

    @Test
    fun `PM-GA-026 zero re-keying between notice and protocol`() {
        val papers = renderDocuments(at, dataset(first, second), mapOf(owner to "Ана Колева"))
        assertThat(papers.notice).contains("Дата и час: 2026-11-20 18:00", "Място: фоайето")
        assertThat(agendaOf(papers.protocol)).isEqualTo(agendaOf(papers.notice)).isEqualTo("1. Отчет на управителя\n2. Ремонт на покрива")
        assertThat(agendaOf(papers.notice)).isEqualTo(agendaText(listOf(second, first)))                 // what the notice's posting act keeps
        assertThat(papers.attendanceSheet).contains("Ана Колева · лично · отчетен · 60")
        assertThat(papers.protocol).contains("Ана Колева · лично · отчетен · 60", "Представени идеални части: 60", "Общо събрание", result)
        assertThat(papers.ballots.map { it.agendaItemId }).containsExactly(first.id, second.id)
        assertThat(papers.ballots[1].text).contains("Точка 2. Ремонт на покрива", "[ ] За", "[ ] Против", "[ ] Въздържал се")
        assertThat(papers.extracts.map { it.agendaItemId }).containsExactly(first.id)                   // the open item has no extract yet
        assertThat(papers.extracts[0].text).contains("По точка 1. Отчет на управителя", result)
        for (paper in listOf(papers.attendanceSheet, papers.protocol, papers.extracts[0].text, papers.ballots[0].text)) {
            assertThat(paper).doesNotContain("$owner", "IN_PERSON", "PASSED", "FOR", "GENERAL_ASSEMBLY")
        }
    }

    private val result = "Решение: представени при гласуването: 60 ид.ч.; за: 40 ид.ч., против: 15 ид.ч., въздържали се: 5 ид.ч.; необходимо мнозинство: повече от 50% от представените идеални части — прието"

    @Test
    fun `PM-GA-026 a decision without the respondent's parts says so, and one that fails is неприето`() {
        val expelled = decided(first).copy(outcome = "NOT_PASSED", basis = "item at sitting 1: FOR 1% of total, the respondent's 10% excluded from both sides (PM-VOTE-006); NOT PASSED")
        val of = dataset(first).let { it.copy(agenda = listOf(it.agenda[0].copy(decision = expelled))) }
        assertThat(renderDocuments(at, of, null).protocol).contains("без идеалните части на лицето, срещу което е гласуването — неприето")
    }

    @Test
    fun `PM-GA-026 a representative's line names whom they represent, by video, and a name not given is never an id`() {
        val absent = UUID.randomUUID()
        val remote = line.copy(attendance = line.attendance.copy(channel = "VIDEO"), brings = setOf(owner, absent))
        val of = dataset(first).copy(attendance = listOf(MinutesAttendance(remote, null)))
        assertThat(namedOnPapers(of)).contains(owner, absent)
        assertThat(renderDocuments(at, of, mapOf(owner to "Ана Колева", absent to "Борис Недев")).attendanceSheet)
            .contains("Ана Колева · чрез видеоконферентна връзка · неотчетен · — · пълномощник на Борис Недев")
        assertThat(renderDocuments(at, of, null).protocol).contains("(име не е налично)").doesNotContain("$owner", "$absent")
    }

    @Test
    fun `PM-GA-026 an item's wording changed once in the dataset is the wording of every paper`() {
        val reworded = second.copy(text = "Ремонт на покрива и улуците")
        val papers = renderDocuments(at, dataset(first, reworded).let { m -> m.copy(agenda = m.agenda.map { if (it.item.id == reworded.id) it.copy(decision = decided(reworded)) else it }) }, null)
        for (paper in listOf(papers.notice, papers.protocol, papers.ballots[1].text, papers.extracts[1].text)) {
            assertThat(paper).contains("2. Ремонт на покрива и улуците")
            assertThat(paper.lines()).noneMatch { it.endsWith("Ремонт на покрива") }
        }
    }

    @Test
    fun `PM-GA-026 no endpoint accepts agenda text for the protocol or the minutes separately`() {
        val scan = ClassPathScanningCandidateComponentProvider(false).apply { addIncludeFilter(AnnotationTypeFilter(RestController::class.java)) }
        val controllers = scan.findCandidateComponents("zues.app.assembly").map { Class.forName(it.beanClassName) }
            .filter { c -> AnnotatedElementUtils.findMergedAnnotation(c, RequestMapping::class.java)?.path.orEmpty().any { "protocol" in it || "minutes" in it } }
        assertThat(controllers).contains(MinutesController::class.java, ProtocolPostingController::class.java, PaperProtocolPostingController::class.java)
        val bodies = controllers.flatMap { c -> c.declaredMethods.flatMap { m -> m.parameters.filter { it.isAnnotationPresent(RequestBody::class.java) }.map { it.type } } }
        assertThat(bodies).isNotEmpty
        for (body in bodies) {
            assertThat(body.declaredFields.map { it.name.lowercase() }).noneMatch { "agenda" in it || "text" in it || "item" in it }
        }
    }

    @Test
    fun `PM-SYS-003 the five assembly papers are refused in any language but Bulgarian`() {
        assertThatThrownBy { renderDocuments(at, dataset(first, second), null, Language.EN) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-SYS-003")
    }

    @Test
    fun `PM-SYS-003 the notice, attendance sheet, ballot, protocol and extract are produced in Bulgarian`() {
        val absentee = dataset(first, second).let { m -> m.copy(agenda = m.agenda.map { it.copy(decision = it.decision?.copy(absenteeHeld = true)) }) }
        val papers = renderDocuments(at, absentee, mapOf(owner to "Ана Колева"))
        // every word the producer writes: the data given above is Bulgarian, so no Latin letter may appear in any paper
        val all = listOf(papers.notice, papers.attendanceSheet, papers.protocol) + (papers.ballots + papers.extracts).map { it.text }
        assertThat(all).hasSize(6).allSatisfy { assertThat(it).doesNotContainPattern("[A-Za-z]") }
        assertThat(all.map { it.lineSequence().first() }.distinct())
            .containsExactly("ПОКАНА", "ПРИСЪСТВЕН СПИСЪК", "ПРОТОКОЛ", "БЮЛЕТИНА", "ИЗВЛЕЧЕНИЕ ОТ ПРОТОКОЛ")
    }
}
