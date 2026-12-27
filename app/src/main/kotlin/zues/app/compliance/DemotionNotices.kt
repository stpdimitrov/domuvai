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
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.EntranceScope
import zues.app.agent.CapabilityDemoted
import zues.app.identity_org.WhoAsks
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * That an assistant capability was demoted in the entrance (PM-AI-014): [corrected] of [released] releases over
 * [window] passed [correctionThreshold] for the model named, so [capability] is [newClass] from [demotedOn]. Not a
 * statutory obligation: no due day, and nothing that reads the calendar reads it. [seenAt] is when the asker marked it
 * seen, or null.
 */
data class DemotionNotice(
    val id: UUID,
    val capability: String,
    val previousClass: String,
    val newClass: String,
    val demotedOn: LocalDate,
    val modelProvider: String,
    val modelId: String,
    val modelVersion: String,
    val released: Int,
    val corrected: Int,
    val correctionThreshold: String,
    val window: String,
    val basis: String,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val createdAt: Instant,
    val seenAt: Instant?,
)

/** A notice refused, naming the rule. */
class DemotionNoticeRefused(val status: HttpStatus, val ruleId: String, message: String) : RuntimeException(message)

/**
 * The owner's notice of a demotion (compliance.demotion_notice, #1236). Raised from the agent's published
 * [CapabilityDemoted]; read and marked seen by whoever may read the entrance's escalations — its derived manager or
 * board, a firm's staff where delegated (ADR-002: no grant is copied). No email or SMS is sent.
 */
@Service
class DemotionNotices(
    private val jdbc: JdbcClient,
    private val policy: Policy,
    private val clock: Clock,
    private val transactions: TransactionTemplate,
) {
    /**
     * One notice per class-log row and entrance, however often the event is delivered. An application module listener in
     * all but its transaction, as [Deviations.on] is: the event's entrance is named before the connection is taken.
     */
    // Rule: PM-AI-014, PM-SEC-004, PM-PMC-007
    @Async
    @TransactionalEventListener
    fun on(event: CapabilityDemoted) = EntranceScope.within(EntranceScope.of(event.entranceId)) {
        // only an AUTONOMOUS capability is ever demoted (ADR-016 §2.8), and the event carries the new class alone
        val previous = "AUTONOMOUS"
        val basis = "PM-AI-014: ${event.capability} demoted from $previous to ${event.cls} from ${event.inForceFrom}: " +
            "${event.corrected} of ${event.released} releases corrected over ${event.window} " +
            "(model ${event.modelProvider}/${event.modelId}/${event.modelVersion}), past ${event.correctionThreshold}"
        transactions.executeWithoutResult {
            jdbc.sql(
                """INSERT INTO compliance.demotion_notice (id, class_log_id, entrance_id, capability, previous_class, new_class,
                     demoted_on, model_provider, model_id, model_version, released, corrected, correction_threshold, measured_over,
                     basis, basis_hash, law_version, engine_version, created_at)
                   VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (class_log_id, entrance_id) DO NOTHING""",
            ).params(
                UUID.randomUUID(), event.classLogId, event.entranceId, event.capability, previous, event.cls,
                event.inForceFrom, event.modelProvider, event.modelId, event.modelVersion, event.released, event.corrected,
                event.correctionThreshold, event.window, basis, ComplianceSweep.sha256(basis), CATALOGUE_VERSION, event.engineVersion,
                now(),
            ).update()
        }
    }

    /** The entrance's notices, oldest first. */
    // Rule: PM-AI-014, PM-SEC-001
    @Transactional(readOnly = true)
    fun of(entranceId: UUID, who: Asking): List<DemotionNotice> {
        val (login, _) = allowed(who, entranceId)
        return jdbc.sql("$SELECT WHERE n.entrance_id = ? ORDER BY n.created_at, n.id")
            .params(login.issuer, login.subject, entranceId).query { rs, _ -> notice(rs) }.list()
    }

    /** Records that the asker saw the notice, once: marked again, the first mark stands. The notice is not edited. */
    // Rule: PM-AI-014, PM-SEC-004
    @Transactional
    fun seen(entranceId: UUID, noticeId: UUID, who: Asking): Pair<DemotionNotice, Boolean> {
        val (login, role) = allowed(who, entranceId)
        fun find(): DemotionNotice? = jdbc.sql("$SELECT WHERE n.entrance_id = ? AND n.id = ?")
            .params(login.issuer, login.subject, entranceId, noticeId).query { rs, _ -> notice(rs) }.optional().orElse(null)
        find() ?: throw NoSuchElementException("no notice $noticeId in entrance $entranceId")
        val written = jdbc.sql(
            """INSERT INTO compliance.demotion_notice_seen (notice_id, entrance_id, seen_by_issuer, seen_by_subject, role, seen_at)
               VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (notice_id, seen_by_issuer, seen_by_subject) DO NOTHING""",
        ).params(noticeId, entranceId, login.issuer, login.subject, role, now()).update()
        return find()!! to (written == 1)
    }

    private fun allowed(who: Asking, entranceId: UUID): Pair<Login, String> {
        val login = who.login ?: throw DemotionNoticeRefused(HttpStatus.FORBIDDEN, "PM-AI-014", "only a signed-in person")
        val today = LocalDate.parse(toSofiaDate(clock.instant()))   // the legal today (PM-SYS-004)
        val decision = policy.decide(who, Action.READ_ESCALATIONS, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed) throw DemotionNoticeRefused(HttpStatus.FORBIDDEN, decision.ruleId, "an entrance's demotion notices are its manager's or board's")
        return login to decision.role!!.name
    }

    private fun now() = Timestamp.from(clock.instant().truncatedTo(ChronoUnit.MICROS))

    private fun notice(rs: ResultSet) = DemotionNotice(
        rs.getObject("id", UUID::class.java), rs.getString("capability"), rs.getString("previous_class"),
        rs.getString("new_class"), rs.getObject("demoted_on", LocalDate::class.java), rs.getString("model_provider"),
        rs.getString("model_id"), rs.getString("model_version"), rs.getInt("released"), rs.getInt("corrected"),
        rs.getString("correction_threshold"), rs.getString("measured_over"), rs.getString("basis"), rs.getString("basis_hash"),
        rs.getString("law_version"), rs.getString("engine_version"), rs.getTimestamp("created_at").toInstant(),
        rs.getTimestamp("seen_at")?.toInstant(),
    )

    private companion object {
        /** Each notice with the asker's own mark: the first two parameters are their issuer and subject. */
        const val SELECT = """SELECT n.*, s.seen_at FROM compliance.demotion_notice n
            LEFT JOIN compliance.demotion_notice_seen s ON s.notice_id = n.id AND s.entrance_id = n.entrance_id
              AND s.seen_by_issuer = ? AND s.seen_by_subject = ?"""
    }
}

@RestController
class DemotionNoticeController(private val notices: DemotionNotices, private val who: WhoAsks) {
    /** The entrance's demotion notices, oldest first (PM-AI-014); 403 to anyone who may not read its escalations. */
    // Rule: PM-AI-014
    @GetMapping("/api/compliance/entrances/{entranceId}/notices")
    fun list(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<DemotionNotice> =
        notices.of(entranceId, who.of(signedIn))

    /** Marks one notice seen by the asker: 201 the first time, 200 after. */
    // Rule: PM-AI-014, PM-SEC-004
    @PostMapping("/api/compliance/entrances/{entranceId}/notices/{noticeId}/seen")
    fun seen(@PathVariable entranceId: UUID, @PathVariable noticeId: UUID, signedIn: JwtAuthenticationToken?): ResponseEntity<DemotionNotice> {
        val (notice, created) = notices.seen(entranceId, noticeId, who.of(signedIn))
        return ResponseEntity.status(if (created) HttpStatus.CREATED else HttpStatus.OK).body(notice)
    }

    @ExceptionHandler(DemotionNoticeRefused::class)
    fun onRefused(e: DemotionNoticeRefused): ResponseEntity<Map<String, String>> =
        ResponseEntity.status(e.status).body(mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId))

    /** A notice not of this entrance. Its status is annotated, so the published contract names the 404. */
    // Rule: PM-AI-014
    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to "PM-AI-014")
}
