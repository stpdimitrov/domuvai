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
    private val posted = PostedNotices(AssemblyReads(Policy(listOf(roles)), clock), assemblies, notices, protocols, decisions, merged, agenda)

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

    @Test
    fun `PM-GA-020 a posted protocol announces the assembly's decisions in agenda order, an absentee merge's outcome in place of the sitting's`() {
        val a = assembly(null)
        whenever(assemblies.findByEntranceIdOrderByScheduledAtDescIdAsc(entrance)).thenReturn(listOf(a))
        val roof = item(a, 1, "Ремонт на покрива")
        val lift = item(a, 2, "Подмяна на асансьора")
        whenever(agenda.findByAssemblyIdOrderByOrdinal(a.id)).thenReturn(listOf(roof, lift))
        val onRoof = decision(a, roof, "PASSED")
        val onLift = decision(a, lift, "PASSED").copy(statedTerm = LocalDate.parse("2027-03-01"))
        whenever(decisions.findByAssemblyId(a.id)).thenReturn(listOf(onLift, onRoof))
        val merge = mock<MergedDecision>().also { whenever(it.outcome).thenReturn("NOT_PASSED") }
        whenever(merged.findBySupersedes(onLift.id)).thenReturn(merge)
        whenever(protocols.findByAssemblyId(a.id)).thenReturn(
            ProtocolPosting(UUID.randomUUID(), entrance, a.id, LocalDate.parse("2026-12-21"), UUID.randomUUID(), "iss", "sub", Instant.now(), place = "таблото"),
        )

        val protocol = posted.of(occupant, entrance).protocols.single()

        assertThat(protocol).isEqualTo(
            PostedProtocol(
                a.id, LocalDate.parse("2026-12-21"), "таблото",
                listOf(
                    AnnouncedDecision(1, "Ремонт на покрива", adopted = true, LocalDate.parse("2026-12-20"), null),
                    AnnouncedDecision(2, "Подмяна на асансьора", adopted = false, LocalDate.parse("2026-12-20"), LocalDate.parse("2027-03-01")),
                ),
            ),
        )
    }

    @Test
    fun `PM-SEC-001 another entrance's notices are refused before anything is read`() {
        assertThatThrownBy { posted.of(occupant, UUID.randomUUID()) }.isInstanceOf(ActRefused::class.java)
        verify(assemblies, never()).findByEntranceIdOrderByScheduledAtDescIdAsc(any())
    }
}
