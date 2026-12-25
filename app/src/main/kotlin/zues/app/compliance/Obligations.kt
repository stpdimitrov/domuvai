package zues.app.compliance

import org.springframework.data.annotation.Id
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
import zues.app.EntranceScope
import zues.app.evidence.Documents
import zues.app.identity_org.MandateStanding
import zues.app.identity_org.WhoAsks
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.app.policy.Role
import zues.app.registry.RegistryService
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/** A change to an obligation's owner or evidence document, as recorded; insert-only (Rule: PM-SEC-004). */
@Table("obligation_record")
data class ObligationRecord(
    @Id val id: UUID,
    val entranceId: UUID,
    val taskId: UUID,
    val ownerRole: Role?,
    val documentId: UUID?,
    val recordedBy: UUID,
    val recordedAt: Instant,
    val basis: String,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
)

interface ObligationRecordRepository : Repository<ObligationRecord, UUID> {
    fun findByEntranceIdOrderByRecordedAtAsc(entranceId: UUID): List<ObligationRecord>
}

/**
 * One obligation of the compliance calendar (Rule: PM-MNT-006): its due day, the role that owns it, the evidence document
 * named for it (none until one is) and how it stands. The task's basis is not repeated here: it may name persons.
 */
data class Obligation(
    val entranceId: UUID,
    val taskId: UUID,
    val ruleId: String,
    val subject: String,
    val dueOn: LocalDate,
    val state: TaskState,
    val metOn: LocalDate?,
    val owner: Role,
    val evidenceDocumentId: UUID?,
)

/** The roles an obligation may be given to: those that act for the entrance. */
val OBLIGATION_OWNERS: Set<Role> = setOf(Role.BM, Role.MB, Role.CTL, Role.CSH, Role.PMC_STAFF)

/**
 * The role that owns an obligation nobody reassigned (Rule: PM-MNT-006): the manager — the board where one stands — save
 * the yearly cashbox audit, which is the control board's to do (PM-GOV-007).
 */
// Rule: PM-MNT-006
// Rule: PM-GOV-007
fun defaultOwner(ruleId: String, standing: Set<Role>): Role = when {
    ruleId == ComplianceSweep.GOV_CASHBOX -> Role.CTL
    Role.MB in standing -> Role.MB
    else -> Role.BM
}

/** A task with its owner and evidence: the latest of each among [records], oldest first, else the default owner and none. */
// Rule: PM-MNT-006
fun obligation(t: TaskOnDay, records: List<ObligationRecord>, standing: Set<Role>): Obligation {
    val own = records.filter { it.taskId == t.task.id }
    return Obligation(
        t.task.entranceId, t.task.id, t.task.ruleId, t.task.subject, t.task.dueOn, t.state, t.metOn,
        own.lastOrNull { it.ownerRole != null }?.ownerRole ?: defaultOwner(t.task.ruleId, standing),
        own.lastOrNull { it.documentId != null }?.documentId,
    )
}

/** What is recorded against an obligation: a new owner, an evidence document already stored for the entrance, or both. */
data class RecordObligation(val owner: Role? = null, val documentId: UUID? = null)

/** Recording was refused, and why → 400. */
class ObligationRefused(message: String) : RuntimeException(message)

/** The caller may not → 403 naming the rule. */
class ObligationForbidden(val ruleId: String) :
    RuntimeException("an entrance's compliance calendar is read by its manager, board and controller, and kept by its manager and board")

/**
 * The compliance calendar with its owners and evidence (Rule: PM-MNT-006). The portfolio read asks the policy entrance by
 * entrance, each in its own scope (PM-PMC-007), so a caller sees only the entrances whose calendar they may read.
 */
@Service
class Obligations(
    private val sweep: ComplianceSweep,
    private val records: ObligationRecordRepository,
    private val tasks: StatutoryTaskRepository,
    private val standing: MandateStanding,
    private val registry: RegistryService,
    private val documents: Documents,
    private val policy: Policy,
    private val aggregates: JdbcAggregateTemplate,
    private val clock: Clock,
) {
    // Rule: PM-MNT-006
    fun of(entranceId: UUID, who: Asking): List<Obligation> {
        val today = today()
        val decision = policy.decide(who, Action.READ_OBLIGATIONS, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed) throw ObligationForbidden(decision.ruleId)
        return calendar(entranceId, today)
    }

    /** The overdue obligations of every entrance the caller may read, the longest overdue first — the risk board's read. */
    // Rule: PM-MNT-006
    // Rule: PM-PMC-007
    fun overdue(who: Asking): List<Obligation> {
        val today = today()
        return registry.listEntrances().flatMap { entrance ->
            EntranceScope.within(EntranceScope.of(entrance.id)) {
                if (!policy.decide(who, Action.READ_OBLIGATIONS, Resource.OfEntrance(entrance.id), today).allowed) emptyList()
                else calendar(entrance.id, today).filter { it.state == TaskState.OVERDUE }
            }
        }.sortedWith(compareBy({ it.dueOn }, { it.entranceId }, { it.ruleId }, { it.subject }))
    }

    // Rule: PM-MNT-006
    @Transactional
    fun record(entranceId: UUID, taskId: UUID, request: RecordObligation, who: Asking): Obligation {
        val at = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val today = LocalDate.parse(toSofiaDate(at))                                         // the legal today (PM-SYS-004)
        val decision = policy.decide(who, Action.KEEP_OBLIGATIONS, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed) throw ObligationForbidden(decision.ruleId)
        val task = tasks.findById(taskId)?.takeIf { it.entranceId == entranceId }
            ?: throw NoSuchElementException("no obligation $taskId in entrance $entranceId")
        if (request.owner == null && request.documentId == null) refuse("an owner or an evidence document is required")
        if (request.owner != null && request.owner !in OBLIGATION_OWNERS) refuse("${request.owner} owns no obligation: ${OBLIGATION_OWNERS.joinToString()} only")
        request.documentId?.let { if (documents.find(entranceId, it) == null) refuse("no document $it is stored for this entrance") }
        val by = requireNotNull(who.party) { "a role is held by a party" }
        val basis = "obligation ${task.ruleId} ${task.subject} of task $taskId: owner ${request.owner ?: "unchanged"}, evidence document " +
            "${request.documentId ?: "unchanged"}; recorded by party $by as ${decision.role} (matrix v${decision.matrixVersion}) on $today"
        aggregates.insert(
            ObligationRecord(
                UUID.randomUUID(), entranceId, taskId, request.owner, request.documentId, by, at,
                basis, ComplianceSweep.sha256(basis), CATALOGUE_VERSION, ENGINE_VERSION,
            ),
        )
        return calendar(entranceId, today).single { it.taskId == taskId }
    }

    private fun calendar(entranceId: UUID, today: LocalDate): List<Obligation> {
        val recorded = records.findByEntranceIdOrderByRecordedAtAsc(entranceId)
        val roles = standing.of(entranceId, today).map { it.role }.toSet()
        return sweep.of(entranceId, today).map { obligation(it, recorded, roles) }
    }

    private fun today() = LocalDate.parse(toSofiaDate(clock.instant()))

    private fun refuse(why: String): Nothing = throw ObligationRefused("$why (PM-MNT-006)")
}

@RestController
class ObligationController(private val obligations: Obligations, private val who: WhoAsks) {
    /** The entrance's compliance calendar with owners and evidence; 403 to anyone but its manager, board and controller. */
    // Rule: PM-MNT-006
    @GetMapping("/api/compliance/entrances/{entranceId}/obligations")
    fun calendar(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<Obligation> = obligations.of(entranceId, who.of(signedIn))

    /** The overdue obligations across the entrances the caller may read; empty where they may read none. */
    // Rule: PM-MNT-006
    @GetMapping("/api/compliance/obligations/overdue")
    fun overdue(signedIn: JwtAuthenticationToken?): List<Obligation> = obligations.overdue(who.of(signedIn))

    /** Reassigns an obligation or names its evidence document; 403 to anyone but the manager or the board, 404 for no such obligation. */
    // Rule: PM-MNT-006
    @PostMapping("/api/compliance/entrances/{entranceId}/obligations/{taskId}/records")
    @ResponseStatus(HttpStatus.CREATED)
    fun record(
        @PathVariable entranceId: UUID, @PathVariable taskId: UUID, @RequestBody request: RecordObligation, signedIn: JwtAuthenticationToken?,
    ): Obligation = obligations.record(entranceId, taskId, request, who.of(signedIn))

    @ExceptionHandler(ObligationForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: ObligationForbidden): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId)

    @ExceptionHandler(ObligationRefused::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onRefused(e: ObligationRefused): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to "PM-MNT-006")

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to "PM-MNT-006")
}
