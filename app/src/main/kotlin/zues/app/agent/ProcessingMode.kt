package zues.app.agent

import org.springframework.stereotype.Service
import zues.app.agent.internal.ProcessingModeLog
import zues.app.agent.internal.RecordedMode
import zues.app.identity_org.Deployment
import zues.app.identity_org.DeploymentMode
import zues.app.identity_org.ProcessingAgreements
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
 * Where an entrance's personal data may meet a model (ADR-016 §2.9): an external provider under a processing
 * agreement, EU-resident; a self-hosted model only; or none at all — the default, and what an entrance with no record is.
 */
enum class ProcessingMode { EXTERNAL_EU, LOCAL_ONLY, OFF }

/** Where an adapter behind the [ModelPort] runs. Each mode admits one locality, OFF none. */
enum class Locality { LOCAL, EXTERNAL_EU }

/** The locality [this] mode admits, or null — OFF calls no adapter at all. */
// Rule: PM-AI-013
fun ProcessingMode.admits(): Locality? = when (this) {
    ProcessingMode.EXTERNAL_EU -> Locality.EXTERNAL_EU
    ProcessingMode.LOCAL_ONLY -> Locality.LOCAL
    ProcessingMode.OFF -> null
}

/** The entrance's processing mode in force on a legal day. */
fun interface ProcessingModesInForce {
    fun inForce(entranceId: UUID, on: LocalDate): ProcessingMode
}

/** A processing mode not recorded or not shown, naming the rule; [notAllowed] when the matrix refused the asker. */
class ProcessingModeRefused(val ruleId: String, message: String, val notAllowed: Boolean = false) : RuntimeException(message)

/** A mode recorded: in force from [inForceFrom], today in Sofia when it was recorded. */
data class ProcessingModeRecorded(val id: UUID, val mode: ProcessingMode, val inForceFrom: LocalDate)

/** One record of the mode as shown: by the role it was recorded in — the login stays in the log, so no read here shows a person. */
data class ProcessingModeRecord(val id: UUID, val mode: ProcessingMode, val inForceFrom: LocalDate, val reason: String, val role: String, val recordedAt: Instant)

/** The entrance's mode in force on [on], the one last recorded for that day (null: none), and every record in order. */
data class ProcessingModeView(val on: LocalDate, val inForce: ProcessingMode, val recorded: ProcessingMode?, val history: List<ProcessingModeRecord>)

/**
 * The entrance's processing mode (PM-AI-013, ADR-016 §2.9), recorded by its derived manager — BM, MB, or a firm's
 * staff where the checklist delegates it — through the matrix (ADR-002), in force from today in Sofia. EXTERNAL_EU
 * needs, in both deployment modes, a model provider's processing agreement (GDPR art. 28) in force that day; in a
 * PROFESSIONAL deployment also the firm's agreement with the condominium on file (PM-SEC-006), read through
 * identity_org's published API. In a SELF_MANAGED one the condominium is the controller itself, and the provider's
 * agreement alone is required. Both are read again on each day the mode is resolved, so a lapse turns the entrance OFF.
 */
@Service
class ProcessingModes(
    private val log: ProcessingModeLog,
    private val agreements: ProcessingAgreements,
    private val providers: ProviderAgreementsInForce,
    private val deployment: Deployment,
    private val policy: Policy,
    private val clock: Clock,
) : ProcessingModesInForce {

    /** Why EXTERNAL_EU may not be in force for the entrance on [on] — the rule and the words — or null when it may. */
    // Rule: PM-AI-013, PM-SEC-006
    private fun externalBlocked(entranceId: UUID, on: LocalDate): Pair<String, String>? = when {
        providers.inForce(on).none { it.locality == Locality.EXTERNAL_EU } ->
            "PM-AI-013" to "external processing needs a model provider's processing agreement in force on $on"
        deployment.mode == DeploymentMode.PROFESSIONAL && !agreements.onFile(entranceId, on) ->
            "PM-SEC-006" to "external processing needs the entrance's processing agreement on file"
        else -> null
    }

    // Rule: PM-AI-013, PM-SEC-006, PM-SEC-004
    fun record(by: Asking, entranceId: UUID, mode: ProcessingMode, reason: String): ProcessingModeRecorded {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        val login = by.login ?: throw ProcessingModeRefused("PM-AI-013", "only a signed-in person records a processing mode", notAllowed = true)
        val decision = policy.decide(by, Action.SET_PROCESSING_MODE, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed) throw ProcessingModeRefused(decision.ruleId, "not allowed: ${Action.SET_PROCESSING_MODE}", notAllowed = true)
        if (mode == ProcessingMode.EXTERNAL_EU) externalBlocked(entranceId, today)?.let { (rule, why) -> throw ProcessingModeRefused(rule, why) }
        return ProcessingModeRecorded(log.record(entranceId, mode, today, reason, login, decision.role!!.name), mode, today)
    }

    // Rule: PM-AI-013 — none recorded is OFF; EXTERNAL_EU without its agreements on that day is OFF too
    override fun inForce(entranceId: UUID, on: LocalDate): ProcessingMode = resolved(entranceId, log.recorded(entranceId, on), on)

    private fun resolved(entranceId: UUID, mode: ProcessingMode?, on: LocalDate): ProcessingMode = when {
        mode == null -> ProcessingMode.OFF
        mode == ProcessingMode.EXTERNAL_EU && externalBlocked(entranceId, on) != null -> ProcessingMode.OFF
        else -> mode
    }

    /** The mode in force today in Sofia and every record of it — for whoever the matrix lets read it. */
    private fun shown(r: RecordedMode) = ProcessingModeRecord(r.id, r.mode, r.inForceFrom, r.reason, r.role, r.recordedAt)

    // Rule: PM-AI-013, PM-SEC-004
    fun view(by: Asking, entranceId: UUID): ProcessingModeView {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        if (by.login == null) throw ProcessingModeRefused("PM-AI-013", "only a signed-in person reads the processing mode", notAllowed = true)
        val decision = policy.decide(by, Action.READ_PROCESSING_MODE, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed) throw ProcessingModeRefused(decision.ruleId, "not allowed: ${Action.READ_PROCESSING_MODE}", notAllowed = true)
        val recorded = log.recorded(entranceId, today)
        return ProcessingModeView(today, resolved(entranceId, recorded, today), recorded, log.history(entranceId).map(::shown))
    }
}
