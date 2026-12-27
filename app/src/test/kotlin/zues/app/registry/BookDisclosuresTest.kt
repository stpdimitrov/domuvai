package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Role
import zues.app.policy.RoleSource
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * The book disclosed to the Ministry of Interior only on a recorded lawful request (PM-SEC-003), with the repositories
 * mocked and the real policy — no Spring, no database. The record is written before the extract is assembled, the
 * extract holds the units the record names and no other, a request missing a field stores nothing, and only the
 * manager and the board disclose, while the controller reads the list too.
 */
class BookDisclosuresTest {

    private val book: BookService = mock()
    private val entrances: EntranceRepository = mock()
    private val units: PropertyUnitRepository = mock()
    private val repository: BookDisclosureRepository = mock()
    private val aggregates: JdbcAggregateTemplate = mock()
    // 00:30 on 4 December in Sofia; still 3 December in UTC
    private val now = Instant.parse("2026-12-03T22:30:00Z")
    private val today = LocalDate.parse("2026-12-04")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private val entranceId = UUID.randomUUID()
    private val flat1 = UUID.randomUUID()
    private val flat2 = UUID.randomUUID()
    private val holdings = mutableMapOf<UUID, Role>()
    private val policy = Policy(listOf(RoleSource { who, entrance, _ -> holdings[who.party]?.let { setOf(Held(it, entrance, setOf(flat1))) }.orEmpty() }))
    private val access = BookAccessService(book, entrances, mock(), mock(), aggregates, policy, clock)
    private val service = BookDisclosures(access, book, units, repository, policy, clock)

    private fun person(role: Role?) = Asking(Login("https://id.example.test/realms/domuvai", UUID.randomUUID().toString()), UUID.randomUUID()).also { if (role != null) holdings[it.party!!] = role }
    private val manager = person(Role.BM)
    private val board = person(Role.MB)
    private val controller = person(Role.CTL)
    private val owner = person(Role.OWN)
    private val occupant = person(null)

    private fun entry(unit: UUID, designation: String) = BookUnitEntry(unit, designation, null, "50.0000", listOf(BookParty(UUID.randomUUID(), "Иван Петров", "OWN", "1")), 0, emptyList(), emptyList(), complete = true)
    private val theBook = CondominiumBook(entranceId, today, listOf(entry(flat1, "ап. 1"), entry(flat2, "ап. 2")), complete = true)

    private fun request(
        legalBasis: String? = "чл. 7, ал. 4 ЗУЕС",
        officerName: String? = "инсп. Георги Георгиев",
        allUnits: Boolean? = false,
        unitIds: List<UUID>? = listOf(flat1),
    ) = DisclosureRequest("МВР — 03 РУ София", officerName, "разузнавач", legalBasis, "рег. № 1234", today.minusDays(3), allUnits, unitIds)

    private val written = mutableListOf<Any>()

    @BeforeEach
    fun registered() {
        whenever(entrances.existsById(entranceId)).thenReturn(true)
        whenever(units.findByEntranceId(entranceId)).thenReturn(
            listOf(flat1, flat2).map { PropertyUnit(it, entranceId, "ап.", "APARTMENT", null, BigDecimal("50.0000"), separateEntrance = false) },
        )
        whenever(book.forEntrance(entranceId, today)).thenReturn(theBook)
        whenever(aggregates.insert(any<Any>())).thenAnswer { it.arguments[0].also { row -> written += row } }
        whenever(repository.insert(any())).thenAnswer { (it.arguments[0] as BookDisclosureRow).also { row -> written += row } }
    }

    @Test
    fun `PM-SEC-003 a disclosure is recorded with its legal basis and requesting officer before the extract, which holds only the units it names`() {
        val answer = service.disclose(entranceId, manager, request()) as BookAnswer.Served

        val record = written.filterIsInstance<BookDisclosureRow>().single()
        assertThat(record.legalBasis).isEqualTo("чл. 7, ал. 4 ЗУЕС")
        assertThat(record.officerName).isEqualTo("инсп. Георги Георгиев")
        assertThat(record.officerPosition).isEqualTo("разузнавач")
        assertThat(record.requestReference).isEqualTo("рег. № 1234")
        assertThat(record.units).containsExactly(BookDisclosureUnit(flat1))
        assertThat(record.disclosedOn).isEqualTo(today)                       // the Sofia day, not UTC's
        assertThat(record.actor).isEqualTo(manager.party)
        assertThat(answer.value.disclosure.id).isEqualTo(record.id)
        assertThat(answer.value.extract.units.map { it.unitId }).containsExactly(flat1)

        val entry = written.filterIsInstance<BookAccessRow>().single()
        assertThat(entry.kind).isEqualTo(BookAccessKind.DISCLOSURE.name)
        assertThat(entry.outcome).isEqualTo(BookAccessOutcome.SERVED.name)
        assertThat(entry.ruleId).isEqualTo("PM-SEC-003")
        inOrder(aggregates, repository, book) {
            verify(aggregates).insert(any<BookAccessRow>())
            verify(repository).insert(any())
            verify(book).forEntrance(entranceId, today)
        }
    }

    @Test
    fun `PM-SEC-003 a disclosure of all the units hands out the whole book, as the board records it`() {
        val answer = service.disclose(entranceId, board, request(allUnits = true, unitIds = null)) as BookAnswer.Served
        assertThat(answer.value.extract.units.map { it.unitId }).containsExactly(flat1, flat2)
        assertThat(written.filterIsInstance<BookDisclosureRow>().single().allUnits).isTrue()
    }

    @Test
    fun `PM-SEC-003 a request missing the legal basis or the officer is refused naming the rule, with nothing stored and no extract`() {
        listOf(request(legalBasis = null), request(legalBasis = "  "), request(officerName = null), request(allUnits = null), request(unitIds = emptyList()), request(unitIds = listOf(UUID.randomUUID())))
            .forEach { incomplete ->
                assertThatThrownBy { service.disclose(entranceId, manager, incomplete) }.isInstanceOf(DisclosureIncomplete::class.java).hasMessageContaining("PM-SEC-003")
            }
        assertThatThrownBy { service.disclose(entranceId, manager, request().copy(requestDate = today.plusDays(1))) }.isInstanceOf(DisclosureIncomplete::class.java)
        verify(aggregates, never()).insert(any<Any>())
        verify(book, never()).forEntrance(any(), any())
    }

    @Test
    fun `PM-SEC-003 an owner, an occupant or the controller is refused by the policy — entered as refused, with no record and no extract`() {
        listOf(owner, occupant, controller).forEach { refused ->
            assertThat(service.disclose(entranceId, refused, request(legalBasis = null))).isEqualTo(BookAnswer.Refused("PM-SEC-003"))
        }
        assertThat(written.filterIsInstance<BookAccessRow>().map { it.outcome }).containsOnly(BookAccessOutcome.REFUSED.name).hasSize(3)
        assertThat(written.filterIsInstance<BookDisclosureRow>()).isEmpty()
        verify(book, never()).forEntrance(any(), any())
    }

    @Test
    fun `PM-SEC-003 the disclosures are listed to the manager, the board and the controller — not to an owner or an occupant`() {
        whenever(repository.findByEntranceIdOrderByAtAscIdAsc(entranceId)).thenReturn(emptyList())
        listOf(manager, board, controller).forEach { assertThat(service.list(entranceId, it)).isEqualTo(BookAnswer.Served(emptyList<BookDisclosureView>())) }
        listOf(owner, occupant).forEach { assertThat(service.list(entranceId, it)).isEqualTo(BookAnswer.Refused("PM-BOOK-006")) }
    }
}
