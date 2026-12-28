package zues.app.compliance

import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.Async
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import zues.app.EntranceScope
import zues.app.agent.InteractionEscalated
import zues.app.identity_org.WhoAsks
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/** That an interaction was handed to the entrance's manager (PM-AI-011): which escalation, and when. Never what was asked. */
data class EscalationNotice(
    val id: UUID,
    val escalationId: UUID,
    val escalatedAt: Instant,
    val basis: String,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val createdAt: Instant,
)

/** A read of the notices refused, naming the rule. */
class EscalationNoticeRefused(val ruleId: String, message: String) : RuntimeException(message)

/**
 * The manager's and board's in-app notice of an escalation (compliance.escalation_notice, #1308), beside the demotion
 * notices. Raised from the agent's published [InteractionEscalated]; read by whoever may read the entrance's
 * escalations (ADR-002: no grant is copied), who marks it read and closes it on the escalation itself. No email or SMS
 * is sent. TODO(legal): PM-AI-011 — the rule's source and the form are unconfirmed.
 */
@Service
class EscalationNotices(
    private val jdbc: JdbcClient,
    private val policy: Policy,
    private val clock: Clock,
    private val transactions: TransactionTemplate,
) {
    /** One notice per escalation, however often the event is delivered; the event's entrance is named first, as [DemotionNotices.on] does. */
    // Rule: PM-AI-011, PM-SEC-010, PM-PMC-007
    @Async
    @TransactionalEventListener
    fun on(event: InteractionEscalated) = EntranceScope.within(EntranceScope.of(event.entranceId)) {
        val basis = "PM-AI-011: escalation ${event.escalationId} was handed to the manager at ${event.escalatedAt}"
        transactions.executeWithoutResult {
            jdbc.sql(
                """INSERT INTO compliance.escalation_notice (id, escalation_id, entrance_id, escalated_at, basis, basis_hash, law_version,
                     engine_version, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (escalation_id, entrance_id) DO NOTHING""",
            ).params(
                UUID.randomUUID(), event.escalationId, event.entranceId, Timestamp.from(event.escalatedAt), basis, ComplianceSweep.sha256(basis),
                CATALOGUE_VERSION, event.engineVersion, Timestamp.from(clock.instant().truncatedTo(ChronoUnit.MICROS)),
            ).update()
        }
    }

    /** The entrance's notices, oldest first. */
    // Rule: PM-AI-011, PM-SEC-001
    @Transactional(readOnly = true)
    fun of(entranceId: UUID, who: Asking): List<EscalationNotice> {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))   // the legal today (PM-SYS-004)
        val decision = policy.decide(who, Action.READ_ESCALATIONS, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed) throw EscalationNoticeRefused(decision.ruleId, "an entrance's escalation notices are its manager's or board's")
        return jdbc.sql("SELECT * FROM compliance.escalation_notice WHERE entrance_id = ? ORDER BY escalated_at, id")
            .params(entranceId).query { rs, _ ->
                EscalationNotice(
                    rs.getObject("id", UUID::class.java), rs.getObject("escalation_id", UUID::class.java), rs.getTimestamp("escalated_at").toInstant(),
                    rs.getString("basis"), rs.getString("basis_hash"), rs.getString("law_version"), rs.getString("engine_version"),
                    rs.getTimestamp("created_at").toInstant(),
                )
            }.list()
    }
}

@RestController
class EscalationNoticeController(private val notices: EscalationNotices, private val who: WhoAsks) {
    /** The entrance's escalation notices, oldest first (PM-AI-011); 403 to anyone who may not read its escalations. */
    // Rule: PM-AI-011
    @GetMapping("/api/compliance/entrances/{entranceId}/escalation-notices")
    fun list(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<EscalationNotice> =
        notices.of(entranceId, who.of(signedIn))

    @ExceptionHandler(EscalationNoticeRefused::class)
    fun onRefused(e: EscalationNoticeRefused): ResponseEntity<Map<String, String>> =
        ResponseEntity.status(HttpStatus.FORBIDDEN).body(mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId))
}
