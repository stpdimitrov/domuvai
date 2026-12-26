package zues.app.compliance

import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.Repository
import org.springframework.http.HttpStatus
import org.springframework.scheduling.annotation.Async
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.EntranceScope
import zues.app.identity_org.WhoAsks
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.PreconditionOutcome
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * The closed list of statutory preconditions a documented deviation may name (Rule: PM-SYS-006): paperwork only — the
 * owner's decision of 2026-12-26 (docs/OWNER-DECISIONS.md). Notice, quorum and majority are never on it: an act that
 * misses one of those does not go through, deviation or not. Product data, not a legal number. A deviation names its
 * precondition by [code].
 */
enum class PaperworkPrecondition(val code: String) {
    /** a document filed or uploaded after the day it was due */
    LATE_UPLOAD("late-upload"),
    /** the photo evidence a record asks for is missing */
    MISSING_PHOTO_EVIDENCE("missing-photo-evidence"),
    ;

    companion object {
        fun of(code: String): PaperworkPrecondition? = entries.firstOrNull { it.code == code }
    }
}

/** A deviation from a precondition off the [PaperworkPrecondition] list: refused, and the act with it (Rule: PM-SYS-006). */
class DeviationRefused(val precondition: String) : IllegalArgumentException(
    "a deviation excuses only a paperwork precondition (${PaperworkPrecondition.entries.joinToString { it.code }}), never notice, " +
        "quorum or majority; \"$precondition\" is not one (PM-SYS-006)",
)

/**
 * Compliance's published event (Rule: PM-SYS-006): a statutory precondition was passed by a documented deviation, and
 * this act went through on it. The acting module publishes it in its own transaction, with the [deviation]
 * `checkPrecondition` returned, unchanged; compliance keeps it in its own (ADR-003, MODULE-TEMPLATE laws 2–3). Built
 * where the act is taken, so a malformed one refuses the act there instead of failing in compliance's listener.
 * [deviationId] is minted by the publisher: delivery is at least once, and compliance keeps each id once. Only a
 * [PaperworkPrecondition] is accepted ([DeviationRefused] otherwise). It carries its [basis], [basisHash], [lawVersion]
 * and [engineVersion] (ADR-001 amendment), fixed where it is built, so a redelivered event keeps the ones it was taken under.
 */
data class DeviationTaken(
    val deviationId: UUID,
    val entranceId: UUID,
    /** the module that took the act, e.g. `assembly` */
    val module: String,
    /** what the act was, e.g. `convene` */
    val act: String,
    val actId: UUID,
    val deviation: PreconditionOutcome.Deviation,
    val basis: String = "deviation from ${deviation.precondition} for $module $act $actId, recorded by ${deviation.recordedBy} at " +
        "${deviation.recordedAt}: ${deviation.reason} (PM-SYS-006, paperwork only)",
    val basisHash: String = ComplianceSweep.sha256(basis),
    val lawVersion: String = CATALOGUE_VERSION,
    val engineVersion: String = ENGINE_VERSION,
) {
    /** the party who recorded the deviation: [PreconditionOutcome.Deviation.recordedBy] is their id */
    val recordedBy: UUID = runCatching { UUID.fromString(deviation.recordedBy) }.getOrNull()
        ?: throw IllegalArgumentException("a deviation is recorded by a party, named by its id (PM-SYS-006)")

    init {
        mapOf("module" to module, "act" to act, "precondition" to deviation.precondition).forEach { (field, value) ->
            require(value.isNotBlank() && value.length <= NAME_MAX) { "a deviation's $field is a line of at most $NAME_MAX characters (PM-SYS-006)" }
        }
        require(deviation.reason.length <= REASON_MAX) { "a deviation's reason is at most $REASON_MAX characters (PM-SYS-006)" }
        if (PaperworkPrecondition.of(deviation.precondition) == null) throw DeviationRefused(deviation.precondition)
        require(basisHash == ComplianceSweep.sha256(basis)) { "a deviation's basis hash is the hash of its basis (PM-SYS-006)" }
        require(lawVersion.isNotBlank() && engineVersion.isNotBlank()) { "a deviation names the law and engine versions it was taken under (PM-SYS-006)" }
    }

    companion object {
        const val NAME_MAX = 500
        const val REASON_MAX = 2000
    }
}

/** A kept deviation (Rule: PM-SYS-006). Insert-only (Rule: PM-SEC-004). */
@Table("precondition_deviation")
data class DeviationView(
    @Id val id: UUID,
    val entranceId: UUID,
    val module: String,
    val act: String,
    val actId: UUID,
    val precondition: String,
    val reason: String,
    val recordedBy: UUID,
    val recordedAt: Instant,
    val basis: String?,
    val basisHash: String?,
    val lawVersion: String?,
    val engineVersion: String?,
)

/** Reads only: a deviation is written once, through the aggregate template, and never saved over or deleted. */
interface DeviationRepository : Repository<DeviationView, UUID> {
    fun existsById(id: UUID): Boolean
    fun findByEntranceIdOrderByRecordedAtAscIdAsc(entranceId: UUID): List<DeviationView>
}

/** The policy refused the reader → 403 naming the rule. */
class DeviationsForbidden(val ruleId: String) : RuntimeException("an entrance's deviations are read by its manager, board and controller")

@Service
class Deviations(
    private val deviations: DeviationRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val policy: Policy,
    private val clock: Clock,
    private val transactions: TransactionTemplate,
) {
    /**
     * Keeps what the acting module published, once per id however often it is delivered. An application module listener
     * in all but its transaction: delivered on another thread after the publisher commits, it names the event's entrance
     * first and only then opens its transaction, so the connection it takes is scoped to that entrance (ADR-002 §2).
     */
    // Rule: PM-SYS-006
    // Rule: PM-SEC-004
    // Rule: PM-PMC-007
    @Async
    @TransactionalEventListener
    fun on(taken: DeviationTaken) = EntranceScope.within(EntranceScope.of(taken.entranceId)) {
        transactions.executeWithoutResult {
            if (deviations.existsById(taken.deviationId)) return@executeWithoutResult
            val d = taken.deviation
            aggregates.insert(DeviationView(
                taken.deviationId, taken.entranceId, taken.module, taken.act, taken.actId, d.precondition, d.reason, taken.recordedBy, d.recordedAt,
                taken.basis, taken.basisHash, taken.lawVersion, taken.engineVersion,
            ))
        }
    }

    /** The entrance's deviations, oldest first — compliance reporting, for its manager, board and controller. */
    // Rule: PM-SYS-006
    // Rule: PM-GOV-008
    @Transactional(readOnly = true)
    fun of(entranceId: UUID, who: Asking): List<DeviationView> {
        val decision = policy.decide(who, Action.READ_DEVIATIONS, Resource.OfEntrance(entranceId), LocalDate.parse(toSofiaDate(clock.instant())))
        if (!decision.allowed) throw DeviationsForbidden(decision.ruleId)
        return deviations.findByEntranceIdOrderByRecordedAtAscIdAsc(entranceId)
    }
}

/**
 * Compliance's published API for an act passed by a documented deviation (Rule: PM-SYS-006). The acting module calls it
 * inside its own transaction, with the [deviation] `checkPrecondition` returned: a paperwork precondition is accepted and
 * [DeviationTaken] published there, to commit or roll back with the act; any other is refused with [DeviationRefused],
 * and the act with it.
 */
@Service
class DeviationGate(private val events: ApplicationEventPublisher) {
    // Rule: PM-SYS-006
    fun take(entranceId: UUID, module: String, act: String, actId: UUID, deviation: PreconditionOutcome.Deviation): DeviationTaken =
        DeviationTaken(UUID.randomUUID(), entranceId, module, act, actId, deviation).also(events::publishEvent)
}

@RestController
class DeviationController(private val deviations: Deviations, private val who: WhoAsks) {
    /** Every documented deviation of the entrance, oldest first (PM-SYS-006); 403 to anyone but its manager, board and controller. */
    // Rule: PM-SYS-006
    // Rule: PM-GOV-008
    @GetMapping("/api/compliance/entrances/{entranceId}/deviations")
    fun deviations(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<DeviationView> = deviations.of(entranceId, who.of(signedIn))

    @ExceptionHandler(DeviationsForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: DeviationsForbidden): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId)
}
