package zues.app.identity_org

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.policy.Role
import java.time.LocalDate
import java.util.UUID

/** A manager's or the board chair's mandate that has ended on record, the party who held it, and the first day it no longer counts. */
data class EndedKeeping(val mandateId: UUID, val partyId: UUID, val role: Role, val validFrom: LocalDate, val endedOn: LocalDate)

/**
 * Whose keeping of the entrance's book and fund has ended (Rule: PM-GOV-018) — `identity_org`'s published answer, so
 * that compliance asks it instead of reading mandates its own way. The keeper is the manager (BM) or the chair of the
 * management board. A keeping has ended where [Mandate.endsOnRecord] names a day on or before [on]: an end recorded, or
 * a successor begun (PM-GOV-004). A manager or board past `validTo` with nobody to follow continues, so it has not ended.
 * One whose holder keeps the book again on the day it ended — re-elected, or the manager who now chairs the board — has
 * handed nothing over, so it is left out. A mandate that names no party (a firm's) has nobody to hand over and is left out.
 */
@Service
class EndedMandates(private val mandates: MandateStore) {

    // Rule: PM-GOV-018
    @Transactional(readOnly = true)
    fun endedBy(entranceId: UUID, on: LocalDate): List<EndedKeeping> {
        val all = mandates.ofEntrance(entranceId)
        return all.filter { it.keeps() && it.partyId != null }.mapNotNull { m ->
            val ended = m.endsOnRecord(all)?.takeUnless { it.isAfter(on) } ?: return@mapNotNull null
            if (all.any { it.id != m.id && it.partyId == m.partyId && it.keeps() && it.inForceOn(ended, all) }) return@mapNotNull null
            EndedKeeping(m.id, m.partyId!!, m.role!!, m.validFrom, ended)
        }
    }

    private fun Mandate.keeps() = role == Role.BM || (role == Role.MB && chair)
}
