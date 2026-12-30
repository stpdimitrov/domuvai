package zues.app.compliance

import org.springframework.dao.DuplicateKeyException
import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.repository.query.Modifying
import org.springframework.data.jdbc.repository.query.Query
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.Repository
import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.evidence.Documents
import zues.app.identity_org.AssociationFounders
import zues.app.identity_org.AssociationReading
import zues.app.identity_org.WhoAsks
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * The board's one answer for an ended year (Rule: PM-REG-012): did the association carry on any activity beyond чл. 25
 * ал. 1 ЗУЕС, with the document in evidence. Insert-only (PM-SEC-004).
 */
@Table("association_activity")
data class AssociationActivity(
    @Id val id: UUID,
    val entranceId: UUID,
    val activityYear: Int,
    val beyondPrimary: Boolean,
    val documentId: UUID,
    val recordedBy: UUID,
    val recordedAt: Instant,
    val basis: String,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
)

/** The reporting task of a year (Rule: PM-REG-012), once. It has no due day: none has been read on a source. */
@Table("association_report_task")
data class AssociationReportTask(
    @Id val id: UUID,
    val entranceId: UUID,
    val activityYear: Int,
    val basis: String,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val raisedAt: Instant,
)

interface AssociationActivityRepository : Repository<AssociationActivity, UUID> {
    fun findByEntranceId(entranceId: UUID): List<AssociationActivity>
}

interface AssociationReportTaskRepository : Repository<AssociationReportTask, UUID> {
    fun findByEntranceId(entranceId: UUID): List<AssociationReportTask>

    /** Inserts the year's task unless it is already there, so a race fails no transaction. Returns the rows inserted. */
    @Modifying
    @Query(
        "INSERT INTO compliance.association_report_task (id, entrance_id, activity_year, basis, basis_hash, law_version, engine_version, raised_at) " +
            "VALUES (:id, :entranceId, :year, :basis, :basisHash, :lawVersion, :engineVersion, :raisedAt) " +
            "ON CONFLICT (entrance_id, activity_year) DO NOTHING",
    )
    fun insertIfAbsent(
        id: UUID, entranceId: UUID, year: Int, basis: String, basisHash: String, lawVersion: String, engineVersion: String,
        raisedAt: Timestamp,
    ): Int
}

data class DeclareActivity(val year: Int? = null, val beyondPrimaryActivity: Boolean? = null, val documentId: UUID? = null)

/** EXEMPT: чл. 25 ал. 6, no report is owed. REPORT_MAY_BE_OWED: the answer is yes, or there is none. */
enum class ActivityStatus { EXEMPT, REPORT_MAY_BE_OWED }

/** A year of the association as it stands: the answer if one is recorded, and the task while a report may be owed. */
data class AssociationYear(val year: Int, val status: ActivityStatus, val declaration: AssociationActivity?, val task: AssociationReportTask?)

/** Recording was refused, and why → 400. */
class ActivityRefused(message: String) : RuntimeException(message)

/** The caller may not → 403 naming the rule. */
class ActivityForbidden(val ruleId: String) :
    RuntimeException("an association's activity is declared by its management board or sole manager and read by the manager, board and controller")

/**
 * An association's yearly declaration of activity (Rule: PM-REG-012), for an entrance whose form of management is
 * ASSOCIATION or GA+ASSOCIATION: "no" records the year exempt; "yes", or no answer once the year has ended, raises its
 * reporting task once. Only an ended year is answered. No year before the founding agreement's is one; where no
 * agreement is on record the sweep asks only for the last ended year, since nothing says how far back the association goes.
 */
@Service
class AssociationActivities(
    private val declarations: AssociationActivityRepository,
    private val tasks: AssociationReportTaskRepository,
    private val forms: AssociationFounders,
    private val founded: AssociationReading,
    private val documents: Documents,
    private val policy: Policy,
    private val aggregates: JdbcAggregateTemplate,
    private val clock: Clock,
) {
    // Rule: PM-REG-012
    @Transactional
    fun declare(entranceId: UUID, request: DeclareActivity, who: Asking): AssociationYear {
        val at = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val today = LocalDate.parse(toSofiaDate(at))                                         // the legal today (PM-SYS-004)
        val decision = policy.decide(who, Action.DECLARE_ASSOCIATION_ACTIVITY, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed) throw ActivityForbidden(decision.ruleId)
        if (!isAssociation(entranceId, today)) refuse("the entrance's form of management has no association")
        val year = request.year ?: refuse("the year is required")
        val beyond = request.beyondPrimaryActivity ?: refuse("say whether there was any activity beyond чл. 25 ал. 1")
        val documentId = request.documentId ?: refuse("the answer names the document in evidence")
        if (year >= today.year) refuse("$year has not ended")
        val since = founded.foundedBy(entranceId, today)?.agreedOn?.year
        if (year < (since ?: 1)) refuse("the association was not founded by the end of $year")
        if (documents.find(entranceId, documentId) == null) refuse("no document $documentId is stored for this entrance")
        if (declarations.findByEntranceId(entranceId).any { it.activityYear == year }) refuse("$year is already answered")
        val by = requireNotNull(who.party) { "a role is held by a party" }
        val basis = "association's activity in $year beyond чл. 25 ал. 1 ЗУЕС: ${if (beyond) "yes" else "no, exempt under чл. 25 ал. 6"}; " +
            "evidence document $documentId; recorded by party $by as ${decision.role} (matrix v${decision.matrixVersion}) on $today"
        val row = try {
            aggregates.insert(
                AssociationActivity(UUID.randomUUID(), entranceId, year, beyond, documentId, by, at, basis, ComplianceSweep.sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION),
            )
        } catch (e: RuntimeException) {                                                     // another answer got in first
            if (generateSequence<Throwable>(e) { it.cause }.any { it is DuplicateKeyException }) refuse("$year is already answered")
            throw e
        }
        if (beyond) raise(entranceId, year, "declared activity beyond чл. 25 ал. 1", today, at)
        return view(year, row, tasks.findByEntranceId(entranceId).firstOrNull { it.activityYear == year })
    }

    /**
     * The sweep's part (PM-SYS-011): every ended year of the association with no answer and no task gets one.
     * Returns how many were raised.
     */
    // Rule: PM-REG-012
    @Transactional
    fun sweep(entranceId: UUID, today: LocalDate, at: Instant): Int {
        if (!isAssociation(entranceId, today)) return 0
        val lastEnded = today.year - 1
        val since = founded.foundedBy(entranceId, today)?.agreedOn?.year ?: lastEnded
        val done = declarations.findByEntranceId(entranceId).map { it.activityYear }.toSet() +
            tasks.findByEntranceId(entranceId).map { it.activityYear }
        val owed = (since..lastEnded).filter { it !in done }
        return owed.sumOf { raise(entranceId, it, "no answer recorded once the year ended", today, at) }
    }

    /** The years answered or with a task, the latest first. */
    // Rule: PM-REG-012
    @Transactional(readOnly = true)
    fun of(entranceId: UUID, who: Asking): List<AssociationYear> {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))                           // the legal today (PM-SYS-004)
        val decision = policy.decide(who, Action.READ_DEVIATIONS, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed) throw ActivityForbidden(decision.ruleId)
        val answers = declarations.findByEntranceId(entranceId).associateBy { it.activityYear }
        val raised = tasks.findByEntranceId(entranceId).associateBy { it.activityYear }
        return (answers.keys + raised.keys).sortedDescending().map { view(it, answers[it], raised[it]) }
    }

    /** A "no" closes the year: a task raised while it was unanswered stays on record and is no longer shown as owed. */
    // Rule: PM-REG-012
    private fun view(year: Int, answer: AssociationActivity?, task: AssociationReportTask?): AssociationYear =
        if (answer?.beyondPrimary == false) AssociationYear(year, ActivityStatus.EXEMPT, answer, null)
        else AssociationYear(year, ActivityStatus.REPORT_MAY_BE_OWED, answer, task)

    // TODO(legal): PM-REG-012 — no report due day has been read on a source, so the task states none.
    private fun raise(entranceId: UUID, year: Int, why: String, today: LocalDate, at: Instant): Int {
        val basis = "reporting under ЗСч / ЗСтат / tax law may be owed for $year; ask the accountant. $why, as of $today; no due day"
        return tasks.insertIfAbsent(
            UUID.randomUUID(), entranceId, year, basis, ComplianceSweep.sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION, Timestamp.from(at),
        )
    }

    // Rule: PM-REG-012
    private fun isAssociation(entranceId: UUID, on: LocalDate) =
        forms.held(entranceId, emptySet(), on).managementForm in setOf("ASSOCIATION", "GA+ASSOCIATION")

    private fun refuse(why: String): Nothing = throw ActivityRefused("$why (PM-REG-012)")
}

@RestController
class AssociationActivityController(private val activities: AssociationActivities, private val who: WhoAsks) {
    /** The management board or the sole manager answers for an ended year; 403 to anyone else, 400 for an incomplete or second answer. */
    // Rule: PM-REG-012
    @PostMapping("/api/compliance/entrances/{entranceId}/association-activity")
    @ResponseStatus(HttpStatus.CREATED)
    fun declare(@PathVariable entranceId: UUID, @RequestBody request: DeclareActivity, signedIn: JwtAuthenticationToken?): AssociationYear =
        activities.declare(entranceId, request, who.of(signedIn))

    /** The association's years, answered or with a reporting task; 403 to anyone but the manager, board and controller. */
    // Rule: PM-REG-012
    @GetMapping("/api/compliance/entrances/{entranceId}/association-activity")
    fun list(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<AssociationYear> = activities.of(entranceId, who.of(signedIn))

    @ExceptionHandler(ActivityForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: ActivityForbidden): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId)

    @ExceptionHandler(ActivityRefused::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onRefused(e: ActivityRefused): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to "PM-REG-012")
}
