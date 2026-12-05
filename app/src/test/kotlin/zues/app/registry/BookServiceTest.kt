package zues.app.registry

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * The book assembled with the repositories mocked — no Spring, no database. A party carries an identity number here, so
 * the JSON the book is served as can be searched for it (PM-BOOK-011).
 */
class BookServiceTest {

    private val units: PropertyUnitRepository = mock()
    private val parties: PartyRepository = mock()
    private val titles: TitleRepository = mock()
    private val entrances: EntranceRepository = mock()
    private val ownership = OwnershipService(mock<JdbcAggregateTemplate>(), parties, titles, units, Clock.fixed(Instant.parse("2026-05-01T00:00:00Z"), ZoneOffset.UTC))
    private val household: HouseholdMemberRepository = mock()
    private val rights: OwnerUserRightsRepository = mock()
    private val occupants: TemporaryOccupantRepository = mock()
    private val service = BookService(units, ownership, household, mock(), entrances, parties, rights, occupants)

    private val entranceId = UUID.randomUUID()
    private val unitId = UUID.randomUUID()
    private val titleId = UUID.randomUUID()
    private val partyId = UUID.randomUUID()
    private val egn = "7501020018"

    private val bookDate = LocalDate.of(2026, 5, 1)

    private fun member(partyId: UUID?, from: String, to: String? = null, child: Boolean = false, id: UUID = UUID.randomUUID()) = HouseholdMember(
        id, entranceId, unitId, partyId, child, LocalDate.parse(from), to?.let(LocalDate::parse),
    )

    private fun theBook(): CondominiumBook {
        whenever(entrances.existsById(entranceId)).thenReturn(true)
        whenever(units.findByEntranceId(entranceId)).thenReturn(
            listOf(PropertyUnit(unitId, entranceId, "ап. 1", "FLAT", null, BigDecimal("60.0000"), false)),
        )
        whenever(titles.findByEntranceId(entranceId)).thenReturn(
            listOf(Title(titleId, entranceId, unitId, partyId, "OWN", BigDecimal("1.000000"), LocalDate.of(2026, 1, 1), null)),
        )
        whenever(parties.findAllById(any<Iterable<UUID>>())).thenReturn(listOf(Party(partyId, "Иван Петров", "EGN", egn)))
        return service.forEntrance(entranceId, bookDate)
    }

    @Test
    fun `PM-BOOK-011 the book's parties carry their id and name — no identity number`() {
        val parties = theBook().units.single().parties
        val party = parties.single()
        assertThat(party.partyId).isEqualTo(partyId).isNotEqualTo(titleId).isNotEqualTo(unitId)
        assertThat(party.name).isEqualTo("Иван Петров")
        val json = ObjectMapper().writeValueAsString(parties)
        assertThat(json).contains(partyId.toString()).doesNotContain(egn).doesNotContain("idValue").doesNotContain("idType")
        assertThat(ObjectMapper().valueToTree<com.fasterxml.jackson.databind.JsonNode>(party).fieldNames().asSequence().toSet())
            .isEqualTo(setOf("partyId", "name", "role", "share"))
    }

    @Test
    fun `PM-BOOK-002 the book names who lives in a unit on its date — a member entered with no party unnamed, one gone or not yet come absent, the count the list's size`() {
        val named = member(partyId, "2026-01-01", id = UUID.fromString("00000000-0000-0000-0000-00000000000a"))
        val unnamed = member(null, "2026-02-01", child = true)
        val leaving = member(null, "2026-01-01", to = "2026-05-02", id = UUID.fromString("00000000-0000-0000-0000-00000000000b"))
        val gone = member(partyId, "2025-01-01", to = "2026-05-01")
        val coming = member(null, "2026-05-02")
        whenever(household.findByEntranceId(entranceId)).thenReturn(listOf(coming, unnamed, gone, leaving, named))

        val entry = theBook().units.single()

        assertThat(entry.household).containsExactlyInAnyOrder(
            BookMember(named.id, partyId, "Иван Петров", false, LocalDate.of(2026, 1, 1), null),
            BookMember(leaving.id, null, null, false, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 5, 2)),
            BookMember(unnamed.id, null, null, true, LocalDate.of(2026, 2, 1), null),
        )
        assertThat(entry.household.map { it.memberId })                  // oldest stay first, a tie by id
            .containsExactly(named.id, leaving.id, unnamed.id)
        assertThat(entry.householdCount).isEqualTo(entry.household.size).isEqualTo(3)
    }

    @Test
    fun `PM-BOOK-011 a household member is served by id and name — no identity number`() {
        whenever(household.findByEntranceId(entranceId)).thenReturn(listOf(member(partyId, "2026-01-01")))
        val members = theBook().units.single().household
        assertThat(members.single().name).isEqualTo("Иван Петров")
        val json = ObjectMapper().findAndRegisterModules().writeValueAsString(members)
        assertThat(json).contains(partyId.toString()).doesNotContain(egn).doesNotContain("idValue").doesNotContain("idType")
        assertThat(ObjectMapper().findAndRegisterModules().valueToTree<com.fasterxml.jackson.databind.JsonNode>(members.single()).fieldNames().asSequence().toSet())
            .isEqualTo(setOf("memberId", "partyId", "name", "childUnder6", "from", "to"))
    }

    @Test
    fun `PM-BOOK-002 the book shows a unit's agreed owner–user rights on its date by name — one agreed later absent, a corrected one replaced by its correction`() {
        val userId = UUID.randomUUID()
        val at = Instant.parse("2026-04-01T08:00:00Z")
        fun rights(agreed: String, terms: String, corrects: UUID? = null) =
            OwnerUserRights(UUID.randomUUID(), entranceId, unitId, partyId, userId, LocalDate.parse(agreed), terms, null, corrects, null, at)
        val wrong = rights("2026-02-01", "ползва мазето")
        val correction = rights("2026-02-01", "ползва мазето и тавана", corrects = wrong.id)
        val parking = rights("2026-03-01", "паркомясто 4").copy(documentRef = "нот. акт № 12/2026")
        val later = rights("2026-05-02", "още не е договорено")
        whenever(rights.findByEntranceId(entranceId)).thenReturn(listOf(later, parking, correction, wrong))
        whenever(parties.findAllById(any<Iterable<UUID>>())).thenReturn(listOf(Party(partyId, "Иван Петров", "EGN", egn), Party(userId, "Мария Иванова", null, null)))
        whenever(entrances.existsById(entranceId)).thenReturn(true)
        whenever(units.findByEntranceId(entranceId)).thenReturn(listOf(PropertyUnit(unitId, entranceId, "ап. 1", "FLAT", null, BigDecimal("60.0000"), false)))

        val shown = service.forEntrance(entranceId, bookDate).units.single().ownerUserRights

        assertThat(shown).containsExactly(
            BookOwnerUserRights(correction.id, LocalDate.of(2026, 2, 1), partyId, "Иван Петров", userId, "Мария Иванова", "ползва мазето и тавана", null),
            BookOwnerUserRights(parking.id, LocalDate.of(2026, 3, 1), partyId, "Иван Петров", userId, "Мария Иванова", "паркомясто 4", "нот. акт № 12/2026"),
        )
        assertThat(ObjectMapper().findAndRegisterModules().writeValueAsString(shown)).doesNotContain(egn)
    }

    @Test
    fun `PM-BOOK-002 the book shows a unit's temporary occupants begun by its date by display name — a corrected one replaced, a later one absent — and they do not make a unit complete`() {
        val at = Instant.parse("2026-04-01T08:00:00Z")
        fun stay(name: String, from: String, to: String, corrects: UUID? = null) =
            TemporaryOccupant(UUID.randomUUID(), entranceId, unitId, name, LocalDate.parse(from), LocalDate.parse(to), corrects, null, at)
        val wrong = stay("Георги Стойнов", "2026-02-01", "2026-02-10")
        val fixed = stay("Георги Стоянов", "2026-02-01", "2026-02-10", corrects = wrong.id)
        val summer = stay("Елена Колева", "2025-07-01", "2025-08-31")
        val later = stay("Още не е дошъл", "2026-05-02", "2026-05-09")
        whenever(occupants.findByEntranceId(entranceId)).thenReturn(listOf(later, fixed, summer, wrong))

        val line = theBook().units.single()

        assertThat(line.temporaryOccupants).containsExactly(
            BookTemporaryOccupant(summer.id, "Елена Колева", LocalDate.of(2025, 7, 1), LocalDate.of(2025, 8, 31)),
            BookTemporaryOccupant(fixed.id, "Георги Стоянов", LocalDate.of(2026, 2, 1), LocalDate.of(2026, 2, 10)),
        )
        assertThat(line.householdCount).isZero()
        assertThat(line.complete).isTrue()
        whenever(titles.findByEntranceId(entranceId)).thenReturn(emptyList())
        val ownerless = service.forEntrance(entranceId, bookDate).units.single()
        assertThat(ownerless.temporaryOccupants).hasSize(2)
        assertThat(ownerless.complete).isFalse()
    }

    @Test
    fun `PM-BOOK-011 a temporary occupant in the book carries a display name and the stay's days — no identity number, no address`() {
        val stay = TemporaryOccupant(UUID.randomUUID(), entranceId, unitId, "Елена Колева", LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 9), null, partyId, Instant.parse("2026-03-01T08:00:00Z"))
        whenever(occupants.findByEntranceId(entranceId)).thenReturn(listOf(stay))

        val json = ObjectMapper().findAndRegisterModules().readTree(ObjectMapper().findAndRegisterModules().writeValueAsString(theBook().units.single().temporaryOccupants))

        assertThat(json.single().fieldNames().asSequence().toList()).containsExactlyInAnyOrder("entryId", "displayName", "from", "to")
        assertThat(json.toString()).doesNotContain(egn).doesNotContain(partyId.toString())
    }
}
