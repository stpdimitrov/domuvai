package zues.app.compliance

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
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Compliance's published event (Rule: PM-SYS-006): a statutory precondition was passed by a documented deviation, and
 * this act went through on it. The acting module publishes it in its own transaction, with the [deviation]
 * `checkPrecondition` returned, unchanged; compliance keeps it in its own (ADR-003, MODULE-TEMPLATE laws 2–3). Built
 * where the act is taken, so a malformed one refuses the act there instead of failing in compliance's listener.
 * [deviationId] is minted by the publisher: delivery is at least once, and compliance keeps each id once.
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
) {
    /** the party who recorded the deviation: [PreconditionOutcome.Deviation.recordedBy] is their id */
    val recordedBy: UUID = runCatching { UUID.fromString(deviation.recordedBy) }.getOrNull()
        ?: throw IllegalArgumentException("a deviation is recorded by a party, named by its id (PM-SYS-006)")

    init {
        mapOf("module" to module, "act" to act, "precondition" to deviation.precondition).forEach { (field, value) ->
            require(value.isNotBlank() && value.length <= NAME_MAX) { "a deviation's $field is a line of at most $NAME_MAX characters (PM-SYS-006)" }
        }
        require(deviation.reason.length <= REASON_MAX) { "a deviation's reason is at most $REASON_MAX characters (PM-SYS-006)" }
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
            aggregates.insert(DeviationView(taken.deviationId, taken.entranceId, taken.module, taken.act, taken.actId, d.precondition, d.reason, taken.recordedBy, d.recordedAt))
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
