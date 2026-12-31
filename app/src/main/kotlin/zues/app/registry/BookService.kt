package zues.app.registry

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.util.UUID

/**
 * Assembles the Book of the Condominium (PM-BOOK-001/002) as a read over the registry's own record —
 * units, titles/parties, household and non-use. Nothing is stored: the book is derived on demand, so
 * it can never drift from the data it reports (one fact, one home). Ownership and household resolve
 * **as of** the book's date, never today (PM-ORG-011); parties appear by name only (PM-BOOK-011).
 */
@Service
class BookService(
    private val units: PropertyUnitRepository,
    private val ownership: OwnershipService,
    private val household: HouseholdMemberRepository,
    private val absences: AbsenceDeclarationRepository,
    private val entrances: EntranceRepository,
    private val identities: PartyIdentities,
    private val ownerUserRights: OwnerUserRightsRepository,
    private val temporaryOccupants: TemporaryOccupantRepository,
) {
    // Rule: PM-BOOK-002, PM-BOOK-011
    @Transactional(readOnly = true)
    fun forEntrance(entranceId: UUID, on: LocalDate): CondominiumBook {
        if (!entrances.existsById(entranceId)) throw NoSuchElementException("no entrance $entranceId")
        val ownersByUnit = ownership.ownersAsOf(entranceId, on).groupBy { it.unitId }
        val residents = household.findByEntranceId(entranceId).filter { current(it.validFrom, it.validTo, on) }
        // Rule: PM-BOOK-002 — the agreed owner–user rights in force on the book's date
        val rights = OwnerUserRightsInForce.on(ownerUserRights.findByEntranceId(entranceId), on)
        val named = residents.mapNotNull { it.partyId } + rights.flatMap { listOf(it.ownerPartyId, it.userPartyId) }
        val nameById = identities.names(named)
        val rightsByUnit = rights.groupBy { it.unitId }
        // Rule: PM-BOOK-002 — the temporary occupants on record on the book's date, by display name only (PM-BOOK-011)
        val occupantsByUnit = TemporaryOccupantsOnRecord.on(temporaryOccupants.findByEntranceId(entranceId), on).groupBy { it.unitId }
        val householdByUnit = residents.groupBy { it.unitId }
        val entries = units.findByEntranceId(entranceId).map { unit ->
            val parties = (ownersByUnit[unit.id] ?: emptyList())
                .map { BookParty(it.partyId, it.partyName, it.titleRole, it.share.toPlainString()) }
            val ownerNames = parties.filter { it.role == TitleRole.OWN.name }.map { it.name }
            val members = (householdByUnit[unit.id] ?: emptyList())
                .sortedWith(compareBy({ it.validFrom }, { it.id.toString() }))
                .map { BookMember(it.id, it.partyId, it.partyId?.let(nameById::get), it.isChildUnder6, it.validFrom, it.validTo) }
            val nonUse = absences.findByUnitId(unit.id).map { BookNonUse(it.absentFrom, it.absentTo) }
            BookUnitEntry(
                unitId = unit.id,
                designation = unit.designation,
                builtAreaM2 = unit.areaM2?.toPlainString(),
                idealParts = unit.idealPartsPct.toPlainString(),
                parties = parties,
                householdCount = members.size,
                household = members,
                nonUse = nonUse,
                complete = BookCompleteness.complete(unit.idealPartsPct.toPlainString(), ownerNames),
                ownerUserRights = rightsByUnit[unit.id].orEmpty().map {
                    BookOwnerUserRights(it.id, it.agreedOn, it.ownerPartyId, nameById[it.ownerPartyId], it.userPartyId, nameById[it.userPartyId], it.terms, it.documentRef)
                },
                // Rule: PM-BOOK-010 — a stay the retention anonymised names no one, so the list of names leaves it out
                temporaryOccupants = occupantsByUnit[unit.id].orEmpty().mapNotNull { o -> o.displayName?.let { BookTemporaryOccupant(o.id, it, o.from, o.to) } },
            )
        }
        return CondominiumBook(entranceId, on, entries, complete = entries.isNotEmpty() && entries.all { it.complete })
    }

    /** In residence on [on]: the half-open interval [validFrom, validTo) contains it. */
    private fun current(from: LocalDate, to: LocalDate?, on: LocalDate) = from <= on && (to == null || on < to)
}
