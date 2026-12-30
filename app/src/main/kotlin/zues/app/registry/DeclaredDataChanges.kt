package zues.app.registry

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import zues.kernel.toSofiaDate
import java.time.LocalDate
import java.util.UUID

/** What changed in the book. A household member, an animal or an agreed owner–user right; a temporary occupant entered. */
enum class DeclaredDataChangeKind {
    HOUSEHOLD_MEMBER_BEGAN,
    HOUSEHOLD_MEMBER_ENDED,
    ANIMAL_BEGAN,
    ANIMAL_ENDED,
    OWNER_USER_RIGHT_BEGAN,
    TEMPORARY_OCCUPANT_ENTERED,
}

/** The first change of a unit's declared data that no declaration covers yet — no personal data. */
data class DeclaredDataChange(val unitId: UUID, val kind: DeclaredDataChangeKind, val changedOn: LocalDate)

/**
 * The registry's published answer for another module about "any change of the declared data" (Rule: PM-BOOK-003): when
 * each unit's data recorded in the book last went undeclared. The deadline arithmetic is the reader's.
 */
interface DeclaredDataChanges {
    /**
     * For each unit of the entrance, the first day after the filing date of its latest accepted declaration, and on or
     * before [on], on which its declared data changed. A unit with no such day, or with no accepted declaration at all,
     * is left out.
     *
     * The day is the book's: an entry the manager makes from a declaration on a later day than it was filed can itself
     * show as a change until the next declaration.
     */
    fun changedSinceDeclared(entranceId: UUID, on: LocalDate): List<DeclaredDataChange>
}

/** Which changes are undeclared, pure so it is proved without a database. */
object DeclaredDataChangeDays {
    // Rule: PM-BOOK-003
    // Rule: PM-BOOK-009
    fun of(
        declarations: List<BookDeclaration>,
        decisions: List<BookDeclarationDecision>,
        members: List<HouseholdMember>,
        animals: List<Animal>,
        rights: List<OwnerUserRights>,
        occupants: List<TemporaryOccupant>,
        on: LocalDate,
    ): List<DeclaredDataChange> {
        val answer = decisions.associateBy { it.declarationId }
        // accepted on [on]: entered as filed, or approved by then; it then counts from its filing date
        val declaredOn = declarations
            .filter { filed ->
                val decision = answer[filed.id]
                filed.filedOn <= on && (
                    !filed.awaitsApproval ||
                        (decision != null && decision.decidedOn <= on && decision.outcome == DeclarationOutcome.APPROVED.name)
                    )
            }
            .groupBy { it.unitId }
            .mapValues { (_, ofUnit) -> ofUnit.maxOf { it.filedOn } }

        fun change(unitId: UUID, kind: DeclaredDataChangeKind, day: LocalDate?) = day?.let { DeclaredDataChange(unitId, kind, it) }
        val changes = members.flatMap {
            listOf(
                // an imported stay began in the fee sheet, not in the declared data; its later move-out is a change
                change(it.unitId, DeclaredDataChangeKind.HOUSEHOLD_MEMBER_BEGAN, it.validFrom.takeIf { _ -> it.importId == null }),
                change(it.unitId, DeclaredDataChangeKind.HOUSEHOLD_MEMBER_ENDED, it.validTo),
            )
        } + animals.flatMap {
            listOf(
                change(it.unitId, DeclaredDataChangeKind.ANIMAL_BEGAN, it.validFrom),
                change(it.unitId, DeclaredDataChangeKind.ANIMAL_ENDED, it.validTo),
            )
        } + OwnerUserRightsInForce.on(rights, on).map {
            change(it.unitId, DeclaredDataChangeKind.OWNER_USER_RIGHT_BEGAN, it.agreedOn)
        } + occupants.filter { it.corrects == null }.map {   // a correction enters no new occupant
            // the day the book got the entry, not the stay's first day
            change(it.unitId, DeclaredDataChangeKind.TEMPORARY_OCCUPANT_ENTERED, LocalDate.parse(toSofiaDate(it.enteredAt)))
        }

        return changes.filterNotNull()
            .filter { change -> declaredOn[change.unitId]?.let { change.changedOn > it && change.changedOn <= on } == true }
            .groupBy { it.unitId }
            .values
            .map { ofUnit -> ofUnit.minWith(compareBy({ it.changedOn }, { it.kind })) }
            .sortedWith(compareBy({ it.changedOn }, { it.unitId }))
    }
}

@Component
class DeclaredDataChangesAdapter(
    private val declarations: BookDeclarationRepository,
    private val decisions: BookDeclarationDecisionRepository,
    private val household: HouseholdMemberRepository,
    private val animals: AnimalRepository,
    private val rights: OwnerUserRightsRepository,
    private val occupants: TemporaryOccupantRepository,
) : DeclaredDataChanges {
    // Rule: PM-BOOK-003
    @Transactional(readOnly = true)
    override fun changedSinceDeclared(entranceId: UUID, on: LocalDate): List<DeclaredDataChange> = DeclaredDataChangeDays.of(
        declarations.findByEntranceId(entranceId), decisions.findByEntranceId(entranceId), household.findByEntranceId(entranceId),
        animals.findByEntranceId(entranceId), rights.findByEntranceId(entranceId), occupants.findByEntranceId(entranceId), on,
    )
}
