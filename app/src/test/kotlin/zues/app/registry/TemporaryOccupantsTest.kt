package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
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
import java.util.Optional
import java.util.UUID

/**
 * Temporary occupants entered in the book (PM-BOOK-002; the owner, 2026-12-05, "Record any, no threshold"), with the
 * repositories mocked and the real policy — no Spring, no database. Stored in the database and never changed:
 * TemporaryOccupantsIT.
 */
class TemporaryOccupantsTest {

    private val aggregates: JdbcAggregateTemplate = mock()
    private val units: PropertyUnitRepository = mock()
    private val occupants: TemporaryOccupantRepository = mock()
    private val now = Instant.parse("2026-12-05T10:15:30.123456789Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private val entranceId = UUID.randomUUID()
    private val unit = PropertyUnit(UUID.randomUUID(), entranceId, "ап. 1", "FLAT", null, BigDecimal("100.0000"), false)
    private val elsewhere = PropertyUnit(UUID.randomUUID(), UUID.randomUUID(), "ап. 1", "FLAT", null, BigDecimal("100.0000"), false)

    private val roles = mutableMapOf<UUID, Role>()
    private val policy = Policy(listOf(RoleSource { who, entrance, _ -> roles[who.party]?.let { setOf(Held(it, entrance, setOf(unit.id))) }.orEmpty() }))
    private val book = BookEntries(mock(), mock(), mock(), TemporaryOccupantEntries(units, occupants, aggregates, clock), mock(), policy, clock)
    private fun person(role: Role?) = Asking(Login("https://id.example.test/realms/domuvai", UUID.randomUUID().toString()), UUID.randomUUID()).also { if (role != null) roles[it.party!!] = role }
    private val manager = person(Role.BM)

    private val stored = mutableListOf<TemporaryOccupant>()

    @BeforeEach
    fun stub() {
        whenever(units.findById(unit.id)).thenReturn(Optional.of(unit))
        whenever(units.findById(elsewhere.id)).thenReturn(Optional.of(elsewhere))
        whenever(aggregates.insert(any<Any>())).thenAnswer { (it.arguments[0] as TemporaryOccupant).also(stored::add) }
        whenever(occupants.findByUnitId(unit.id)).thenAnswer { stored.toList() }
    }

    private fun entry(name: String? = "Георги Стоянов", from: String? = "2026-11-01", to: String? = "2026-11-20", corrects: UUID? = null) =
        RecordTemporaryOccupant(name, from?.let(LocalDate::parse), to?.let(LocalDate::parse), corrects)

    @Test
    fun `PM-BOOK-002 a temporary occupant is stored with a display name, the stay's first and last day, who entered it and when`() {
        val id = book.temporaryOccupant(entranceId, unit.id, entry(name = "  Георги Стоянов  "), manager)

        val row = stored.single()
        assertThat(row.id).isEqualTo(id)
        assertThat(row.entranceId).isEqualTo(entranceId)
        assertThat(row.unitId).isEqualTo(unit.id)
        assertThat(row.displayName).isEqualTo("Георги Стоянов")
        assertThat(row.from).isEqualTo(LocalDate.of(2026, 11, 1))
        assertThat(row.to).isEqualTo(LocalDate.of(2026, 11, 20))
        assertThat(row.corrects).isNull()
        assertThat(row.enteredBy).isEqualTo(manager.party)
        assertThat(row.enteredAt).isEqualTo(Instant.parse("2026-12-05T10:15:30.123456Z"))
    }

    @Test
    fun `PM-BOOK-002 any stay is recorded — one day, or years — with no stay-length cut-off`() {
        book.temporaryOccupant(entranceId, unit.id, entry(from = "2026-11-01", to = "2026-11-01"), manager)
        book.temporaryOccupant(entranceId, unit.id, entry(from = "2020-01-01", to = "2026-11-30"), manager)

        assertThat(stored.map { it.from to it.to }).containsExactly(
            LocalDate.of(2026, 11, 1) to LocalDate.of(2026, 11, 1),
            LocalDate.of(2020, 1, 1) to LocalDate.of(2026, 11, 30),
        )
    }

    @Test
    fun `PM-BOOK-002 a blank or overlong name, a missing day or a stay ending before it began is refused, nothing stored`() {
        for (bad in listOf(
            entry(name = null), entry(name = " "), entry(name = "а".repeat(TEMPORARY_OCCUPANT_NAME_MAX + 1)),
            entry(from = null), entry(to = null), entry(from = "2026-11-02", to = "2026-11-01"),
        )) {
            assertThatThrownBy { book.temporaryOccupant(entranceId, unit.id, bad, manager) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-BOOK-002")
        }
        verify(aggregates, never()).insert(any<Any>())
        assertThat(book.temporaryOccupant(entranceId, unit.id, entry(name = "а".repeat(TEMPORARY_OCCUPANT_NAME_MAX)), manager)).isNotNull()
    }

    @Test
    fun `PM-BOOK-002 a unit of another entrance is answered as one missing, nothing stored`() {
        assertThatThrownBy { book.temporaryOccupant(entranceId, elsewhere.id, entry(), manager) }.isInstanceOf(NoSuchElementException::class.java)
        assertThatThrownBy { book.temporaryOccupant(entranceId, UUID.randomUUID(), entry(), manager) }.isInstanceOf(NoSuchElementException::class.java)
        verify(aggregates, never()).insert(any<Any>())
    }

    @Test
    fun `PM-BOOK-002 a correction is a new entry naming the one it replaces — of the same unit, and once only`() {
        val first = book.temporaryOccupant(entranceId, unit.id, entry(name = "Георги Стойнов"), manager)
        val fixed = book.temporaryOccupant(entranceId, unit.id, entry(corrects = first), manager)

        assertThat(stored.map { it.id }).containsExactly(first, fixed)
        assertThat(stored.first().displayName).isEqualTo("Георги Стойнов")
        assertThat(stored.last().corrects).isEqualTo(first)
        assertThatThrownBy { book.temporaryOccupant(entranceId, unit.id, entry(corrects = first), manager) }.hasMessageContaining("already corrected")
        assertThatThrownBy { book.temporaryOccupant(entranceId, unit.id, entry(corrects = UUID.randomUUID()), manager) }.hasMessageContaining("to correct")
        assertThat(stored).hasSize(2)
    }

    @Test
    fun `PM-BOOK-002 only the manager or the board enters it — an owner, a user, the controller or an occupant is refused before anything is read`() {
        for (refused in listOf(person(Role.OWN), person(Role.USR), person(Role.CTL), person(null))) {
            assertThatThrownBy { book.temporaryOccupant(entranceId, unit.id, entry(), refused) }.isInstanceOf(BookReadForbidden::class.java)
        }
        verify(units, never()).findById(any())
        assertThat(book.temporaryOccupant(entranceId, unit.id, entry(), person(Role.MB))).isNotNull()
    }

    @Test
    fun `PM-BOOK-002 the book shows the stays begun by its date that nothing begun by then corrects, a correction in the place of the one it replaces`() {
        fun stay(from: String, to: String, corrects: UUID? = null) = TemporaryOccupant(UUID.randomUUID(), entranceId, unit.id, "Г", LocalDate.parse(from), LocalDate.parse(to), corrects, null, now)
        val wrong = stay("2026-01-10", "2026-01-12")
        val fixed = stay("2026-02-01", "2026-02-03", corrects = wrong.id)
        val past = stay("2025-07-01", "2025-07-30")
        val later = stay("2026-06-01", "2026-06-02")

        assertThat(TemporaryOccupantsOnRecord.on(listOf(later, fixed, past, wrong), LocalDate.parse("2026-02-01"))).containsExactly(past, fixed)
        assertThat(TemporaryOccupantsOnRecord.on(listOf(later, fixed, past, wrong), LocalDate.parse("2026-01-31"))).containsExactly(past, wrong)
    }
}
