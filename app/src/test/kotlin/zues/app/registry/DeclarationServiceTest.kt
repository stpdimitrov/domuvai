package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.law.constantOn
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * Book declarations with the repositories mocked — no Spring, no database. Proves who owes a
 * declaration as of a date (PM-BOOK-003) — the statutory window through the one deadline utility,
 * so a deadline on a weekend rolls to the next working day — and that a filing records the system's
 * date and the template in force (PM-BOOK-004). The table itself is proved by BookPersistenceIT.
 */
class DeclarationServiceTest {

    private val aggregates: JdbcAggregateTemplate = mock()
    private val declarations: BookDeclarationRepository = mock()
    private val decisions: BookDeclarationDecisionRepository = mock()
    private val units: PropertyUnitRepository = mock()
    private val titles: TitleRepository = mock()
    private val parties: PartyRepository = mock()
    private val clock = Clock.fixed(Instant.parse("2026-06-10T09:00:00Z"), ZoneOffset.UTC)
    private val service = DeclarationService(aggregates, declarations, decisions, units, titles, parties, clock)

    private val entranceId = UUID.randomUUID()
    private val unit = PropertyUnit(UUID.randomUUID(), entranceId, "ап. 1", "FLAT", null, BigDecimal("100.0000"), false)
    private val owner = Party(UUID.randomUUID(), "Мария Георгиева", null, null)

    private fun owns(from: String) =
        Title(UUID.randomUUID(), entranceId, unit.id, owner.id, "OWN", BigDecimal.ONE, LocalDate.parse(from), null)

    private fun filed(on: String) =
        BookDeclaration(UUID.randomUUID(), entranceId, unit.id, owner.id, "ACQUISITION", LocalDate.parse(on), "ministry-template-1")

    private fun pendingFiled(on: String) = filed(on).copy(awaitsApproval = true)

    private fun answered(declaration: BookDeclaration, outcome: String, on: String) = BookDeclarationDecision(
        UUID.randomUUID(), entranceId, declaration.id, outcome, "проверена", LocalDate.parse(on), Instant.parse("${on}T09:00:00Z"), UUID.randomUUID(),
    )

    private fun holding(title: Title, vararg filings: BookDeclaration) {
        whenever(titles.findByEntranceId(entranceId)).thenReturn(listOf(title))
        whenever(declarations.findByEntranceId(entranceId)).thenReturn(filings.toList())
        whenever(units.findByEntranceId(entranceId)).thenReturn(listOf(unit))
        whenever(parties.findAllById(any())).thenReturn(listOf(owner))
    }

    private fun overdueOn(day: String) = service.overdue(entranceId, LocalDate.parse(day))

    @Test
    fun `PM-BOOK-003 day 16 without a declaration is overdue when day 15 is a working day`() {
        holding(owns("2026-06-01"))                            // acquired Monday 1 June; day 15 is Tuesday 16 June
        assertThat(overdueOn("2026-06-16")).isEmpty()          // the last day to file
        val owed = overdueOn("2026-06-17").single()            // day 16
        assertThat(owed.partyName).isEqualTo("Мария Георгиева")
        assertThat(owed.designation).isEqualTo("ап. 1")
        assertThat(owed.dueOn).isEqualTo(LocalDate.parse("2026-06-16"))
    }

    @Test
    fun `PM-BOOK-003 a deadline that lands on a weekend rolls to the next working day`() {
        holding(owns("2026-05-01"))                            // day 15 is Saturday 16 May
        assertThat(overdueOn("2026-05-17")).isEmpty()          // day 16 is a Sunday: the deadline rolled on
        assertThat(overdueOn("2026-05-18")).isEmpty()          // Monday 18 May — still in time
        assertThat(overdueOn("2026-05-19").single().dueOn).isEqualTo(LocalDate.parse("2026-05-18"))
    }

    @Test
    fun `PM-BOOK-003 only a declaration filed between acquisition and the date asked clears it`() {
        holding(owns("2026-06-01"), filed("2026-05-20"))       // filed before this title was acquired
        assertThat(overdueOn("2026-06-17")).hasSize(1)

        holding(owns("2026-06-01"), filed("2026-06-20"))       // filed late
        assertThat(overdueOn("2026-06-17")).hasSize(1)         // on the 17th it was still owed — history holds
        assertThat(overdueOn("2026-06-21")).isEmpty()          // once filed, it is filed
    }

    @Test
    fun `PM-BOOK-004 a declaration records the system's filing day and the template in force that day`() {
        whenever(units.findById(unit.id)).thenReturn(Optional.of(unit))
        whenever(parties.existsById(owner.id)).thenReturn(true)
        whenever(aggregates.insert(any<BookDeclaration>())).thenAnswer { it.arguments[0] }

        val declaration = service.file(entranceId, unit.id, owner.id, "ACQUISITION")

        assertThat(declaration.filedOn).isEqualTo(LocalDate.parse("2026-06-10"))    // the system's date, not the caller's
        assertThat(declaration.templateVersion).isEqualTo(constantOn("BOOK_DECLARATION_TEMPLATE", "2026-06-10").value)
    }

    @Test
    fun `PM-SYS-004 a filing just after midnight in Sofia is dated the Sofia day, not the UTC one`() {
        val lateNight = DeclarationService(
            aggregates, declarations, decisions, units, titles, parties, Clock.fixed(Instant.parse("2026-06-16T21:30:00Z"), ZoneOffset.UTC),
        )                                                       // 00:30 on 17 June in Sofia (UTC+3 in summer)
        whenever(units.findById(unit.id)).thenReturn(Optional.of(unit))
        whenever(parties.existsById(owner.id)).thenReturn(true)
        whenever(aggregates.insert(any<BookDeclaration>())).thenAnswer { it.arguments[0] }

        assertThat(lateNight.file(entranceId, unit.id, owner.id, "ACQUISITION").filedOn).isEqualTo(LocalDate.parse("2026-06-17"))
    }

    @Test
    fun `an unknown kind is refused, and a unit of another entrance is not found`() {
        whenever(units.findById(unit.id)).thenReturn(Optional.of(unit))
        whenever(parties.existsById(owner.id)).thenReturn(true)
        assertThatThrownBy { service.file(entranceId, unit.id, owner.id, "WHIM") }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { service.file(UUID.randomUUID(), unit.id, owner.id, "ACQUISITION") }
            .isInstanceOf(NoSuchElementException::class.java)
    }

    @Test
    fun `PM-BOOK-009 a declaration awaiting approval does not clear the deadline — the holder is listed as pending until it is approved`() {
        val pending = pendingFiled("2026-06-05")
        holding(owns("2026-06-01"), pending)
        whenever(decisions.findByEntranceId(entranceId)).thenReturn(emptyList())
        assertThat(overdueOn("2026-06-17").single().pending).isTrue()                 // day 16: filed in time, not yet entered

        whenever(decisions.findByEntranceId(entranceId)).thenReturn(listOf(answered(pending, "APPROVED", "2026-06-18")))
        assertThat(overdueOn("2026-06-17").single().pending).isTrue()                 // the approval after the 17th does not rewrite it
        assertThat(overdueOn("2026-06-18")).isEmpty()                                 // approved: it counts, on its filing date

        whenever(decisions.findByEntranceId(entranceId)).thenReturn(listOf(answered(pending, "REJECTED", "2026-06-18")))
        assertThat(overdueOn("2026-06-18").single().pending).isFalse()                // rejected: owed, and nothing pending
    }

    @Test
    fun `PM-BOOK-009 the manager's answer is a decision of its own, with a reason, given once and only to a pending declaration`() {
        val pending = pendingFiled("2026-06-05")
        val manager = UUID.randomUUID()
        whenever(declarations.findById(pending.id)).thenReturn(Optional.of(pending))
        whenever(decisions.findByEntranceId(entranceId)).thenReturn(emptyList())
        whenever(aggregates.insert(any<BookDeclarationDecision>())).thenAnswer { it.arguments[0] }

        val view = service.decide(entranceId, pending.id, "APPROVED", "  данните съвпадат с нотариалния акт ", manager)

        assertThat(view.state).isEqualTo("APPROVED")
        assertThat(view.decidedBy).isEqualTo(manager)
        assertThat(view.decidedOn).isEqualTo(LocalDate.parse("2026-06-10"))
        assertThat(view.reason).isEqualTo("данните съвпадат с нотариалния акт")
        verify(aggregates).insert(any<BookDeclarationDecision>())
        verify(aggregates, never()).update(any<BookDeclaration>())                    // the filed declaration is not touched

        assertThatThrownBy { service.decide(entranceId, pending.id, "APPROVED", "  ", manager) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { service.decide(entranceId, pending.id, "MAYBE", "защо", manager) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { service.decide(UUID.randomUUID(), pending.id, "APPROVED", "защо", manager) }.isInstanceOf(NoSuchElementException::class.java)

        whenever(decisions.findByEntranceId(entranceId)).thenReturn(listOf(answered(pending, "APPROVED", "2026-06-10")))
        assertThatThrownBy { service.decide(entranceId, pending.id, "REJECTED", "защо", manager) }.isInstanceOf(IllegalStateException::class.java)

        val entered = filed("2026-06-05")                                              // filed by the manager: nothing to approve
        whenever(declarations.findById(entered.id)).thenReturn(Optional.of(entered))
        assertThatThrownBy { service.decide(entranceId, entered.id, "APPROVED", "защо", manager) }.isInstanceOf(IllegalStateException::class.java)
    }

    @Test
    fun `PM-BOOK-003 the published read lists what is owed by ids, and the day it came to be filed`() {
        val title = owns("2026-06-01")
        holding(title)
        val on = LocalDate.parse("2026-06-30")
        assertThat(service.owed(entranceId, on)).containsExactly(OwedDeclaration(unit.id, owner.id, title.validFrom, LocalDate.parse("2026-06-16"), false))
        assertThat(service.filedSince(entranceId, unit.id, owner.id, title.validFrom, on)).isNull()

        val late = pendingFiled("2026-06-20")
        holding(title, late)
        assertThat(service.owed(entranceId, on).single().pending).isTrue()
        assertThat(service.filedSince(entranceId, unit.id, owner.id, title.validFrom, on)).isNull()       // PM-BOOK-009: not yet approved

        whenever(decisions.findByEntranceId(entranceId)).thenReturn(listOf(answered(late, "APPROVED", "2026-06-25")))
        assertThat(service.owed(entranceId, on)).isEmpty()
        assertThat(service.filedSince(entranceId, unit.id, owner.id, title.validFrom, on)).isEqualTo(LocalDate.parse("2026-06-25"))
    }
}
