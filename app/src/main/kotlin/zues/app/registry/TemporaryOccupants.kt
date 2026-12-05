package zues.app.registry

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Column
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * An entry of the book recording a temporary occupant of a unit (PM-BOOK-002 "temporary occupants"; the owner,
 * 2026-12-05, "Record any, no threshold"): a display name and the stay's first and last day. Any stay is recorded — no
 * rule gives a stay-length cut-off, so none exists. A display name only: no identity number, no address (PM-BOOK-011).
 * Append-only (PM-SEC-004): an entry is never edited; a correction is a new entry that names the one it [corrects], and
 * the corrected one leaves the book. [enteredBy] and [enteredAt] say who entered it and when — null [enteredBy] with
 * sign-in off.
 */
@Table("temporary_occupant")
data class TemporaryOccupant(
    @Id val id: UUID,
    val entranceId: UUID,
    val unitId: UUID,
    val displayName: String,
    @Column("stay_from") val from: LocalDate,
    @Column("stay_to") val to: LocalDate,
    val corrects: UUID?,
    val enteredBy: UUID?,
    val enteredAt: Instant,
)

interface TemporaryOccupantRepository : ListCrudRepository<TemporaryOccupant, UUID> {
    fun findByEntranceId(entranceId: UUID): List<TemporaryOccupant>
    fun findByUnitId(unitId: UUID): List<TemporaryOccupant>
}

/** What the manager or the board enters. [corrects] names the entry it replaces. */
data class RecordTemporaryOccupant(
    val displayName: String?,
    val from: LocalDate?,
    val to: LocalDate?,
    val corrects: UUID? = null,
)

/** The longest display name kept — a bound on a short text, no legal number. */
const val TEMPORARY_OCCUPANT_NAME_MAX = 200

/** The book's entries of temporary occupants (PM-BOOK-002): entered once each, never changed. */
@Service
class TemporaryOccupantEntries(
    private val units: PropertyUnitRepository,
    private val occupants: TemporaryOccupantRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val clock: Clock,
) {
    /** Everything is checked before anything is stored; a refusal is an [IllegalArgumentException] naming the rule. */
    // Rule: PM-BOOK-002
    // Rule: PM-SEC-004
    @Transactional
    fun record(entranceId: UUID, unitId: UUID, entry: RecordTemporaryOccupant, enteredBy: UUID?): UUID {
        // one answer whether the unit is missing or in another entrance: a manager here learns nothing of other entrances
        units.findById(unitId).orElse(null)?.takeIf { it.entranceId == entranceId }
            ?: throw NoSuchElementException("no unit $unitId in entrance $entranceId")
        val name = entry.displayName?.trim().orEmpty()
        require(name.isNotEmpty() && name.length <= TEMPORARY_OCCUPANT_NAME_MAX) { "PM-BOOK-002: the display name is a text of 1 to $TEMPORARY_OCCUPANT_NAME_MAX characters" }
        val from = requireNotNull(entry.from) { "PM-BOOK-002: the entry is dated the stay's first day" }
        val to = requireNotNull(entry.to) { "PM-BOOK-002: the entry is dated the stay's last day" }
        require(from <= to) { "PM-BOOK-002: the stay ends on or after the day it began" }
        entry.corrects?.let { earlier ->
            val ofUnit = occupants.findByUnitId(unitId)
            require(ofUnit.any { it.id == earlier && it.entranceId == entranceId }) { "PM-BOOK-002: no entry $earlier of unit $unitId to correct" }
            // two corrections of one entry would leave the book two answers; the table's unique key refuses a concurrent second
            require(ofUnit.none { it.corrects == earlier }) { "PM-BOOK-002: entry $earlier is already corrected" }
        }
        return aggregates.insert(
            TemporaryOccupant(
                id = UUID.randomUUID(),
                entranceId = entranceId,
                unitId = unitId,
                displayName = name,
                from = from,
                to = to,
                corrects = entry.corrects,
                enteredBy = enteredBy,
                enteredAt = clock.instant().truncatedTo(ChronoUnit.MICROS),
            ),
        ).id
    }
}

/** Which entries the book shows on a day, pure so it is proved without a database. */
object TemporaryOccupantsOnRecord {
    /** Stays begun on or before [on] that no entry begun that day or earlier corrects: a later correction does not rewrite what stood on [on]. */
    // Rule: PM-BOOK-002
    fun on(entries: List<TemporaryOccupant>, on: LocalDate): List<TemporaryOccupant> {
        val corrected = entries.filter { it.from <= on }.mapNotNull { it.corrects }.toSet()
        return entries.filter { it.from <= on && it.id !in corrected }.sortedWith(compareBy({ it.from }, { it.enteredAt }))
    }
}
