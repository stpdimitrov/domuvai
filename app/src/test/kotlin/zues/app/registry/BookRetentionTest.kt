package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.app.identity_org.MandateStanding
import zues.app.identity_org.StaffStanding
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * The book's retention with the repositories mocked — no Spring, no database. Proves each field
 * group is anonymised only once its own window has passed since the stay ended — and since the end
 * was recorded, so a backdated move-out cannot bring it forward — that anonymising removes the
 * identifier and keeps the facts a charge was computed from, and that a current stay is never
 * touched (PM-BOOK-010). The windows are the owner's 3 months, read from `:law`.
 */
class BookRetentionTest {

    private val aggregates: JdbcAggregateTemplate = mock()
    private val household: HouseholdMemberRepository = mock()
    private val animals: AnimalRepository = mock()
    private val store: BookRetentionStore = mock()
    private val mandates: MandateStanding = mock()
    private val staff: StaffStanding = mock()
    private val clock = Clock.fixed(Instant.parse("2026-12-31T10:00:00Z"), ZoneOffset.UTC)
    private val retention = BookRetentionService(aggregates, household, animals, store, mandates, staff, clock)

    private val entranceId = UUID.randomUUID()
    private val unitId = UUID.randomUUID()
    private val movedOut = LocalDate.parse("2026-06-30")               // recorded the same day; the window closes 30 September
    private val updates = mutableListOf<Any>()

    private fun resident(partyId: UUID?, validTo: LocalDate?, recorded: LocalDate? = validTo) =
        HouseholdMember(UUID.randomUUID(), entranceId, unitId, partyId, true, LocalDate.parse("2024-03-01"), validTo, endRecordedOn = recorded)

    private fun animal(passport: String?, validTo: LocalDate?, recorded: LocalDate? = validTo) =
        Animal(UUID.randomUUID(), entranceId, unitId, "cat", passport, LocalDate.parse("2024-01-10"), validTo, recorded)

    private fun holding(residents: List<HouseholdMember> = emptyList(), pets: List<Animal> = emptyList()) {
        whenever(household.findByEntranceId(entranceId)).thenReturn(residents)
        whenever(animals.findByEntranceId(entranceId)).thenReturn(pets)
    }

    private fun on(day: String, by: BookRetentionService = retention) = by.anonymiseDue(entranceId, LocalDate.parse(day))

    @BeforeEach
    fun entranceAndUpdates() {
        whenever(aggregates.existsById(entranceId, Entrance::class.java)).thenReturn(true)
        whenever(aggregates.update(any<Any>())).thenAnswer { it.arguments[0].also { row -> updates += row } }
        whenever(animals.update(any())).thenAnswer { (it.arguments[0] as Animal).also { row -> updates += row } }
        whenever(store.anonymiseStay(any(), any())).thenReturn(true)
        whenever(store.clearContacts(any(), any(), any())).thenReturn(true)
    }

    private fun stay(stayTo: String, entered: String = stayTo) = NamedStay(UUID.randomUUID(), LocalDate.parse(stayTo), LocalDate.parse(entered))

    @Test
    fun `PM-BOOK-010 a temporary occupant's name is anonymised after the window from the stay's last day`() {
        val over = stay("2026-06-30")
        whenever(store.namedStays(entranceId)).thenReturn(listOf(over))
        holding()

        assertThat(on("2026-09-29").temporaryOccupantsAnonymised).isZero()
        verify(store, never()).anonymiseStay(any(), any())
        assertThat(on("2026-09-30").temporaryOccupantsAnonymised).isEqualTo(1)
        verify(store).anonymiseStay(over.id, LocalDate.parse("2026-09-30"))
    }

    @Test
    fun `PM-BOOK-010 a current temporary stay is untouched, and one entered late is dated from its entry`() {
        whenever(store.namedStays(entranceId)).thenReturn(listOf(stay("2027-01-15"), stay("2026-01-10", entered = "2026-09-01")))
        holding()

        assertThat(on("2026-11-30").temporaryOccupantsAnonymised).isZero()
        verify(store, never()).anonymiseStay(any(), any())
    }

    @Test
    fun `PM-BOOK-010 a former occupant's contacts are cleared after the window, a current resident's are not`() {
        val former = UUID.randomUUID()
        val current = UUID.randomUUID()
        holding(residents = listOf(resident(former, validTo = movedOut), resident(current, validTo = movedOut), resident(current, validTo = null)))
        whenever(store.contactHolders(entranceId)).thenReturn(setOf(former, current))
        whenever(store.titledParties(entranceId)).thenReturn(emptySet())
        whenever(mandates.partiesNamed(entranceId)).thenReturn(emptyMap())

        assertThat(on("2026-09-29").contactsCleared).isZero()
        assertThat(on("2026-09-30").contactsCleared).isEqualTo(1)
        verify(store).clearContacts(entranceId, former, LocalDate.parse("2026-09-30"))
        verify(store, never()).clearContacts(any(), eq(current), any())
    }

    @Test
    fun `PM-BOOK-010 a former owner's, a former officer's and a firm's staff member's contacts are untouched`() {
        val owner = UUID.randomUUID()
        val officer = UUID.randomUUID()
        val assigned = UUID.randomUUID()
        holding(residents = listOf(resident(owner, validTo = movedOut), resident(officer, validTo = movedOut), resident(assigned, validTo = movedOut)))
        whenever(store.contactHolders(entranceId)).thenReturn(setOf(owner, officer, assigned))
        whenever(staff.personsAssigned(entranceId)).thenReturn(setOf(assigned))
        whenever(store.titledParties(entranceId)).thenReturn(setOf(owner))
        whenever(mandates.partiesNamed(entranceId)).thenReturn(mapOf(officer to listOf(UUID.randomUUID())))

        assertThat(on("2027-06-01").contactsCleared).isZero()
        verify(store, never()).clearContacts(any(), any(), any())
    }

    @Test
    fun `PM-BOOK-010 one pass removes the household link and clears the contacts it dated`() {
        val former = UUID.randomUUID()
        holding(residents = listOf(resident(former, validTo = movedOut)))
        whenever(store.contactHolders(entranceId)).thenReturn(setOf(former))

        val applied = on("2026-09-30")

        assertThat(listOf(applied.householdUnlinked, applied.contactsCleared, applied.contactsUndatable)).containsExactly(1, 1, 0)
        verify(store).clearContacts(entranceId, former, LocalDate.parse("2026-09-30"))
        // the contacts window is the household one: a longer one would outlive the link that dates the contacts
        assertThat(RetentionGroup.CONTACT.window).isEqualTo(RetentionGroup.HOUSEHOLD.window)
    }

    @Test
    fun `PM-BOOK-010 with two ended stays the contacts wait for the later one, which still names the party`() {
        val former = UUID.randomUUID()
        val first = resident(former, validTo = movedOut)
        val second = resident(former, validTo = LocalDate.parse("2026-08-31"))
        holding(residents = listOf(first, second))
        whenever(store.contactHolders(entranceId)).thenReturn(setOf(former))

        val early = on("2026-09-30")
        assertThat(listOf(early.householdUnlinked, early.contactsCleared, early.contactsUndatable)).containsExactly(1, 0, 0)
        verify(store, never()).clearContacts(any(), any(), any())
        assertThat(updates.single()).isEqualTo(first.copy(partyId = null))

        holding(residents = listOf(first.copy(partyId = null), second))
        val later = on("2026-11-30")
        assertThat(listOf(later.householdUnlinked, later.contactsCleared, later.contactsUndatable)).containsExactly(1, 1, 0)
    }

    @Test
    fun `PM-BOOK-010 contacts that no household row names are counted and kept`() {
        val unnamed = UUID.randomUUID()
        val owner = UUID.randomUUID()
        holding(residents = listOf(resident(null, validTo = movedOut)))
        whenever(store.contactHolders(entranceId)).thenReturn(setOf(unnamed, owner))
        whenever(store.titledParties(entranceId)).thenReturn(setOf(owner))

        val applied = on("2030-01-01")

        assertThat(applied.contactsUndatable to applied.contactsCleared).isEqualTo(1 to 0)
        verify(store, never()).clearContacts(any(), any(), any())
    }

    @Test
    fun `PM-SEC-004 each pass records one count per field group`() {
        holding(residents = listOf(resident(UUID.randomUUID(), validTo = movedOut)))
        whenever(store.namedStays(entranceId)).thenReturn(emptyList())
        on("2026-09-30")
        verify(store).recordPass(eq(entranceId), eq(LocalDate.parse("2026-09-30")), eq(RetentionGroup.HOUSEHOLD), eq(1), anyOrNull())
        RetentionGroup.entries.filter { it != RetentionGroup.HOUSEHOLD }.forEach {
            verify(store).recordPass(eq(entranceId), eq(LocalDate.parse("2026-09-30")), eq(it), eq(0), anyOrNull())
        }
    }

    @Test
    fun `PM-BOOK-010 a former occupant's household record is anonymised after the retention window`() {
        val former = resident(partyId = UUID.randomUUID(), validTo = movedOut)
        holding(residents = listOf(former))

        assertThat(on("2026-09-29").householdUnlinked).isZero()            // a day short of three months
        assertThat(updates).isEmpty()

        assertThat(on("2026-09-30").householdUnlinked).isEqualTo(1)
        assertThat(updates.single()).isEqualTo(former.copy(partyId = null))  // the person goes; unit, dates, child flag stay
    }

    @Test
    fun `PM-BOOK-010 a departed animal loses its passport number after the window, and keeps its species and dates`() {
        val gone = animal("VP-2231", validTo = movedOut)
        holding(pets = listOf(gone))

        assertThat(on("2026-09-30").animalPassportsCleared).isEqualTo(1)
        assertThat(updates.single()).isEqualTo(gone.copy(vetPassportNo = null))
    }

    @Test
    fun `PM-BOOK-010 a backdated move-out does not bring anonymisation forward`() {
        holding(pets = listOf(animal("VP-9", validTo = LocalDate.parse("2026-01-02"), recorded = LocalDate.parse("2026-09-29"))))

        assertThat(on("2026-10-01").animalPassportsCleared).isZero()      // nine months after the declared day, two after the record
        assertThat(on("2026-12-29").animalPassportsCleared).isEqualTo(1)   // three months after it was recorded
    }

    @Test
    fun `PM-BOOK-010 each field group runs on its own window`() {
        val longerForAnimals = object : BookRetentionService(aggregates, household, animals, store, mandates, staff, clock) {
            override fun windowMonths(group: RetentionGroup, on: LocalDate) = if (group == RetentionGroup.ANIMAL) 6L else 3L
        }
        holding(residents = listOf(resident(UUID.randomUUID(), validTo = movedOut)), pets = listOf(animal("VP-3", validTo = movedOut)))

        val applied = on("2026-09-30", by = longerForAnimals)

        assertThat(applied.householdUnlinked).isEqualTo(1)
        assertThat(applied.animalPassportsCleared).isZero()                // the animals' own window has not passed
    }

    @Test
    fun `PM-BOOK-010 a window from the end of a long month closes on the last day of a short one`() {
        holding(pets = listOf(animal("VP-4", validTo = LocalDate.parse("2026-11-30"))))

        assertThat(on("2027-02-27").animalPassportsCleared).isZero()
        assertThat(on("2027-02-28").animalPassportsCleared).isEqualTo(1)
    }

    @Test
    fun `PM-BOOK-010 a current stay is never anonymised, however long it has lasted`() {
        holding(
            residents = listOf(resident(UUID.randomUUID(), validTo = null), resident(UUID.randomUUID(), validTo = LocalDate.parse("2031-01-01"))),
            pets = listOf(animal("VP-1", validTo = null)),
        )

        val applied = on("2030-01-01")

        assertThat(applied.householdUnlinked + applied.animalPassportsCleared).isZero()
        assertThat(updates).isEmpty()
    }

    @Test
    fun `a record already anonymised is left alone, so a second pass changes nothing`() {
        holding(residents = listOf(resident(partyId = null, validTo = movedOut)), pets = listOf(animal(null, validTo = movedOut)))
        on("2026-12-01")
        assertThat(updates).isEmpty()
    }

    @Test
    fun `an unknown entrance is not found`() {
        assertThatThrownBy { retention.anonymiseDue(UUID.randomUUID(), LocalDate.parse("2026-10-01")) }
            .isInstanceOf(NoSuchElementException::class.java)
    }
}
