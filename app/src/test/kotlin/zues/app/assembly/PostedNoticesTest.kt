package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Policy
import zues.app.policy.Role
import zues.app.policy.RoleSource
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/** The posted notices as [PostedNotices] assembles them, on mocked repositories and the real policy (SEC-OCC4). */
class PostedNoticesTest {
    private val entrance = UUID.randomUUID()
    private val occupant = Asking(null, UUID.randomUUID())
    private val clock = Clock.fixed(Instant.parse("2026-12-27T10:00:00Z"), ZoneOffset.UTC)
    private val roles = RoleSource { who, entranceId, _ -> if (who == occupant && entranceId == entrance) setOf(Held(Role.OCC, entrance, setOf(UUID.randomUUID()))) else emptySet() }
    private val assemblies = mock<AssemblyRepository>()
    private val notices = mock<NoticePostingRepository>()
    private val protocols = mock<ProtocolPostingRepository>()
    private val decisions = mock<DecisionRepository>()
    private val merged = mock<MergedDecisionRepository>()
    private val agenda = mock<AgendaItemRepository>()
    private val paper = mock<PaperDecisionRepository>()
    private val paperPostings = mock<PaperProtocolPostingRepository>()
    private val posted = PostedNotices(AssemblyReads(Policy(listOf(roles)), clock), assemblies, notices, protocols, decisions, merged, agenda, paper, paperPostings, RowsOnAggregates(mock()))

    private fun assembly(noticeId: UUID?) = Assembly(
        UUID.randomUUID(), entrance, UUID.randomUUID(), "BM", Instant.parse("2027-01-10T16:00:00Z"), "фоайето", "IN_PERSON",
        if (noticeId == null) "DRAFT" else "OPEN", false, null, noticePostingId = noticeId,
    )

    private fun item(a: Assembly, ordinal: Int, text: String) = AgendaItem(UUID.randomUUID(), entrance, a.id, ordinal, text, "GENERAL", "PM-VOTE-001")

    private fun decision(a: Assembly, item: AgendaItem, outcome: String) = Decision(
        UUID.randomUUID(), entrance, a.id, item.id, 1, "PM-VOTE-001", "REPRESENTED", "MORE_THAN", BigDecimal("50"), BigDecimal("80"),
        BigDecimal("60"), BigDecimal("20"), BigDecimal.ZERO, outcome, "PROVISIONAL", "basis", "f".repeat(64), "law", "engine",
        Instant.parse("2026-12-20T15:00:00Z"), UUID.randomUUID(), "iss", "sub",
    )

    @Test
    fun `PM-GA-004 the invitation on the board is the assembly's notice in force, as it stated date, hour, place and agenda — a voided one is not`() {
        val noticeId = UUID.randomUUID()
        val noticed = assembly(noticeId)
        val voided = assembly(null)                                                         // its notice was voided: a draft again
        whenever(assemblies.findByEntranceIdOrderByScheduledAtDescIdAsc(entrance)).thenReturn(listOf(noticed, voided))
        val act = NoticePosting(
            noticeId, entrance, noticed.id, Instant.parse("2026-12-01T09:00:00Z"), UUID.randomUUID(), UUID.randomUUID(), "3f".repeat(32),
            noticed.scheduledAt, "фоайето", "1. Ремонт на покрива", Instant.parse("2026-12-01T09:05:00Z"),
        )
        whenever(notices.findById(noticeId)).thenReturn(Optional.of(act))

        val view = posted.of(occupant, entrance)

        assertThat(view.invitations).containsExactly(PostedInvitation(noticed.id, act.postedAt, act.statedScheduledAt, "фоайето", "1. Ремонт на покрива"))
        assertThat(view.protocols).isEmpty()
    }

    private fun merge(outcome: String, on: String) = mock<MergedDecision>().also {
        whenever(it.outcome).thenReturn(outcome)
        whenever(it.mergedAt).thenReturn(Instant.parse("${on}T10:00:00Z"))
    }

    @Test
    fun `PM-GA-020 a posted protocol announces the decisions taken by its day in agenda order — none taken after it`() {
        val a = assembly(null)
        whenever(assemblies.findByEntranceIdOrderByScheduledAtDescIdAsc(entrance)).thenReturn(listOf(a))
        val roof = item(a, 1, "Ремонт на покрива")
        val lift = item(a, 2, "Подмяна на асансьора")
        val late = item(a, 3, "Закрито след поставянето")
        whenever(agenda.findByAssemblyIdOrderByOrdinal(a.id)).thenReturn(listOf(roof, lift, late))
        val onRoof = decision(a, roof, "PASSED")
        val onLift = decision(a, lift, "NOT_PASSED").copy(statedTerm = LocalDate.parse("2027-03-01"))
        val after = decision(a, late, "PASSED").copy(decidedAt = Instant.parse("2026-12-22T10:00:00Z"))   // closed the day after the posting
        whenever(decisions.findByAssemblyId(a.id)).thenReturn(listOf(onLift, after, onRoof))
        whenever(protocols.findByAssemblyId(a.id)).thenReturn(
            ProtocolPosting(UUID.randomUUID(), entrance, a.id, LocalDate.parse("2026-12-21"), UUID.randomUUID(), "iss", "sub", Instant.parse("2026-12-21T12:00:00Z"), place = "таблото"),
        )

        assertThat(posted.of(occupant, entrance).protocols.single()).isEqualTo(
            PostedProtocol(
                a.id, null, null, LocalDate.parse("2026-12-21"), "таблото",
                listOf(
                    AnnouncedDecision(1, "Ремонт на покрива", AnnouncedStatus.ADOPTED, LocalDate.parse("2026-12-20"), null),
                    AnnouncedDecision(2, "Подмяна на асансьора", AnnouncedStatus.REJECTED, LocalDate.parse("2026-12-20"), LocalDate.parse("2027-03-01")),
                ),
            ),
        )
    }

    @Test
    fun `PM-VOTE-013 an announced decision awaiting its absentee merge is PROVISIONAL — a merge after the posting sets it, and says it came later`() {
        val a = assembly(null)
        whenever(assemblies.findByEntranceIdOrderByScheduledAtDescIdAsc(entrance)).thenReturn(listOf(a))
        val unmerged = item(a, 1, "Ремонт на покрива")
        val mergedLate = item(a, 2, "Подмяна на асансьора")
        val mergedEarly = item(a, 3, "Боядисване на входа")
        whenever(agenda.findByAssemblyIdOrderByOrdinal(a.id)).thenReturn(listOf(unmerged, mergedLate, mergedEarly))
        val d1 = decision(a, unmerged, "PASSED").copy(absenteeHeld = true)
        val d2 = decision(a, mergedLate, "PASSED").copy(absenteeHeld = true)
        val d3 = decision(a, mergedEarly, "NOT_PASSED").copy(absenteeHeld = true)
        whenever(decisions.findByAssemblyId(a.id)).thenReturn(listOf(d1, d2, d3))
        val turned = merge("NOT_PASSED", "2026-12-28")
        whenever(merged.findBySupersedes(d2.id)).thenReturn(turned)
        val early = merge("PASSED", "2026-12-28")
        whenever(merged.findBySupersedes(d3.id)).thenReturn(early)
        whenever(protocols.findByAssemblyId(a.id)).thenReturn(
            ProtocolPosting(UUID.randomUUID(), entrance, a.id, LocalDate.parse("2027-01-05"), UUID.randomUUID(), "iss", "sub", Instant.parse("2027-01-05T12:00:00Z"), place = "таблото"),
        )
        whenever(merged.findBySupersedes(d3.id)).thenReturn(early)

        val announced = posted.of(occupant, entrance).protocols.single().decisions
        assertThat(announced.map { Triple(it.ordinal, it.status, it.mergedAfterPosting) }).containsExactly(
            Triple(1, AnnouncedStatus.PROVISIONAL, false),
            Triple(2, AnnouncedStatus.REJECTED, false),
            Triple(3, AnnouncedStatus.ADOPTED, false),
        )
        // the same, posted before the merge: the merge's outcome stands, marked as come after the posting
        whenever(protocols.findByAssemblyId(a.id)).thenReturn(
            ProtocolPosting(UUID.randomUUID(), entrance, a.id, LocalDate.parse("2026-12-21"), UUID.randomUUID(), "iss", "sub", Instant.parse("2026-12-21T12:00:00Z"), place = "таблото"),
        )
        assertThat(posted.of(occupant, entrance).protocols.single().decisions.map { it.status to it.mergedAfterPosting }).containsExactly(
            AnnouncedStatus.PROVISIONAL to false, AnnouncedStatus.REJECTED to true, AnnouncedStatus.ADOPTED to true,
        )
    }

    @Test
    fun `PM-GA-020 a paper decision's posted protocol is on the board as its latest correction stands — the corrected record is not`() {
        whenever(assemblies.findByEntranceIdOrderByScheduledAtDescIdAsc(entrance)).thenReturn(emptyList())
        fun record(text: String, supersedes: UUID? = null) = PaperDecision(
            UUID.randomUUID(), entrance, text, LocalDate.parse("2024-05-10"), "Протокол 3/2024", "шкафът", "Иван Петров", "basis", "f".repeat(64),
            "law", "engine", null, null, Instant.parse("2026-11-01T10:00:00Z"), supersedes = supersedes, statedTerm = LocalDate.parse("2024-06-30"),
        )
        val wrong = record("Ремонт на покрива за 1000 лв.")
        val right = record("Ремонт на покрива за 10000 лв.", supersedes = wrong.id)
        whenever(paper.findByEntranceIdOrderByProtocolDateDescRecordedAtDesc(entrance)).thenReturn(listOf(right, wrong))
        fun postingOf(d: PaperDecision, on: String) =
            PaperProtocolPosting(UUID.randomUUID(), entrance, d.id, LocalDate.parse(on), "таблото", UUID.randomUUID(), "iss", "sub", Instant.parse("2026-11-02T10:00:00Z"), UUID.randomUUID())
        whenever(paperPostings.findByPaperDecisionId(wrong.id)).thenReturn(postingOf(wrong, "2026-11-01"))
        whenever(paperPostings.findByPaperDecisionId(right.id)).thenReturn(postingOf(right, "2026-11-02"))

        assertThat(posted.of(occupant, entrance).protocols).containsExactly(
            PostedProtocol(
                null, right.id, "Протокол 3/2024", LocalDate.parse("2026-11-02"), "таблото",
                listOf(AnnouncedDecision(1, "Ремонт на покрива за 10000 лв.", AnnouncedStatus.ADOPTED, LocalDate.parse("2024-05-10"), LocalDate.parse("2024-06-30"))),
            ),
        )
    }

    @Test
    fun `PM-SEC-001 another entrance's notices are refused before anything is read`() {
        assertThatThrownBy { posted.of(occupant, UUID.randomUUID()) }.isInstanceOf(ActRefused::class.java)
        verify(assemblies, never()).findByEntranceIdOrderByScheduledAtDescIdAsc(any())
    }
}
