package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Which changes of the declared data no declaration covers, over the book in memory (PM-BOOK-003). */
class DeclaredDataChangesTest {
    private val entrance = UUID.randomUUID()
    private val unit = UUID.randomUUID()
    private val today = date("2026-12-30")

    private fun date(s: String) = LocalDate.parse(s)

    private fun declaration(filedOn: String, awaitsApproval: Boolean = false) = BookDeclaration(
        UUID.randomUUID(), entrance, unit, UUID.randomUUID(), DeclarationKind.CHANGE.name, date(filedOn), "v1", null, awaitsApproval,
    )

    private fun member(from: String, to: String? = null, importId: UUID? = null) =
        HouseholdMember(UUID.randomUUID(), entrance, unit, null, false, date(from), to?.let(::date), importId)

    private fun changes(
        declarations: List<BookDeclaration>,
        decisions: List<BookDeclarationDecision> = emptyList(),
        members: List<HouseholdMember> = emptyList(),
        animals: List<Animal> = emptyList(),
        rights: List<OwnerUserRights> = emptyList(),
        occupants: List<TemporaryOccupant> = emptyList(),
        on: LocalDate = today,
    ) = DeclaredDataChangeDays.of(declarations, decisions, members, animals, rights, occupants, on)

    private fun changed(kind: DeclaredDataChangeKind, on: String) = DeclaredDataChange(unit, kind, date(on))

    @Test
    fun `PM-BOOK-003 a household member who joined after the latest declaration is published as a change on the day they joined`() {
        assertThat(changes(listOf(declaration("2026-03-01")), members = listOf(member("2026-05-10"), member("2026-07-01"))))
            .containsExactly(changed(DeclaredDataChangeKind.HOUSEHOLD_MEMBER_BEGAN, "2026-05-10"))
    }

    @Test
    fun `PM-BOOK-003 nothing is published when nothing changed after the latest declaration, or none was filed`() {
        val before = listOf(member("2026-01-01", "2026-03-01"), member("2027-02-01"))   // by the filing day, or not yet
        assertThat(changes(listOf(declaration("2026-03-01")), members = before)).isEmpty()
        assertThat(changes(emptyList(), members = listOf(member("2026-05-10")))).isEmpty()
    }

    @Test
    fun `PM-BOOK-003 a newer declaration clears the change`() {
        val members = listOf(member("2026-05-10"))
        assertThat(changes(listOf(declaration("2026-03-01"), declaration("2026-05-20")), members = members)).isEmpty()
    }

    @Test
    fun `PM-BOOK-003 a newer declaration of another unit does not clear a unit's change`() {
        val other = UUID.randomUUID()
        val declarations = listOf(declaration("2026-03-01"), declaration("2026-05-20").copy(unitId = other))
        assertThat(changes(declarations, members = listOf(member("2026-05-10"), member("2026-05-11").copy(unitId = other))))
            .containsExactly(changed(DeclaredDataChangeKind.HOUSEHOLD_MEMBER_BEGAN, "2026-05-10"))
    }

    @Test
    fun `PM-BOOK-003 an imported household row is no change, its later move-out is one`() {
        val filed = listOf(declaration("2026-03-01"))
        val import = UUID.randomUUID()
        assertThat(changes(filed, members = listOf(member("2026-05-10", importId = import)))).isEmpty()
        assertThat(changes(filed, members = listOf(member("2026-05-10", "2026-06-02", import))))
            .containsExactly(changed(DeclaredDataChangeKind.HOUSEHOLD_MEMBER_ENDED, "2026-06-02"))
    }

    @Test
    fun `PM-BOOK-003 a declaration pending or rejected on the day does not clear a change`() {
        val online = declaration("2026-05-20", awaitsApproval = true)
        val filed = listOf(declaration("2026-03-01"), online)
        val members = listOf(member("2026-05-10"))
        fun answer(outcome: DeclarationOutcome, on: String) =
            BookDeclarationDecision(UUID.randomUUID(), entrance, online.id, outcome.name, "r", date(on), Instant.EPOCH, UUID.randomUUID())
        val change = changed(DeclaredDataChangeKind.HOUSEHOLD_MEMBER_BEGAN, "2026-05-10")

        assertThat(changes(filed, members = members)).containsExactly(change)
        assertThat(changes(filed, listOf(answer(DeclarationOutcome.REJECTED, "2026-05-21")), members)).containsExactly(change)
        val approved = listOf(answer(DeclarationOutcome.APPROVED, "2026-06-01"))
        assertThat(changes(filed, approved, members)).isEmpty()
        assertThat(changes(filed, approved, members, on = date("2026-05-31"))).containsExactly(change)
    }

    @Test
    fun `PM-BOOK-003 a move-out, an animal, an agreed right and a temporary occupant entered are changes`() {
        val filed = listOf(declaration("2026-03-01"))
        assertThat(changes(filed, members = listOf(member("2026-01-01", "2026-04-02"))))
            .containsExactly(changed(DeclaredDataChangeKind.HOUSEHOLD_MEMBER_ENDED, "2026-04-02"))

        fun animal(from: String, to: String? = null) = Animal(UUID.randomUUID(), entrance, unit, "dog", null, date(from), to?.let(::date))
        assertThat(changes(filed, animals = listOf(animal("2026-04-03"))))
            .containsExactly(changed(DeclaredDataChangeKind.ANIMAL_BEGAN, "2026-04-03"))
        assertThat(changes(filed, animals = listOf(animal("2026-01-01", "2026-04-04"))))
            .containsExactly(changed(DeclaredDataChangeKind.ANIMAL_ENDED, "2026-04-04"))

        val right = OwnerUserRights(
            UUID.randomUUID(), entrance, unit, UUID.randomUUID(), UUID.randomUUID(), date("2026-04-05"), "t", null, null, null, Instant.EPOCH,
        )
        assertThat(changes(filed, rights = listOf(right)))
            .containsExactly(changed(DeclaredDataChangeKind.OWNER_USER_RIGHT_BEGAN, "2026-04-05"))

        // the correction dates the agreement before the declaration: the corrected entry has left the book
        val corrected = right.copy(id = UUID.randomUUID(), agreedOn = date("2026-02-01"), corrects = right.id)
        assertThat(changes(filed, rights = listOf(right, corrected))).isEmpty()

        // 22:30 UTC is already the next day in Sofia
        val occupant = TemporaryOccupant(
            UUID.randomUUID(), entrance, unit, "n", date("2026-02-01"), date("2026-02-03"), null, null, Instant.parse("2026-04-05T22:30:00Z"),
        )
        assertThat(changes(filed, occupants = listOf(occupant)))
            .containsExactly(changed(DeclaredDataChangeKind.TEMPORARY_OCCUPANT_ENTERED, "2026-04-06"))
        // a correction of an entry made before the declaration enters no new occupant
        val earlier = occupant.copy(enteredAt = Instant.parse("2026-02-01T10:00:00Z"))
        val correction = occupant.copy(id = UUID.randomUUID(), corrects = earlier.id)
        assertThat(changes(filed, occupants = listOf(earlier, correction))).isEmpty()
    }
}
