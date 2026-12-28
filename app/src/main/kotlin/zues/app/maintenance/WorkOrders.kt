package zues.app.maintenance

import java.sql.SQLException
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.assembly.GaDecisions
import zues.app.assembly.PendingAgenda
import zues.app.assembly.PendingAgendaItem
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate

/** A work order as raised: what is to be done, and its class — required (PM-MNT-001); [defectOf], the completed works it is a defect of (PM-MNT-016). */
data class RaiseWorkOrder(val description: String? = null, val workClass: WorkClass? = null, val defectOf: UUID? = null)

/** The works of an order are completed: by [contractor], on [completedOn], under the warranty its contract states, in months (PM-MNT-016). */
data class RecordCompletion(
    val contractor: String? = null, val completedOn: LocalDate? = null, val warrantyMonths: Int? = null,
    /** The category of the works and the day they were commissioned: with both, the law's least warranty is warned of (PM-MNT-016). */
    val worksCategory: WorksCategory? = null, val commissionedOn: LocalDate? = null,
)

/** The general assembly's decision on an order, by the id its published port knows it by. */
data class RecordAssemblyDecision(val decisionId: String? = null)

/** The manager takes urgent works under the standing authorisation of the assembly's decision [decisionId] (PM-MNT-003). */
data class TakeUrgentWorks(val decisionId: String? = null)

/** [fundedFrom]: where taken works are to be paid from (PM-MNT-003); [actedBy]: the party whose sign-in recorded the entry. */
data class WorkOrderEntry(
    val seq: Int, val status: WorkStatus, val decisionId: String?, val rule: String, val recordedAt: Instant,
    val fundedFrom: Funding? = null, val actedBy: UUID? = null,
)

/** An order, with the route its class decides on the day it was raised, and what happened to it — its status the last entry. */
data class WorkOrder(
    val workOrderId: UUID, val description: String, val workClass: WorkClass, val raisedOn: LocalDate,
    val status: WorkStatus, val route: WorkRoute, val history: List<WorkOrderEntry>,
    /** For an order taken under a standing authorisation: the item put before the next assembly to ratify it (PM-MNT-003). */
    val ratification: PendingAgendaItem? = null,
    /** The completed works this order is a defect of (PM-MNT-016). */
    val defectOf: UUID? = null,
    /** Who completed the works, when, and the warranty the contract gives (PM-MNT-016). */
    val completion: Completion? = null,
)

/** The policy refused the caller → 403 naming the rule. */
class WorkOrderForbidden(val ruleId: String) : RuntimeException("refused by $ruleId")

// Rule: PM-SEC-010
internal val ORDER_DESCRIPTION = PersonalField("maintenance.work_order.description")
internal val CONTRACTOR_OF_COMPLETION = PersonalField("maintenance.work_completion.contractor")

/** The module's own tables, added to and read; both append-only — the database sees to that. */
@Repository
class WorkOrderStore(private val jdbc: JdbcClient, private val cipher: FieldCipher) {

    // Rule: PM-SEC-010
    fun add(entranceId: UUID, id: UUID, description: String, workClass: WorkClass, raisedOn: LocalDate, at: Instant, defectOf: UUID? = null) {
        jdbc.sql("INSERT INTO maintenance.work_order (id, entrance_id, description_sealed, work_class, raised_on, recorded_at, defect_of) VALUES (?, ?, ?, ?, ?, ?, ?)")
            .params(id, entranceId, cipher.seal(entranceId, ORDER_DESCRIPTION, description), workClass.name, raisedOn, Timestamp.from(at), defectOf).update()
    }

    // Rule: PM-SEC-010
    fun complete(entranceId: UUID, orderId: UUID, completion: Completion, at: Instant, actedBy: UUID?) {
        jdbc.sql("INSERT INTO maintenance.work_completion (work_order_id, entrance_id, contractor_sealed, completed_on, warranty_months, works_category, commissioned_on, recorded_at, acted_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
            .params(orderId, entranceId, cipher.seal(entranceId, CONTRACTOR_OF_COMPLETION, completion.contractor), completion.completedOn, completion.warrantyMonths, completion.worksCategory?.name, completion.commissionedOn, Timestamp.from(at), actedBy).update()
    }

    fun addEntry(entranceId: UUID, orderId: UUID, seq: Int, status: WorkStatus, decisionId: String?, rule: String, at: Instant, actedBy: UUID?, fundedFrom: Funding? = null) {
        jdbc.sql(
            "INSERT INTO maintenance.work_order_entry (work_order_id, entrance_id, seq, status, decision_id, rule_id, recorded_at, acted_by, funded_from) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ).params(orderId, entranceId, seq, status.name, decisionId, rule, Timestamp.from(at), actedBy, fundedFrom?.name).update()
    }

    fun orders(entranceId: UUID): List<WorkOrder> {
        val entries = jdbc.sql("SELECT work_order_id, seq, status, decision_id, rule_id, recorded_at, acted_by, funded_from FROM maintenance.work_order_entry WHERE entrance_id = ? ORDER BY seq")
            .param(entranceId).query { rs, _ ->
                rs.getObject("work_order_id", UUID::class.java) to
                    WorkOrderEntry(rs.getInt("seq"), WorkStatus.valueOf(rs.getString("status")), rs.getString("decision_id"), rs.getString("rule_id"), rs.getTimestamp("recorded_at").toInstant(),
                        rs.getString("funded_from")?.let(Funding::valueOf), rs.getObject("acted_by", UUID::class.java))
            }.list().groupBy({ it.first }, { it.second })
        val completions = jdbc.sql("SELECT work_order_id, contractor, contractor_sealed, completed_on, warranty_months, works_category, commissioned_on FROM maintenance.work_completion WHERE entrance_id = ?")
            .param(entranceId).query { rs, _ ->
                rs.getObject("work_order_id", UUID::class.java) to Completion(rs.personal(cipher, entranceId, CONTRACTOR_OF_COMPLETION)!!, rs.getObject("completed_on", LocalDate::class.java), rs.getInt("warranty_months"),
                    rs.getString("works_category")?.let(WorksCategory::valueOf), rs.getObject("commissioned_on", LocalDate::class.java))
            }.list().toMap()
        return jdbc.sql("SELECT id, description, description_sealed, work_class, raised_on, defect_of FROM maintenance.work_order WHERE entrance_id = ? ORDER BY raised_on, recorded_at, id")
            .param(entranceId).query { rs, _ ->
                val id = rs.getObject("id", UUID::class.java)
                val workClass = WorkClass.valueOf(rs.getString("work_class"))
                val raised = rs.getObject("raised_on", LocalDate::class.java)
                val defectOf = rs.getObject("defect_of", UUID::class.java)
                val history = entries[id].orEmpty()
                // a defect's works were completed before it was raised, and neither is ever changed: its route is as it was routed
                val route = if (defectOf == null) routeOf(workClass, raised) else defectRouteOf(workClass, raised, completions[defectOf])
                WorkOrder(id, rs.personal(cipher, entranceId, ORDER_DESCRIPTION)!!, workClass, raised, history.last().status, route, history, defectOf = defectOf, completion = completions[id])
            }.list()
    }
}

/**
 * An entrance's work orders (MNT-01). The policy decides first, as at today in Sofia; nobody signed in is refused. The
 * assembly's decision is read through its published port, never its tables (ADR-003). Serves BOTH modes.
 */
@Service
class WorkOrders(
    private val store: WorkOrderStore, private val policy: Policy, private val decisions: GaDecisions, private val agenda: PendingAgenda, private val clock: Clock,
) {

    // Rule: PM-MNT-001
    // Rule: PM-MNT-016
    @Transactional
    fun raise(by: Asking, entranceId: UUID, order: RaiseWorkOrder): WorkOrder {
        val today = gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val workClass = requireNotNull(order.workClass) { "a work order's class is required: one of ${WorkClass.entries} (PM-MNT-001)" }
        val description = order.description.orEmpty().filterNot { it.isISOControl() && it !in "\n\t" }.trim()
        require(description.isNotEmpty() && description.length <= 2000) { "what the works are is required, in at most 2000 characters" }
        val route = order.defectOf?.let { of ->
            val works = store.orders(entranceId).singleOrNull { it.workOrderId == of } ?: throw NoSuchElementException("no work order $of")
            val completed = works.completion ?: throw IllegalStateException("work order $of is not completed: a defect is of completed works (PM-MNT-016)")
            defectRouteOf(workClass, today, completed)
        }
        val id = UUID.randomUUID()
        try {
            store.add(entranceId, id, description, workClass, today, now(), order.defectOf)
        } catch (e: DataIntegrityViolationException) {
            if ((e.rootCause as? SQLException)?.sqlState == "23503") throw NoSuchElementException("no entrance $entranceId") else throw e
        }
        store.addEntry(entranceId, id, 1, WorkStatus.RAISED, null, "PM-MNT-001", now(), by.party)
        // Rule: PM-MNT-016 — within warranty, routed to the contractor at once: nothing from the fund
        if (route?.approval == Approval.CONTRACTOR_WARRANTY) store.addEntry(entranceId, id, 2, WorkStatus.CONTRACTOR_WARRANTY, null, "PM-MNT-016", now(), by.party)
        return read(entranceId, id)
    }

    // Rule: PM-MNT-001
    @Transactional(readOnly = true)
    fun orders(by: Asking, entranceId: UUID): List<WorkOrder> {
        gate(by, Action.READ_WORK_ORDERS, entranceId)
        return store.orders(entranceId).map { withRatification(entranceId, it) }
    }

    /**
     * The manager takes urgent works under the standing authorisation of [take]'s decision, in force today in Sofia
     * (Rule: PM-MNT-003, PM-VOTE-009): recorded as funded from the repair fund — no money is posted; the cap is the
     * fund's to hold at the sign-off — and an item to ratify it is put before the next general assembly, at once.
     */
    // Rule: PM-MNT-003
    // Rule: PM-VOTE-009
    @Transactional
    fun takeUrgent(by: Asking, entranceId: UUID, workOrderId: UUID, take: TakeUrgentWorks): WorkOrder {
        val today = gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val order = store.orders(entranceId).singleOrNull { it.workOrderId == workOrderId } ?: throw NoSuchElementException("no work order $workOrderId")
        val decisionId = take.decisionId?.trim().orEmpty()
        require(decisionId.isNotEmpty() && decisionId.length <= 100) { "the assembly's decision that gives the standing authorisation is named by its id (PM-MNT-003)" }   // not-legal: a column width
        val canonical = decisions.standingAuthorisation(entranceId, decisionId)?.decisionId ?: decisionId   // a merged decision's either id (PM-VOTE-013)
        val authorisation = decisions.standingAuthorisations(entranceId, today).firstOrNull { it.decisionId == canonical }
        val (status, funding) = take(order.route, order.status, authorisation != null)
        try {
            store.addEntry(entranceId, workOrderId, order.history.size + 1, status, canonical, "PM-MNT-003", now(), by.party, funding)
        } catch (e: DuplicateKeyException) {
            throw UrgentNotTaken("the order changed meanwhile; read it again")
        }
        agenda.propose(
            entranceId, "maintenance.work_order:$workOrderId",
            "Утвърждаване на неотложни ремонтни работи, възложени от управителя въз основа на решение $canonical на общото събрание, " +
                "с разход от фонда за ремонт и обновяване: ${order.description}",
            "PM-MNT-003",
        )
        return read(entranceId, workOrderId)
    }

    /**
     * The works of an order are completed (Rule: PM-MNT-016): its contractor, the day — not after today in Sofia, not
     * before the order was raised — and the warranty its contract gives, recorded once and never changed. Only works the
     * assembly approved, the manager took, or a contractor owes under warranty are completed. A contract's warranty
     * shorter than the law's least for the works' category is recorded as stated and warned of on the order, never refused.
     */
    // Rule: PM-MNT-016
    @Transactional
    fun complete(by: Asking, entranceId: UUID, workOrderId: UUID, completion: RecordCompletion): WorkOrder {
        val today = gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val order = store.orders(entranceId).singleOrNull { it.workOrderId == workOrderId } ?: throw NoSuchElementException("no work order $workOrderId")
        val contractor = completion.contractor.orEmpty().filterNot { it.isISOControl() }.trim()
        require(contractor.isNotEmpty() && contractor.length <= 200) { "the contractor who did the works is named, in at most 200 characters (PM-MNT-016)" }   // not-legal: a column width
        val on = requireNotNull(completion.completedOn) { "the day the works were completed is required (PM-MNT-016)" }
        require(!on.isAfter(today) && !on.isBefore(order.raisedOn)) { "works are completed on a day from the order's raising to today (PM-MNT-016)" }
        val months = requireNotNull(completion.warrantyMonths) { "the warranty the contract gives, in months, is required (PM-MNT-016)" }
        require(months in 1..1200) { "the contract's warranty is a whole number of months, from 1 (PM-MNT-016)" }   // not-legal: 1200 bounds the date arithmetic
        val commissioned = completion.commissionedOn?.also { require(!it.isAfter(today) && !it.isBefore(on)) { "works are commissioned on a day from their completion to today (PM-MNT-016)" } }
        check(order.history.any { it.status in COMPLETABLE }) { "only works approved, taken under a standing authorisation or owed under warranty are completed (PM-MNT-016)" }
        check(order.completion == null) { "the works of this order are already completed" }
        try {
            store.complete(entranceId, workOrderId, Completion(contractor, on, months, completion.worksCategory, commissioned), now(), by.party)
            store.addEntry(entranceId, workOrderId, order.history.size + 1, WorkStatus.COMPLETED, null, "PM-MNT-016", now(), by.party)
        } catch (e: DuplicateKeyException) {
            throw IllegalStateException("the order changed meanwhile; read it again")
        }
        return read(entranceId, workOrderId)
    }

    private fun read(entranceId: UUID, workOrderId: UUID): WorkOrder = withRatification(entranceId, store.orders(entranceId).single { it.workOrderId == workOrderId })

    /** A taken order carries the item put before the next assembly to ratify it. */
    private fun withRatification(entranceId: UUID, order: WorkOrder): WorkOrder =
        if (order.history.none { it.status == WorkStatus.TAKEN }) order else order.copy(ratification = agenda.of(entranceId, "maintenance.work_order:${order.workOrderId}"))

    // Rule: PM-MNT-001
    // Rule: PM-MNT-002
    // Rule: PM-MNT-003
    @Transactional
    fun recordDecision(by: Asking, entranceId: UUID, workOrderId: UUID, decision: RecordAssemblyDecision): WorkOrder {
        gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val order = withRatification(entranceId, store.orders(entranceId).singleOrNull { it.workOrderId == workOrderId } ?: throw NoSuchElementException("no work order $workOrderId"))
        val decisionId = decision.decisionId?.trim().orEmpty()
        require(decisionId.isNotEmpty() && decisionId.length <= 100) { "the assembly's decision is named by its id" }   // not-legal: a column width
        val passed = decisions.passed(entranceId, decisionId)
        val answer = AssemblyAnswer(passed, if (passed) decisions.itemType(entranceId, decisionId) else null, decisions.agendaItem(entranceId, decisionId))
        // completing works decides nothing: the order stands where the assembly or the manager left it
        val standing = order.history.last { it.status != WorkStatus.COMPLETED }.status
        val (status, rule) = next(order.route, standing, answer, taken = order.history.any { it.status == WorkStatus.TAKEN }, ratificationItem = order.ratification?.agendaItemId)
        try {
            store.addEntry(entranceId, workOrderId, order.history.size + 1, status, decisionId, rule, now(), by.party)
        } catch (e: DuplicateKeyException) {
            throw DecisionDoesNotApprove("the order changed meanwhile; read it again")
        }
        return read(entranceId, workOrderId)
    }

    /** Today in Sofia when the policy allows; otherwise refused. */
    private fun gate(by: Asking, action: Action, entranceId: UUID): LocalDate {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        if (by.login == null || !policy.decide(by, action, Resource.OfEntrance(entranceId), today).allowed) throw WorkOrderForbidden(action.governedBy)
        return today
    }

    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)

    private companion object {
        val COMPLETABLE = setOf(WorkStatus.APPROVED, WorkStatus.TAKEN, WorkStatus.CONTRACTOR_WARRANTY)
    }
}
