package zues.app.registry

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.PlaintextToSeal
import java.sql.Timestamp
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
 * sign-in off. The display name is personal data: stored only sealed (PM-SEC-010), so no repository maps the table.
 */
data class TemporaryOccupant(
    val id: UUID,
    val entranceId: UUID,
    val unitId: UUID,
    /** null once the retention has anonymised the entry (PM-BOOK-010) */
    val displayName: String?,
    val from: LocalDate,
    val to: LocalDate,
    val corrects: UUID?,
    val enteredBy: UUID?,
    val enteredAt: Instant,
)

/** A temporary occupant's display name is personal data (PM-SEC-005, PM-SEC-010; ADR-017 §2.3). No look-up reads it by value. */
internal val TEMPORARY_OCCUPANT_DISPLAY_NAME = PersonalField("registry.temporary_occupant.display_name")

/** The one way into the table: entries written with the name sealed, read with it opened. */
interface TemporaryOccupantRepository {
    fun insert(entry: TemporaryOccupant): TemporaryOccupant
    fun findByEntranceId(entranceId: UUID): List<TemporaryOccupant>
    fun findByUnitId(unitId: UUID): List<TemporaryOccupant>
}

@Component
class JdbcTemporaryOccupants(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : TemporaryOccupantRepository {
    // Rule: PM-SEC-010 — the name sealed under the entry's entrance's key
    override fun insert(entry: TemporaryOccupant): TemporaryOccupant {
        jdbc.update(
            """INSERT INTO registry.temporary_occupant (id, entrance_id, unit_id, display_name_sealed, stay_from, stay_to, corrects, entered_by, entered_at)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            entry.id, entry.entranceId, entry.unitId, cipher.seal(entry.entranceId, TEMPORARY_OCCUPANT_DISPLAY_NAME, requireNotNull(entry.displayName)),
            entry.from, entry.to, entry.corrects, entry.enteredBy, Timestamp.from(entry.enteredAt),
        )
        return entry
    }

    override fun findByEntranceId(entranceId: UUID) = read("entrance_id", entranceId)

    override fun findByUnitId(unitId: UUID) = read("unit_id", unitId)

    // Rule: PM-SEC-010 — opened under the row's own entrance; a row not yet sealed is read as it stands
    private fun read(column: String, id: UUID): List<TemporaryOccupant> = jdbc.query(
        """SELECT id, entrance_id, unit_id, display_name, display_name_sealed, stay_from, stay_to, corrects, entered_by, entered_at
             FROM registry.temporary_occupant WHERE $column = ?""",
        { rs, _ ->
            val entranceId = rs.getObject(2, UUID::class.java)
            TemporaryOccupant(
                rs.getObject(1, UUID::class.java), entranceId, rs.getObject(3, UUID::class.java),
                rs.getBytes(5)?.let { cipher.open(entranceId, TEMPORARY_OCCUPANT_DISPLAY_NAME, it) } ?: rs.getString(4),
                rs.getObject(6, LocalDate::class.java), rs.getObject(7, LocalDate::class.java),
                rs.getObject(8, UUID::class.java), rs.getObject(9, UUID::class.java), rs.getTimestamp(10).toInstant(),
            )
        },
        id,
    )
}

/**
 * The temporary occupants' names written in plaintext before the field cipher (PM-SEC-010, ADR-017 §2.3), sealed in place
 * by the one-off `DOMUVAI_SEAL_EXISTING=1` command — the one change the table's trigger lets through, once.
 */
@Component
class TemporaryOccupantsToSeal(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : PlaintextToSeal {
    override val what = "registry.temporary_occupant (display_name)"

    private class Plain(val id: UUID, val entranceId: UUID, val displayName: String)

    // Rule: PM-SEC-010
    @Transactional
    override fun sealExisting(): Int = jdbc.query(
        "SELECT id, entrance_id, display_name FROM registry.temporary_occupant WHERE display_name IS NOT NULL ORDER BY entered_at, id FOR UPDATE",
        { rs, _ -> Plain(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getString(3)) },
    ).sumOf { row ->
        val updated = jdbc.update(
            "UPDATE registry.temporary_occupant SET display_name = NULL, display_name_sealed = ? WHERE id = ? AND display_name_sealed IS NULL",
            sealedAndOpened(cipher, row.entranceId, TEMPORARY_OCCUPANT_DISPLAY_NAME, row.displayName), row.id,
        )
        // a row nothing was changed for stops the command, and the transaction rolls every row back
        check(updated == 1) { "the temporary occupant entry ${row.id} was not sealed: the table let no change through; nothing is sealed" }
        updated
    }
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
        return occupants.insert(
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
