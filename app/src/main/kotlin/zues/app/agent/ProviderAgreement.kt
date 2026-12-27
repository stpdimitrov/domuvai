package zues.app.agent

import org.springframework.stereotype.Service
import zues.app.agent.internal.ProviderAgreementStore
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * A model provider's processing agreement (GDPR art. 28) as the deployment's administrator recorded it: the provider,
 * where it runs, the agreement's reference and the SHA-256 of its signed document, from [validFrom] until [validTo]
 * (exclusive; none is open; on [validFrom] itself: withdrawn, never in force). Its legal content is not judged here, and no provider is chosen in code (ADR-016 §6).
 */
data class ProviderAgreement(
    val id: UUID,
    val provider: String,
    val locality: Locality,
    val agreementRef: String,
    val documentHash: String,
    val validFrom: LocalDate,
    val validTo: LocalDate?,
    val recordedByIssuer: String,
    val recordedBySubject: String,
    val recordedAt: Instant,
)

/** What the administrator records. */
data class RecordProviderAgreement(
    val provider: String,
    val locality: Locality,
    val agreementRef: String,
    val documentHash: String,
    val validFrom: LocalDate,
    val validTo: LocalDate? = null,
)

/**
 * The agreements in force on [on], from every record (pure): each provider stands as its latest row from on or before
 * that day — the later recorded of one day — and is in force while that row has no end or ends after the day. A later
 * row ending an agreement ends it; a row dated after the day says nothing of it yet.
 */
// Rule: PM-AI-013
fun inForceOn(records: List<ProviderAgreement>, on: LocalDate): List<ProviderAgreement> =
    records.withIndex().filter { !it.value.validFrom.isAfter(on) }
        .groupBy { it.value.provider }.values
        .map { rows -> rows.maxWith(compareBy({ it.value.validFrom }, { it.index })).value }
        .filter { it.validTo == null || it.validTo.isAfter(on) }

/** The model providers' agreements in force on a legal day. */
fun interface ProviderAgreementsInForce {
    fun inForce(on: LocalDate): List<ProviderAgreement>
}

/** A provider agreement not recorded or not shown, naming the rule; [notAllowed] when the matrix refused the asker. */
open class ProviderAgreementRefused(val ruleId: String, message: String, val notAllowed: Boolean = false) : RuntimeException(message)

/** The asker may not record or read provider agreements (the API's 403): a class of its own, so the contract documents the status. */
class ProviderAgreementForbidden(ruleId: String, message: String) : ProviderAgreementRefused(ruleId, message, notAllowed = true)

/**
 * The deployment's record of its model providers' processing agreements (PM-AI-013, ADR-016 §2.9). The administrator
 * named in `DOMUVAI_AUTH_ADMINS` records and reads it — a fact of the platform, no entrance's book (ADR-002 amendment
 * 2026-10-10) — through the matrix. Added only: an agreement that ends is a new row with its end. Both modes.
 */
@Service
class ProviderAgreements(
    private val store: ProviderAgreementStore,
    private val policy: Policy,
    private val clock: Clock,
) : ProviderAgreementsInForce {

    // Rule: PM-AI-013, PM-SEC-004
    fun record(by: Asking, what: RecordProviderAgreement): ProviderAgreement {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        allowed(by, Action.RECORD_PROVIDER_AGREEMENT, today)
        val login = by.login!!
        require(what.provider.isNotBlank() && what.provider.length <= 200) { "the provider is named" }
        require(what.agreementRef.isNotBlank() && what.agreementRef.length <= 200) { "the agreement's reference is given" }
        require(HASH.matches(what.documentHash)) { "the document hash is a SHA-256 in lower-case hex" }
        require(what.validTo == null || !what.validTo.isBefore(what.validFrom)) { "an agreement ends on or after the day it begins (on it: withdrawn, never in force)" }
        // Rule: PM-AI-013 — a provider stands as its latest-dated row, so a row dated before that one would be ignored:
        // an end recorded after a renewal would leave the renewal in force. It is refused, so every end recorded takes effect.
        val records = store.all()
        val latest = records.filter { it.provider == what.provider.trim() }.maxOfOrNull { it.validFrom }
        if (latest != null && what.validFrom.isBefore(latest)) {
            throw ProviderAgreementRefused("PM-AI-013", "${what.provider.trim()} already stands from $latest: a record for it is dated from then or later")
        }
        val a = ProviderAgreement(
            UUID.randomUUID(), what.provider.trim(), what.locality, what.agreementRef.trim(), what.documentHash, what.validFrom, what.validTo,
            login.issuer, login.subject, clock.instant(),
        )
        store.add(a)
        return a
    }

    /** Every record, in the order recorded — the administrator's. */
    // Rule: PM-AI-013
    fun history(by: Asking): List<ProviderAgreement> {
        allowed(by, Action.READ_PROVIDER_AGREEMENTS, LocalDate.parse(toSofiaDate(clock.instant())))
        return store.all()
    }

    // Rule: PM-AI-013
    override fun inForce(on: LocalDate): List<ProviderAgreement> = inForceOn(store.all(), on)

    private fun allowed(by: Asking, action: Action, today: LocalDate) {
        if (by.login == null) throw ProviderAgreementForbidden("PM-AI-013", "only a signed-in administrator records or reads provider agreements")
        val decision = policy.decide(by, action, Resource.Deployment, today)
        if (!decision.allowed) throw ProviderAgreementForbidden(decision.ruleId, "not allowed: $action")
    }

    private companion object {
        val HASH = Regex("^[0-9a-f]{64}$")
    }
}
