package zues.app.agent.internal

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.ApplicationEventPublisher
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.modulith.events.ApplicationModuleListener
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import zues.app.EntranceScope
import zues.app.agent.Capability
import zues.app.agent.CapabilityClass
import zues.app.agent.CapabilityDemoted
import zues.app.agent.ModelIdentity
import zues.app.agent.ModelPort
import zues.app.agent.OffModel
import zues.kernel.toSofiaDate
import zues.law.ENGINE_VERSION
import java.math.BigDecimal
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * The demotion settings (ADR-016 §2.8, §7.1): the correction rate past which an AUTONOMOUS capability is demoted, as a
 * share of releases from 0 to 1, and the window of releases it is measured over (an ISO duration, e.g. `P30D`). Product
 * numbers, not law — and with **no default**: unset, nothing is demoted and no capability runs AUTONOMOUS in any
 * entrance. One set without the other stops the application at start.
 */
// Rule: PM-AI-014
@Component
class DemotionSettings(val correctionThreshold: BigDecimal?, val window: Duration?) {

    @Autowired
    constructor(
        @Value("\${domuvai.agent.demotion.correction-threshold:}") threshold: String,
        @Value("\${domuvai.agent.demotion.window:}") window: String,
    ) : this(threshold.takeIf { it.isNotBlank() }?.let(::BigDecimal), window.takeIf { it.isNotBlank() }?.let(Duration::parse))

    init {
        require((correctionThreshold == null) == (window == null)) {
            "domuvai.agent.demotion: the correction threshold and the window are set together, or neither"
        }
        correctionThreshold?.let { require(it >= BigDecimal.ZERO && it <= BigDecimal.ONE) { "the correction threshold is a share from 0 to 1: $it" } }
        window?.let { require(!it.isNegative && !it.isZero) { "the demotion window is a positive duration: $it" } }
    }

    /** Both set: only then may a capability run AUTONOMOUS (§7.1). */
    val isSet: Boolean get() = correctionThreshold != null

    companion object {
        val UNSET = DemotionSettings(null, null)
    }
}

/** A rate as measured — [count] of [of] releases — or not measured at all, which is never the same as zero. */
sealed interface Rate {
    data class Measured(val count: Int, val of: Int) : Rate
    data object NotMeasured : Rate
}

/**
 * One capability's quality in one entrance, for one model, over the releases since [since] (ADR-016 §2.8). Derived from
 * agent.interaction_release and agent.escalation each time, never a kept counter. Escalation is counted over the
 * interactions since [since] that answered the person (something was released to them): [escalated] of [asked] were
 * handed to the manager (PM-AI-011). An escalated refusal or failure is listed for the manager, not counted.
 */
// Rule: PM-AI-014
data class CapabilityMetrics(
    val entranceId: UUID,
    val capability: Capability,
    val model: ModelIdentity,
    val since: Instant,
    val released: Int,
    val corrected: Int,
    val asked: Int,
    val escalated: Int,
) {
    /** Released with the proposal's content hash unchanged. */
    val acceptance: Rate get() = Rate.Measured(released - corrected, released)
    /** Released with a changed hash: the person edited the draft. */
    val correction: Rate get() = Rate.Measured(corrected, released)
    /** Answered interactions their asker handed to the manager, of all the capability's answered ones for this model. */
    val escalation: Rate get() = Rate.Measured(escalated, asked)

    /** Past the threshold: the correction share strictly above it, and nothing without a release. */
    fun past(threshold: BigDecimal): Boolean = released > 0 && BigDecimal(corrected) > threshold.multiply(BigDecimal(released))
}

/**
 * The one-way demotion (PM-AI-014, ADR-016 §2.8): an AUTONOMOUS capability whose correction rate, for the model in use
 * now, passed the threshold within the window is recorded HUMAN_RELEASE in agent.capability_class_log from today in
 * Sofia, and [CapabilityDemoted] is raised in the same transaction — the outbox. No consumer yet turns it into a notice
 * the owner sees (#1236). Promotion back is a code change: AUTONOMOUS is never recorded. Run after each recorded release; a capability already not AUTONOMOUS is left alone, so a second run
 * writes nothing.
 */
@Component
class CapabilityDemotion(
    private val jdbc: JdbcClient,
    transactions: PlatformTransactionManager,
    private val clock: Clock,
    private val classes: CapabilityClassLog,
    private val settings: DemotionSettings,
    private val events: ApplicationEventPublisher,
    port: ObjectProvider<ModelPort>,
) {
    private val tx = TransactionTemplate(transactions)
    private val port: ModelPort = port.getIfAvailable { OffModel }
    private val log = LoggerFactory.getLogger(CapabilityDemotion::class.java)

    // Rule: PM-AI-014, PM-AI-011 — per capability, entrance and model version; restarted by a new model, since the window opened
    fun metrics(entranceId: UUID, capability: Capability, model: ModelIdentity, since: Instant): CapabilityMetrics = asAgent {
        val corrected = jdbc.sql(
            """SELECT r.corrected FROM agent.interaction_release r
               JOIN agent.interaction i ON i.id = r.interaction_id AND i.entrance_id = r.entrance_id
               WHERE r.entrance_id = ? AND i.capability = ? AND i.model_provider = ? AND i.model_id = ? AND i.model_version = ?
                 AND r.released_at >= ?""",
        ).params(entranceId, capability.name, model.provider, model.modelId, model.version, Timestamp.from(since))
            .query { rs, _ -> rs.getBoolean("corrected") }.list()
        val (asked, escalated) = jdbc.sql(
            """SELECT count(*), count(e.id) FROM agent.interaction i
               LEFT JOIN agent.escalation e ON e.interaction_id = i.id AND e.entrance_id = i.entrance_id
               WHERE i.entrance_id = ? AND i.capability = ? AND i.model_provider = ? AND i.model_id = ? AND i.model_version = ?
                 AND i.created_at >= ? AND i.released IS NOT NULL""",   // answered ones only: a refusal or a failure is no answer to escalate from
        ).params(entranceId, capability.name, model.provider, model.modelId, model.version, Timestamp.from(since))
            .query { rs, _ -> rs.getInt(1) to rs.getInt(2) }.single()
        CapabilityMetrics(entranceId, capability, model, since, corrected.size, corrected.count { it }, asked, escalated)
    }

    /** Demotes [capability] in [entranceId] if it regressed; returns the class-log row it wrote, or null when none. */
    // Rule: PM-AI-014, PM-SEC-004 — one way: a HUMAN_RELEASE row added, never a row changed; unset settings demote nothing
    fun check(entranceId: UUID, capability: Capability): UUID? = tx.execute { checkInTransaction(entranceId, capability) }

    private fun checkInTransaction(entranceId: UUID, capability: Capability): UUID? {
        val threshold = settings.correctionThreshold ?: return null
        val window = settings.window ?: return null
        val now = clock.instant()
        val today = LocalDate.parse(toSofiaDate(now))
        if (capability.cls != CapabilityClass.AUTONOMOUS) return null
        val recorded = classes.recorded(entranceId, capability, today)
        if (recorded != null && recorded != CapabilityClass.AUTONOMOUS) return null   // already demoted, or stricter still
        val metrics = metrics(entranceId, capability, port.identity, now.minus(window))
        if (!metrics.past(threshold)) return null
        val reason = "PM-AI-014: corrected ${metrics.corrected} of ${metrics.released} releases since ${metrics.since} " +
            "(model ${metrics.model.provider}/${metrics.model.modelId}/${metrics.model.version}), past $threshold"
        return run {
            val row = classes.demote(entranceId, capability, today, reason, DEMOTED_BY_ISSUER, DEMOTED_BY_SUBJECT)
            if (row == null) {
                // a row for today already stands — a concurrent demotion's, or one recorded by hand: the next release re-checks
                log.warn("capability {} in entrance {} not demoted: a class is already recorded from {}", capability, entranceId, today)
            } else {
                // the outbox row is the platform's, not the agent's SQL: it is written in the connection's own scope role,
                // since domuvai_agent holds no grant outside agent.* (PM-AI-008); the agent's role is taken back after
                jdbc.sql("SET LOCAL ROLE ${EntranceScope.current().role}").update()
                events.publishEvent(
                    CapabilityDemoted(
                        row, entranceId, capability, CapabilityClass.HUMAN_RELEASE, today, metrics.model.provider, metrics.model.modelId,
                        metrics.model.version, metrics.released, metrics.corrected, threshold.toPlainString(), window.toString(), ENGINE_VERSION,
                    ),
                )
                jdbc.sql("SET LOCAL ROLE ${CapabilityClassLog.AGENT_ROLE}").update()
            }
            row
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> asAgent(work: () -> T): T = tx.execute {
        jdbc.sql("SET LOCAL ROLE ${CapabilityClassLog.AGENT_ROLE}").update()   // Rule: PM-AI-008 — the agent's own role
        work()
    } as T

    companion object {
        /** The demotion is the system's own act, not a person's: the row names it so. */
        const val DEMOTED_BY_ISSUER = "urn:domuvai:agent"
        const val DEMOTED_BY_SUBJECT = "demotion:PM-AI-014"
    }
}

/**
 * Consumes [CapabilityDemoted] from the outbox, as registry's notifications do: the listener is what makes the event
 * durable until delivered. It only logs: the owner-facing notice is not built yet (#1236), so the owner is not notified.
 */
@Component
class DemotionNotifications {
    private val log = LoggerFactory.getLogger(DemotionNotifications::class.java)

    // Rule: PM-AI-014
    @ApplicationModuleListener
    fun on(event: CapabilityDemoted) {
        log.warn(
            "capability {} demoted to {} in entrance {} from {}: {} of {} releases corrected (model {}/{}/{}), past {}",
            event.capability, event.cls, event.entranceId, event.inForceFrom, event.corrected, event.released,
            event.modelProvider, event.modelId, event.modelVersion, event.correctionThreshold,
        )
    }
}
