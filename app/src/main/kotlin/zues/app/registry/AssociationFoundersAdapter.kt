package zues.app.registry

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.identity_org.AssociationFounders
import zues.app.identity_org.FoundersHolding
import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

/**
 * The answer [AssociationFounders] asks for, from the registry's published [Holdings] and the entrance's management form:
 * each asked party's ideal parts as an owner on the day asked (Rule: PM-ORG-011), summed exactly over its titles
 * (PM-ORG-004), and the over-held units among theirs, which the founding refuses to weigh (PM-ORG-005).
 */
@Service
class AssociationFoundersAdapter(private val holdings: Holdings, private val entrances: EntranceRepository) : AssociationFounders {

    // Rule: PM-GOV-011
    @Transactional(readOnly = true)
    override fun held(entranceId: UUID, partyIds: Set<UUID>, on: LocalDate): FoundersHolding {
        val form = entrances.findById(entranceId).orElse(null)?.managementForm ?: return FoundersHolding(null, emptyMap(), emptyList())
        val owned = holdings.inForce(entranceId, on, TitleRole.OWN)
        val theirs = owned.holdings.filter { it.partyId in partyIds }
        val pct = theirs.groupBy { it.partyId }.mapValues { (_, hs) -> hs.fold(BigDecimal.ZERO) { sum, h -> sum + BigDecimal(h.idealParts) } }
        val overHeld = theirs.map { it.unitId }.distinct().filter { it in owned.overHeldUnitIds }
        return FoundersHolding(form, pct, overHeld)
    }
}
