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
 * Agreed owner–user rights entered in the book (PM-BOOK-002, the owner's answer on #437 Q2), with the repositories mocked
 * and the real policy — no Spring, no database. Stored in the database and never changed: OwnerUserRightsIT.
 */
class OwnerUserRightsTest {

    private val aggregates: JdbcAggregateTemplate = mock()
    private val units: PropertyUnitRepository = mock()
    private val parties: PartyRepository = mock()
    private val rights: OwnerUserRightsRepository = mock()
    private val now = Instant.parse("2026-12-05T10:15:30.123456789Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private val entranceId = UUID.randomUUID()
    private val unit = PropertyUnit(UUID.randomUUID(), entranceId, "ап. 1", "FLAT", null, BigDecimal("100.0000"), false)
    private val owner = Party(UUID.randomUUID(), "Иван Петров", null, null, entranceId = entranceId)
    private val user = Party(UUID.randomUUID(), "Мария Иванова", null, null, entranceId = entranceId)
    private val ofAnother = Party(UUID.randomUUID(), "Петър Петров", null, null, entranceId = UUID.randomUUID())

    private val roles = mutableMapOf<UUID, Role>()
    private val policy = Policy(listOf(RoleSource { who, entrance, _ -> roles[who.party]?.let { setOf(Held(it, entrance, setOf(unit.id))) }.orEmpty() }))
    private val book = BookEntries(mock(), mock(), OwnerUserRightsEntries(units, parties, rights, aggregates, clock), mock(), mock(), policy, clock)
    private fun person(role: Role?) = Asking(Login("https://id.example.test/realms/domuvai", UUID.randomUUID().toString()), UUID.randomUUID()).also { if (role != null) roles[it.party!!] = role }
    private val manager = person(Role.BM)

    private val stored = mutableListOf<OwnerUserRights>()

    @BeforeEach
    fun stub() {
        whenever(units.findById(unit.id)).thenReturn(Optional.of(unit))
        whenever(aggregates.insert(any<Any>())).thenAnswer { (it.arguments[0] as OwnerUserRights).also(stored::add) }
        whenever(parties.findAllById(any<Iterable<UUID>>())).thenAnswer { call -> listOf(owner, user, ofAnother).filter { it.id in (call.arguments[0] as Iterable<*>) } }
        whenever(rights.findByUnitId(unit.id)).thenAnswer { stored.toList() }
    }

    private fun entry(ownerId: UUID? = owner.id, userId: UUID? = user.id, terms: String? = "ползва мазето", corrects: UUID? = null, documentRef: String? = null) =
        RecordOwnerUserRights(ownerId, userId, LocalDate.of(2026, 11, 20), terms, documentRef, corrects)

    @Test
    fun `PM-BOOK-002 an agreed owner–user rights entry is stored with its day, owner, user, terms, document and who entered it, and when`() {
        val id = book.ownerUserRights(entranceId, unit.id, entry(terms = "  ползва мазето  ", documentRef = " нот. акт № 12/2026 "), manager)

        val row = stored.single()
        assertThat(row.id).isEqualTo(id)
        assertThat(row.entranceId).isEqualTo(entranceId)
        assertThat(row.unitId).isEqualTo(unit.id)
        assertThat(row.ownerPartyId).isEqualTo(owner.id)
        assertThat(row.userPartyId).isEqualTo(user.id)
        assertThat(row.agreedOn).isEqualTo(LocalDate.of(2026, 11, 20))
        assertThat(row.terms).isEqualTo("ползва мазето")
        assertThat(row.documentRef).isEqualTo("нот. акт № 12/2026")
        assertThat(row.corrects).isNull()
        assertThat(row.enteredBy).isEqualTo(manager.party)
        assertThat(row.enteredAt).isEqualTo(Instant.parse("2026-12-05T10:15:30.123456Z"))
    }

    @Test
    fun `PM-BOOK-002 a party of another entrance is refused exactly as an unknown one, nothing stored`() {
        val elsewhere = runCatching { book.ownerUserRights(entranceId, unit.id, entry(userId = ofAnother.id), manager) }.exceptionOrNull()
        val unknownId = UUID.randomUUID()
        val unknown = runCatching { book.ownerUserRights(entranceId, unit.id, entry(userId = unknownId), manager) }.exceptionOrNull()

        assertThat(elsewhere).isInstanceOf(IllegalArgumentException::class.java)
        assertThat(unknown).isInstanceOf(IllegalArgumentException::class.java)
        assertThat(elsewhere!!.message!!.replace(ofAnother.id.toString(), "?")).isEqualTo(unknown!!.message!!.replace(unknownId.toString(), "?"))
        verify(aggregates, never()).insert(any<Any>())
    }

    @Test
    fun `PM-BOOK-002 a missing party, one party twice, blank or overlong terms or an overlong document reference is refused, nothing stored`() {
        for (bad in listOf(
            entry(ownerId = null), entry(userId = null), entry(userId = owner.id), entry(terms = " "), entry(terms = null),
            entry(terms = "а".repeat(OWNER_USER_RIGHTS_TEXT_MAX + 1)), entry(documentRef = "б".repeat(OWNER_USER_RIGHTS_TEXT_MAX + 1)),
            entry().copy(agreedOn = null),
        )) {
            assertThatThrownBy { book.ownerUserRights(entranceId, unit.id, bad, manager) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-BOOK-002")
        }
        verify(aggregates, never()).insert(any<Any>())
        assertThat(book.ownerUserRights(entranceId, unit.id, entry(terms = "а".repeat(OWNER_USER_RIGHTS_TEXT_MAX)), manager)).isNotNull()
    }

    @Test
    fun `PM-BOOK-002 a correction is a new entry naming the one it replaces — of the same unit, and once only`() {
        val first = book.ownerUserRights(entranceId, unit.id, entry(), manager)
        val fixed = book.ownerUserRights(entranceId, unit.id, entry(terms = "ползва мазето и тавана", corrects = first), manager)

        assertThat(stored.map { it.id }).containsExactly(first, fixed)
        assertThat(stored.first().terms).isEqualTo("ползва мазето")
        assertThat(stored.last().corrects).isEqualTo(first)
        assertThatThrownBy { book.ownerUserRights(entranceId, unit.id, entry(corrects = first), manager) }.hasMessageContaining("already corrected")
        assertThatThrownBy { book.ownerUserRights(entranceId, unit.id, entry(corrects = UUID.randomUUID()), manager) }.hasMessageContaining("to correct")
        assertThat(stored).hasSize(2)
    }

    @Test
    fun `PM-BOOK-002 only the manager or the board enters it — an owner, a user, the controller or an occupant is refused before anything is read`() {
        for (refused in listOf(person(Role.OWN), person(Role.USR), person(Role.CTL), person(null))) {
            assertThatThrownBy { book.ownerUserRights(entranceId, unit.id, entry(), refused) }.isInstanceOf(BookReadForbidden::class.java)
        }
        verify(units, never()).findById(any())
        assertThat(book.ownerUserRights(entranceId, unit.id, entry(), person(Role.MB))).isNotNull()
    }

    @Test
    fun `PM-BOOK-002 the book shows the entries agreed by its date that nothing of that date corrects, a correction in the place of the one it replaces`() {
        fun at(day: String, corrects: UUID? = null) = OwnerUserRights(UUID.randomUUID(), entranceId, unit.id, owner.id, user.id, LocalDate.parse(day), "т", null, corrects, null, now)
        val wrong = at("2026-01-10")
        val fixed = at("2026-02-01", corrects = wrong.id)
        val other = at("2026-01-20")
        val later = at("2026-06-01")

        assertThat(OwnerUserRightsInForce.on(listOf(later, fixed, other, wrong), LocalDate.parse("2026-02-01"))).containsExactly(other, fixed)
        assertThat(OwnerUserRightsInForce.on(listOf(later, fixed, other, wrong), LocalDate.parse("2026-01-31"))).containsExactly(wrong, other)
    }
}
