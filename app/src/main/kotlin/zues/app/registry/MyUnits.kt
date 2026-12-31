package zues.app.registry

import org.springframework.stereotype.Service
import zues.app.EntranceScope
import zues.app.policy.Asking
import zues.app.policy.Role
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/**
 * One unit the asker holds or lives in on a date, in one role: where it is, what it is, and — for a title — the asker's own
 * share of it; an occupant holds none, so the share and ideal parts are null. It carries
 * ids, the designation, the type, the entrance's label and numbers — no identity number, no address, no person's name
 * (Rule: PM-BOOK-011), and nothing of any co-owner (Rule: PM-SEC-002).
 */
data class MyUnit(
    val entranceId: UUID,
    val entranceLabel: String,
    val unitId: UUID,
    val designation: String,
    val unitType: String,
    val titleRole: String,          // OWN | USR | OCC
    val share: String?,             // the asker's own share, exact decimal in (0, 1]; null for OCC
    val idealParts: String?,        // the unit's ideal parts × that share, exact; null for OCC
    val idealPartsSource: String?,  // DECLARED | DERIVED; null for OCC
)

/**
 * Which units are mine: the asker's own titles in force on a date, and the units the book's household says they live in
 * then — the occupant's role as the policy derives it ([HouseholdRoles], ADR-002), never a copy. A person who holds a
 * title and lives there gets one row per role. Titles are looked up by the asker's party in the query. The OCC rows come
 * from [HouseholdRoles], which loads the entrance's whole household and filters it by party in memory; only the asker's
 * own units are returned (Rule: PM-SEC-002).
 */
@Service
class MyUnits(
    private val titles: TitleRepository,
    private val units: PropertyUnitRepository,
    private val entrances: EntranceRepository,
    private val household: HouseholdMemberRepository,
    private val occupancy: HouseholdRoles,
) {

    // Rule: PM-ORG-011
    // Rule: PM-ORG-005
    // Rule: PM-SEC-002
    // Rule: PM-SEC-001
    // Rule: PM-BOOK-011
    // Rule: PM-PMC-007
    fun of(party: UUID, on: LocalDate): List<MyUnit> {
        // The path names no entrance. The scope is the entrances of the asker's own titles and household entries — looked
        // up, party-filtered, in a named SYSTEM scope — never every entrance; each read below then runs under row-level
        // security in it.
        val (titled, lived) = EntranceScope.within(EntranceScope.System("the entrances of the asker's own titles and household entries")) {
            titles.findByPartyId(party).mapTo(mutableSetOf()) { it.entranceId } to
                household.findByPartyId(party).mapTo(mutableSetOf()) { it.entranceId }
        }
        if (titled.isEmpty() && lived.isEmpty()) return emptyList()
        return EntranceScope.within(EntranceScope.Entrances(titled + lived)) {
            (read(party, on) + occupied(party, on, lived)).sortedWith(compareBy({ it.entranceLabel }, { it.designation }, { it.titleRole }))
        }
    }

    /** The units the asker lives in on the day: whatever [HouseholdRoles] grants them OCC of, entrance by entrance. */
    // Rule: PM-SEC-002, PM-SEC-001
    private fun occupied(party: UUID, on: LocalDate, lived: Set<UUID>): List<MyUnit> {
        val held = lived.flatMap { occupancy.held(Asking(null, party), it, on) }
        if (held.isEmpty()) return emptyList()
        val unitById = units.findAllById(held.flatMap { it.units }.toSet()).associateBy { it.id }
        val entranceById = entrances.findAllById(held.map { it.entranceId }.toSet()).associateBy { it.id }
        return held.flatMap { role ->
            val entrance = entranceById[role.entranceId] ?: return@flatMap emptyList()
            role.units.mapNotNull { id ->
                val unit = unitById[id]?.takeIf { it.entranceId == role.entranceId } ?: return@mapNotNull null   // filed under another entrance's unit: nobody's
                MyUnit(entrance.id, entrance.label, unit.id, unit.designation, unit.unitType, Role.OCC.name, null, null, null)
            }
        }
    }

    private fun read(party: UUID, on: LocalDate): List<MyUnit> {
        val inForce = titles.findByPartyId(party)
            .filter { it.partyId == party && it.validFrom <= on && (it.validTo == null || on < it.validTo) }
        if (inForce.isEmpty()) return emptyList()
        val unitById = units.findAllById(inForce.map { it.unitId }.toSet()).associateBy { it.id }
        val entranceById = entrances.findAllById(unitById.values.map { it.entranceId }.toSet()).associateBy { it.id }
        return inForce
            .groupBy { it.unitId to it.titleRole }                    // two titles of one role over a unit are one holding
            .mapNotNull { (key, held) ->
                val unit = unitById[key.first] ?: return@mapNotNull null
                val entrance = entranceById[unit.entranceId] ?: return@mapNotNull null
                if (held.any { it.entranceId != unit.entranceId }) return@mapNotNull null      // a title filed under another entrance's unit is nobody's
                val share = held.fold(BigDecimal.ZERO) { sum, title -> sum + title.share }
                MyUnit(entrance.id, entrance.label, unit.id, unit.designation, unit.unitType, key.second,
                    plain(share), plain(unit.idealPartsPct * share), unit.idealPartsSource)
            }
    }

    /** An exact decimal with no padding zeros and no exponent: 6.250000 → "6.25". */
    private fun plain(value: BigDecimal): String = value.stripTrailingZeros().toPlainString()
}
