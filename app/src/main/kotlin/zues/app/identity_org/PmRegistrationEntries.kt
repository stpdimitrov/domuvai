package zues.app.identity_org

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.util.UUID

/**
 * A firm's (`PMC`) mandate of the entrance and the register entry that stands for it (Rule: PM-PMC-002): the one
 * recorded last, or null where none is. [endsOn] is the first day the mandate no longer counts — its term's end, an end
 * recorded or a successor begun, whichever comes first (a firm's mandate does not continue, PM-PMC-006).
 */
data class FirmRegistration(
    val mandateId: UUID, val validFrom: LocalDate, val validTo: LocalDate, val endsOn: LocalDate?, val entry: PmRegistrationEntry?,
    /** Every liability insurance policy record of the mandate, superseded ones too (Rule: PM-PMC-003). */
    val policies: List<InsurancePolicy> = emptyList(),
) {
    /** How the firm's liability insurance stands on [on] — the terms read from the law in force (Rule: PM-PMC-003). */
    // Rule: PM-PMC-003
    fun insuranceOn(on: LocalDate): InsuranceStanding = insuranceStandingOn(on, entry?.receivedOn, policies)
}

/**
 * The firm's register entries of an entrance — `identity_org`'s published system read, so that compliance raises the
 * renewal reminders of PM-PMC-002 from it instead of reading the register table its own way. Like [EndedMandates] and
 * [MandateStanding] it asks no policy: it serves the system's sweep, not a caller. It lists every firm's mandate on
 * record, in force or not — which of them still needs a renewal is the caller's to decide — and holds no number: the
 * reminder periods live in the law module.
 */
@Service
class PmRegistrationEntries(private val mandates: MandateStore, private val entries: PmRegistrationStore, private val insurances: PmInsuranceStore) {

    // Rule: PM-PMC-002
    // Rule: PM-PMC-003
    @Transactional(readOnly = true)
    fun standingOf(entranceId: UUID): List<FirmRegistration> {
        val all = mandates.ofEntrance(entranceId)
        return all.filter { it.body == FIRM }.map { m ->
            FirmRegistration(m.id, m.validFrom, m.validTo, m.endsOnRecord(all), entries.latest(entranceId, m.id), insurances.ofMandate(entranceId, m.id))
        }
    }

    private companion object {
        const val FIRM = "PMC"
    }
}
