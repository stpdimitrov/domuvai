package zues.app.agent

import org.springframework.stereotype.Service
import zues.app.agent.internal.ProcessingModeLog
import zues.app.identity_org.ProcessingAgreements
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import java.time.Clock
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

/** A processing mode not recorded, naming the rule. */
class ProcessingModeRefused(val ruleId: String, message: String) : RuntimeException(message)

/**
 * The entrance's processing mode (PM-AI-013, ADR-016 §2.9), recorded by its derived manager — BM, MB, or a firm's
 * staff where the checklist delegates it — through the matrix (ADR-002), in force from today in Sofia. EXTERNAL_EU
 * needs the entrance's processing agreement on file (PM-SEC-006), read through identity_org's published API; it is
 * read again on each day the mode is resolved, so an agreement that lapses turns the entrance OFF. Both modes.
 */
@Service
class ProcessingModes(
    private val log: ProcessingModeLog,
    private val agreements: ProcessingAgreements,
    private val policy: Policy,
    private val clock: Clock,
) : ProcessingModesInForce {

    // Rule: PM-AI-013, PM-SEC-006, PM-SEC-004
    fun record(by: Asking, entranceId: UUID, mode: ProcessingMode, reason: String): UUID {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        val login = by.login ?: throw ProcessingModeRefused("PM-AI-013", "only a signed-in person records a processing mode")
        val decision = policy.decide(by, Action.SET_PROCESSING_MODE, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed) throw ProcessingModeRefused(decision.ruleId, "not allowed: ${Action.SET_PROCESSING_MODE}")
        if (mode == ProcessingMode.EXTERNAL_EU && !agreements.onFile(entranceId, today)) {
            throw ProcessingModeRefused("PM-SEC-006", "external processing needs the entrance's processing agreement on file")
        }
        return log.record(entranceId, mode, today, reason, login, decision.role!!.name)
    }

    // Rule: PM-AI-013 — none recorded is OFF; EXTERNAL_EU without the agreement on that day is OFF too
    override fun inForce(entranceId: UUID, on: LocalDate): ProcessingMode {
        val mode = log.recorded(entranceId, on) ?: return ProcessingMode.OFF
        return if (mode == ProcessingMode.EXTERNAL_EU && !agreements.onFile(entranceId, on)) ProcessingMode.OFF else mode
    }
}
