package zues.app.registry

import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Why a part is common (ЗС чл. 38): by its nature — it serves the building as a whole or more than one unit
 * (общи по предназначение) — or because the owners agreed to hold it in common.
 */
enum class CommonPartNature { BY_NATURE, BY_AGREEMENT }

/**
 * The building type the catalogue is seeded for (PM-ORG-008). The rule names one distinction between types — the lift
 * shaft — so a type is a building with a lift or one without; nothing beyond the rule's own list is seeded.
 */
enum class StructureType { WITHOUT_LIFT, WITH_LIFT }

/**
 * One entry of a part's history (append-only, PM-SEC-004): the first entry is the part ([partId] = [id]); each later
 * one [corrects] the entry in force, and may [withdrawn] the part from the catalogue. [enteredBy] is null with sign-in off.
 */
data class CommonPartEntry(
    val id: UUID,
    val partId: UUID,
    val name: String,
    val nature: CommonPartNature,
    val costCentre: String?,
    val withdrawn: Boolean,
    val seeded: Boolean,
    val corrects: UUID?,
    val enteredBy: UUID?,
    val enteredAt: Instant,
)

/** A part as the catalogue holds it now: its entry in force. */
data class CommonPart(val partId: UUID, val name: String, val nature: CommonPartNature, val costCentre: String?, val seeded: Boolean, val entryId: UUID)

/** What the manager or the board enters: a part, or a part's correction. Absent [withdrawn] is false. */
data class RecordCommonPart(val name: String? = null, val nature: String? = null, val costCentre: String? = null, val withdrawn: Boolean? = null)

data class SeedCommonParts(val structureType: String? = null)

class CatalogueSeeded(message: String) : RuntimeException(message)

/** The pure reading of PM-ORG-008, proved without a database. */
object CommonPartCatalogue {
    /** The defaults the rule names, all common by nature: roof, façade, stairwell, and the lift shaft where there is a lift. */
    // Rule: PM-ORG-008
    fun seed(type: StructureType): List<String> =
        listOf("покрив", "фасада", "стълбище") + if (type == StructureType.WITH_LIFT) listOf("асансьорна шахта") else emptyList()

    /** Each part's entry in force — the one no other entry corrects — leaving out the parts it withdraws. */
    // Rule: PM-ORG-008
    fun inForce(entries: List<CommonPartEntry>): List<CommonPart> {
        val corrected = entries.mapNotNull { it.corrects }.toSet()
        return entries.filter { it.id !in corrected && !it.withdrawn }
            .sortedWith(compareBy({ it.name.lowercase() }, { it.partId }))
            .map { CommonPart(it.partId, it.name, it.nature, it.costCentre, it.seeded, it.id) }
    }

    /** The entry in force of [partId]; null with none. */
    fun current(entries: List<CommonPartEntry>, partId: UUID): CommonPartEntry? {
        val chain = entries.filter { it.partId == partId }
        val corrected = chain.mapNotNull { it.corrects }.toSet()
        return chain.singleOrNull { it.id !in corrected }
    }

    /** A name is held once among the parts in force, whatever its case; [except] is the part being corrected. */
    // Rule: PM-ORG-008
    fun requireFreeName(entries: List<CommonPartEntry>, name: String, except: UUID? = null) =
        require(inForce(entries).none { it.partId != except && it.name.equals(name, ignoreCase = true) }) {
            "PM-ORG-008: the catalogue already holds a part named '$name'"
        }
}

/**
 * The entrance's catalogue of common parts (Rule: PM-ORG-008): entered by the manager or the board (ENTER_BOOK), read by
 * anyone holding a role in the entrance (READ_UNITS) — it names nobody's data but who entered it. Writes into one
 * entrance run one after the other (the entrance row is locked), so a name is never held twice.
 */
@Service
class CommonParts(
    private val jdbc: JdbcTemplate,
    private val entrances: EntranceRepository,
    private val policy: Policy,
    private val clock: Clock,
    @Value("\${domuvai.auth.mode:}") mode: String = "",
) {
    private val open = mode.trim().equals("off", ignoreCase = true)

    // Rule: PM-ORG-008
    @Transactional(readOnly = true)
    fun catalogue(entranceId: UUID, who: Asking): List<CommonPart> {
        decide(Action.READ_UNITS, entranceId, who)
        return CommonPartCatalogue.inForce(entries(entranceId))
    }

    // Rule: PM-ORG-008
    // Rule: PM-SEC-004
    @Transactional(readOnly = true)
    fun history(entranceId: UUID, who: Asking): List<CommonPartEntry> {
        decide(Action.READ_UNITS, entranceId, who)
        return entries(entranceId)
    }

    /** Seeds an empty catalogue with the rule's defaults for [SeedCommonParts.structureType]; a catalogue with entries → 409. */
    // Rule: PM-ORG-008
    @Transactional
    fun seed(entranceId: UUID, command: SeedCommonParts, who: Asking): List<CommonPart> {
        decide(Action.ENTER_BOOK, entranceId, who)
        val type = enumOf<StructureType>(command.structureType, "the structure type, WITH_LIFT or WITHOUT_LIFT")
        lock(entranceId)
        if (entries(entranceId).isNotEmpty()) throw CatalogueSeeded("PM-ORG-008: the catalogue of entrance $entranceId has entries; it is seeded only empty")
        CommonPartCatalogue.seed(type).forEach { insert(entranceId, null, it, CommonPartNature.BY_NATURE, null, false, true, null, who) }
        return CommonPartCatalogue.inForce(entries(entranceId))
    }

    // Rule: PM-ORG-008
    // Rule: PM-SEC-004
    @Transactional
    fun add(entranceId: UUID, command: RecordCommonPart, who: Asking): CommonPart {
        decide(Action.ENTER_BOOK, entranceId, who)
        val (name, nature, costCentre) = particulars(command)
        require(command.withdrawn != true) { "PM-ORG-008: a new part is entered, not withdrawn" }
        lock(entranceId)
        CommonPartCatalogue.requireFreeName(entries(entranceId), name)
        val id = insert(entranceId, null, name, nature, costCentre, false, false, null, who)
        return CommonPartCatalogue.inForce(entries(entranceId)).single { it.partId == id }
    }

    /** A new entry correcting the part's entry in force: all its particulars restated, or its withdrawal. */
    // Rule: PM-ORG-008
    // Rule: PM-SEC-004
    @Transactional
    fun correct(entranceId: UUID, partId: UUID, command: RecordCommonPart, who: Asking): CommonPartEntry {
        decide(Action.ENTER_BOOK, entranceId, who)
        val withdrawn = command.withdrawn == true
        val given = if (withdrawn) null else particulars(command)
        lock(entranceId)
        val all = entries(entranceId)
        val current = CommonPartCatalogue.current(all, partId) ?: throw NoSuchElementException("no common part $partId in entrance $entranceId")
        require(!current.withdrawn) { "PM-ORG-008: part $partId is withdrawn from the catalogue" }
        // a withdrawal keeps the particulars it withdraws; a correction states them all
        val (name, nature, costCentre) = given ?: Triple(current.name, current.nature, current.costCentre)
        if (!withdrawn) CommonPartCatalogue.requireFreeName(all, name, except = partId)
        val id = insert(entranceId, partId, name, nature, costCentre, withdrawn, current.seeded, current.id, who)
        return entries(entranceId).single { it.id == id }
    }

    private fun particulars(command: RecordCommonPart): Triple<String, CommonPartNature, String?> {
        val name = command.name?.trim()?.takeIf { it.isNotEmpty() } ?: throw IllegalArgumentException("PM-ORG-008: a common part is named")
        return Triple(name, enumOf(command.nature, "the nature, BY_NATURE or BY_AGREEMENT"), command.costCentre?.trim()?.takeIf { it.isNotEmpty() })
    }

    private inline fun <reified E : Enum<E>> enumOf(text: String?, what: String): E =
        enumValues<E>().firstOrNull { it.name == text?.trim() } ?: throw IllegalArgumentException("PM-ORG-008: name $what, not '${text ?: ""}'")

    private fun lock(entranceId: UUID) {
        entrances.lockById(entranceId) ?: throw NoSuchElementException("no entrance $entranceId")
    }

    /** Appends one entry and returns its id; a part's first entry's id is the part's. */
    private fun insert(
        entranceId: UUID, partId: UUID?, name: String, nature: CommonPartNature, costCentre: String?,
        withdrawn: Boolean, seeded: Boolean, corrects: UUID?, who: Asking,
    ): UUID {
        val id = UUID.randomUUID()
        jdbc.update(
            """INSERT INTO registry.common_part_entry (id, entrance_id, part_id, name, nature, cost_centre, withdrawn, seeded, corrects, entered_by, entered_at)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            id, entranceId, partId ?: id, name, nature.name, costCentre, withdrawn, seeded, corrects, who.party,
            Timestamp.from(clock.instant().truncatedTo(ChronoUnit.MICROS)),
        )
        return id
    }

    private fun entries(entranceId: UUID): List<CommonPartEntry> = jdbc.query(
        """SELECT id, part_id, name, nature, cost_centre, withdrawn, seeded, corrects, entered_by, entered_at
             FROM registry.common_part_entry WHERE entrance_id = ? ORDER BY entered_at, id""",
        { rs, _ ->
            CommonPartEntry(
                rs.getObject("id", UUID::class.java), rs.getObject("part_id", UUID::class.java), rs.getString("name"),
                CommonPartNature.valueOf(rs.getString("nature")), rs.getString("cost_centre"), rs.getBoolean("withdrawn"),
                rs.getBoolean("seeded"), rs.getObject("corrects", UUID::class.java), rs.getObject("entered_by", UUID::class.java),
                rs.getTimestamp("entered_at").toInstant(),
            )
        },
        entranceId,
    )

    private fun decide(action: Action, entranceId: UUID, who: Asking) {
        if (open && who.login == null && who.party == null) return
        val decision = policy.decide(who, action, Resource.OfEntrance(entranceId), LocalDate.parse(toSofiaDate(clock.instant())))
        if (!decision.allowed) throw BookReadForbidden(decision.ruleId)
    }
}
