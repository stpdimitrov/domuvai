package zues.app.identity_org

import org.springframework.stereotype.Service
import java.time.LocalDate
import java.util.UUID

/** The entrance's owners' association as registered on a day: its agreement, and the BULSTAT registration that stands. */
data class RegisteredAssociation(val agreementId: UUID, val name: String, val bulstatCode: String, val agreedOn: LocalDate, val registeredOn: LocalDate)

/**
 * Whether the entrance has an owners' association registered on a day — what a module that must require one reads
 * (Rule: PM-MNT-012). Agreed and registered with BULSTAT on or before that day (PM-GOV-013, PM-REG-005); null otherwise.
 * It asks no policy — a module that calls it has decided who may see what it makes of the answer.
 */
@Service
class AssociationReading(private val store: AssociationStore) {

    // Rule: PM-MNT-012
    // Rule: PM-REG-005
    fun registeredOn(entranceId: UUID, day: LocalDate): RegisteredAssociation? {
        val agreement = store.of(entranceId)?.takeIf { !it.agreedOn.isAfter(day) } ?: return null
        val bulstat = agreement.bulstat?.takeIf { !it.registeredOn.isAfter(day) } ?: return null
        return RegisteredAssociation(agreement.agreementId, agreement.name, bulstat.code, agreement.agreedOn, bulstat.registeredOn)
    }
}
