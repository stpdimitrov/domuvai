package zues.app.registry

import java.time.LocalDate
import java.util.UUID
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.PlaintextToSeal

/**
 * An animal kept in a unit — its own section of the book, entered from the owner's
 * declaration with veterinary passport data (Rule: PM-BOOK-005). Each counts as one
 * occupant-equivalent in a per-person charge (Rule: PM-FEE-009). Effective-dated like a
 * resident; one with no `validTo` is current.
 */
data class Animal(
    val id: UUID,
    val entranceId: UUID,
    val unitId: UUID,
    val species: String,
    val vetPassportNo: String?,
    val validFrom: LocalDate,
    val validTo: LocalDate?,
    /** The day the system recorded the move-out; the retention window never starts before it (PM-BOOK-010). */
    val endRecordedOn: LocalDate? = null,
)

/** A veterinary passport's number is personal data: it leads to whoever keeps the animal (PM-SEC-005, PM-SEC-010; ADR-017 §2.3). */
internal val VET_PASSPORT = PersonalField("registry.animal.vet_passport_no")

/** The one way into the table: the passport number written sealed, read opened. */
interface AnimalRepository {
    fun insert(animal: Animal): Animal

    /** The move-out and the retention pass: the stay's end, and the passport number as it now is — sealed, or none. */
    fun update(animal: Animal): Animal
    fun findById(id: UUID): Animal?
    fun findByUnitId(unitId: UUID): List<Animal>
    fun findByEntranceId(entranceId: UUID): List<Animal>
}

@Component
class JdbcAnimals(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : AnimalRepository {
    // Rule: PM-SEC-010 — the passport number sealed under the animal's entrance's key
    override fun insert(animal: Animal): Animal {
        jdbc.update(
            """INSERT INTO registry.animal (id, entrance_id, unit_id, species, vet_passport_no_sealed, valid_from, valid_to, end_recorded_on)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?)""",
            animal.id, animal.entranceId, animal.unitId, animal.species,
            animal.vetPassportNo?.let { cipher.seal(animal.entranceId, VET_PASSPORT, it) },
            animal.validFrom, animal.validTo, animal.endRecordedOn,
        )
        return animal
    }

    // Rule: PM-SEC-010 — a number still held in plaintext is sealed by the same write
    override fun update(animal: Animal): Animal {
        jdbc.update(
            "UPDATE registry.animal SET vet_passport_no = NULL, vet_passport_no_sealed = ?, valid_to = ?, end_recorded_on = ? WHERE id = ?",
            animal.vetPassportNo?.let { cipher.seal(animal.entranceId, VET_PASSPORT, it) }, animal.validTo, animal.endRecordedOn, animal.id,
        )
        return animal
    }

    override fun findById(id: UUID): Animal? = read("id", id).singleOrNull()

    override fun findByUnitId(unitId: UUID) = read("unit_id", unitId)

    override fun findByEntranceId(entranceId: UUID) = read("entrance_id", entranceId)

    // Rule: PM-SEC-010 — opened under the row's own entrance; a row not yet sealed is read as it stands
    private fun read(column: String, id: UUID): List<Animal> = jdbc.query(
        """SELECT id, entrance_id, unit_id, species, vet_passport_no, vet_passport_no_sealed, valid_from, valid_to, end_recorded_on
             FROM registry.animal WHERE $column = ?""",
        { rs, _ ->
            val entranceId = rs.getObject(2, UUID::class.java)
            Animal(
                rs.getObject(1, UUID::class.java), entranceId, rs.getObject(3, UUID::class.java), rs.getString(4),
                rs.getBytes(6)?.let { cipher.open(entranceId, VET_PASSPORT, it) } ?: rs.getString(5),
                rs.getObject(7, LocalDate::class.java), rs.getObject(8, LocalDate::class.java), rs.getObject(9, LocalDate::class.java),
            )
        },
        id,
    )
}

/**
 * The animals' passport numbers written in plaintext before the field cipher (PM-SEC-010, ADR-017 §2.3), sealed in place by the one-off
 * `DOMUVAI_SEAL_EXISTING=1` command.
 */
@Component
class AnimalPassportsToSeal(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : PlaintextToSeal {
    override val what = "registry.animal (vet_passport_no)"

    private class Plain(val id: UUID, val entranceId: UUID, val value: String)

    // Rule: PM-SEC-010
    @Transactional
    override fun sealExisting(): Int = jdbc.query(
        "SELECT id, entrance_id, vet_passport_no FROM registry.animal WHERE vet_passport_no IS NOT NULL ORDER BY valid_from, id FOR UPDATE",
        { rs, _ -> Plain(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getString(3)) },
    ).sumOf { row ->
        val updated = jdbc.update(
            "UPDATE registry.animal SET vet_passport_no = NULL, vet_passport_no_sealed = ? WHERE id = ? AND vet_passport_no_sealed IS NULL",
            sealedAndOpened(cipher, row.entranceId, VET_PASSPORT, row.value), row.id,
        )
        // a row nothing was changed for stops the command, and the transaction rolls every row back
        check(updated == 1) { "the registry.animal row ${row.id} was not sealed: the table let no change through; nothing is sealed" }
        updated
    }
}
