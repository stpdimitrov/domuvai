package zues.app.registry

import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.util.UUID

/**
 * The registry's published answer for another module: the days an entrance's ownership changed hands. A change is an
 * owner's title (OWN) beginning on a unit that already had an owner's title beginning earlier — a later buyer, the one
 * an unregistered closed-complex contract is not opposable to (Rule: PM-ORG-007). The unit's first owners, entered
 * when the book was opened, are no change. A right of use (USR) is no change of ownership.
 */
interface OwnershipChanges {
    /** The distinct days, ascending and on or before [through], on which an owner's title of the entrance began as a change. */
    // Rule: PM-ORG-007
    fun changedOn(entranceId: UUID, through: LocalDate): List<LocalDate>
}

/** Which days were ownership changes, pure so it is proved without a database. */
object OwnershipChangeDays {
    // Rule: PM-ORG-007
    fun of(titles: List<Title>, through: LocalDate): List<LocalDate> =
        titles.filter { it.titleRole == TitleRole.OWN.name }
            .groupBy { it.unitId }
            .values
            .flatMap { ofUnit ->
                val first = ofUnit.minOf { it.validFrom }
                ofUnit.map { it.validFrom }.filter { it > first && it <= through }
            }
            .distinct()
            .sorted()
}

@Component
class OwnershipChangesAdapter(private val titles: TitleRepository) : OwnershipChanges {
    // Rule: PM-ORG-007
    @Transactional(readOnly = true)
    override fun changedOn(entranceId: UUID, through: LocalDate): List<LocalDate> =
        OwnershipChangeDays.of(titles.findByEntranceId(entranceId), through)
}
