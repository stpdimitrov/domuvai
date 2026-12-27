package zues.app.registry

import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.kernel.toSofiaDate
import java.math.BigDecimal
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/** Register a party the book of [entranceId] will record (Rule: PM-BOOK-002) — and only that book (PM-ORG-001, ADR-005). Identity is optional. */
data class RegisterParty(
    val entranceId: UUID,
    val fullName: String,
    val idType: String? = null,
    val idValue: String? = null,
)

/** Assign a party a title over a unit (Rule: PM-ORG-005, PM-ORG-011). `validFrom` defaults to today
 *  in Sofia (PM-SYS-004); `validTo` bounds it — a sale ends the seller's title on the day the buyer's begins. */
data class AssignTitle(
    val partyId: UUID,
    val titleRole: String,
    val share: String = "1",
    val validFrom: String? = null,
    val validTo: String? = null,
)

/**
 * The owner or user of a unit as of a date — the resident-visible view. It carries the party's
 * name and own id; identity numbers never appear in a list other residents can read (Rule: PM-BOOK-011).
 */
data class OwnerView(
    val unitId: UUID,
    val partyId: UUID,
    val partyName: String,
    val titleRole: String,
    val share: BigDecimal,
)

/**
 * Parties and their titles over units — who a charge is owed by. Ownership is effective-dated, so
 * the liable party resolves **as of** the charge, vote or arrears date, never as of today (Rule:
 * PM-ORG-011). A co-owned unit is several titles that split by share (Rule: PM-ORG-005).
 */
/** A title holder's voting weight in an entrance on a date, for one role (Rule: PM-ORG-004). */
data class VotingWeight(val partyId: UUID, val titleRole: String, val idealPartsPct: BigDecimal)

@Service
class OwnershipService(
    private val aggregates: JdbcAggregateTemplate,
    private val parties: PartyRepository,
    private val titles: TitleRepository,
    private val units: PropertyUnitRepository,
    private val clock: Clock,
    private val identities: PartyIdentities,
) {
    // Rule: PM-ORG-001 — a party is registered in one entrance, and only that entrance's book may name it (ADR-005)
    // Rule: PM-SEC-010 — its name and identity number are stored sealed, under that entrance's key
    @Transactional
    fun registerParty(command: RegisterParty): UUID {
        require(command.fullName.isNotBlank()) { "fullName must not be blank" }
        command.idType?.let { enumValueOf<IdType>(it) }   // unknown id type -> 400
        if (!aggregates.existsById(command.entranceId, Entrance::class.java)) throw NoSuchElementException("no entrance ${command.entranceId}")
        return identities.register(NewParty(UUID.randomUUID(), command.entranceId, command.fullName, command.idType, command.idValue))
    }

    // Rule: PM-ORG-001
    @Transactional
    fun assignTitle(entranceId: UUID, unitId: UUID, command: AssignTitle): UUID {
        // one answer whether the unit is missing or in another entrance: a manager here learns nothing of other entrances
        units.findById(unitId).orElse(null)?.takeIf { it.entranceId == entranceId }
            ?: throw NoSuchElementException("no unit $unitId in entrance $entranceId")
        // Rule: PM-ORG-001 — a party holds titles only in its own entrance (ADR-005); one of another entrance is answered as
        // one unknown: an id from elsewhere tells nothing
        require(parties.findById(command.partyId).orElse(null)?.entranceId == entranceId) { "PM-ORG-001: no party ${command.partyId}" }
        val role = enumValueOf<TitleRole>(command.titleRole)                  // unknown role -> 400
        val share = BigDecimal(command.share)
        require(share > BigDecimal.ZERO && share <= BigDecimal.ONE) {         // Rule: PM-ORG-005
            "share must be within (0, 1]: ${command.share}"
        }
        val from = command.validFrom?.let { LocalDate.parse(it) } ?: LocalDate.parse(toSofiaDate(clock.instant()))
        val to = command.validTo?.let { LocalDate.parse(it) }
        require(to == null || to > from) { "validTo ($to) must be after validFrom ($from)" }
        return aggregates.insert(
            Title(
                id = UUID.randomUUID(),
                entranceId = entranceId,
                unitId = unitId,
                partyId = command.partyId,
                titleRole = role.name,
                share = share,
                validFrom = from,
                validTo = to,
            ),
        ).id
    }

    /**
     * The entrance's titles in force on [on] (Rule: PM-ORG-011), each with its party's name — never
     * an identity number (Rule: PM-BOOK-011).
     */
    @Transactional(readOnly = true)
    fun ownersAsOf(entranceId: UUID, on: LocalDate): List<OwnerView> {
        val current = titles.findByEntranceId(entranceId).filter { inForce(it.validFrom, it.validTo, on) }
        val nameById = identities.names(current.map { it.partyId })
        return current.map { OwnerView(it.unitId, it.partyId, nameById[it.partyId] ?: "?", it.titleRole, it.share) }
    }

    /**
     * Each title holder's voting weight in [entranceId] on [on]: the sum, over their titles in force
     * that day, of the unit's ideal parts × the title's share — never a count of units (Rule:
     * PM-ORG-004) — so a co-owned unit's weight is split by share, not counted twice (Rule:
     * PM-ORG-005). Reported per role: who may vote, and a lawfully adopted per-unit fee key, are the
     * assembly's to decide. Exact decimals throughout (ADR-006).
     */
    @Transactional(readOnly = true)
    fun votingWeights(entranceId: UUID, on: LocalDate): List<VotingWeight> {
        val parts = units.findByEntranceId(entranceId).associate { it.id to it.idealPartsPct }
        return titles.findByEntranceId(entranceId)
            .filter { inForce(it.validFrom, it.validTo, on) }
            .groupBy { it.partyId to it.titleRole }
            .map { (holder, held) -> VotingWeight(holder.first, holder.second, held.sumOf { parts.getValue(it.unitId) * it.share }) }
            .sortedWith(compareByDescending<VotingWeight> { it.idealPartsPct }.thenBy { it.partyId })
    }

    /** In force on [on]: the half-open interval [validFrom, validTo) contains it. */
    private fun inForce(from: LocalDate, to: LocalDate?, on: LocalDate) = from <= on && (to == null || on < to)
}
