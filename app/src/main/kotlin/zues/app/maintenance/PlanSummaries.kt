package zues.app.maintenance

import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.app.policy.WhoIsAsking
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/** One item of the plan in force, as the general assembly adopted it. */
data class SummaryPlanItem(val commonPart: String, val works: PlanWorks, val worksClass: WorkClass, val plannedYear: Int, val estimateMinor: Long)

/** The plan in force: its version, the decision that adopted it, the day, the years it covers and its items — no earlier version. */
data class SummaryPlan(val version: Int, val decisionId: String, val adoptedOn: LocalDate, val fromYear: Int, val toYear: Int, val items: List<SummaryPlanItem>)

/** An open work: what it is, its class, its state and the day it was raised — no actor, contractor, history or document. */
data class OpenWork(val description: String, val workClass: WorkClass, val status: WorkStatus, val raisedOn: LocalDate)

/** What an owner or user sees of the entrance's outstanding plans on [on]: the plan in force — none before one is adopted — and the open works. */
data class PlanSummary(val entranceId: UUID, val on: LocalDate, val plan: SummaryPlan?, val openWorks: List<OpenWork>)

/** The narrow view as a pure function: the plan in force on [on] and every work not completed, in the fields above only. */
// Rule: PM-ORG-012
fun planSummary(entranceId: UUID, on: LocalDate, versions: List<RepairPlan>, orders: List<WorkOrder>): PlanSummary =
    PlanSummary(
        entranceId, on,
        planInForce(versions, on)?.let { p ->
            SummaryPlan(p.version, p.decisionId, p.adoptedOn, p.fromYear, p.toYear, p.items.map { SummaryPlanItem(it.commonPart, it.works, it.worksClass, it.plannedYear, it.estimateMinor) })
        },
        orders.filter { it.status != WorkStatus.COMPLETED }.map { OpenWork(it.description, it.workClass, it.status, it.raisedOn) },
    )

/**
 * The entrance's repair plan in force and its open works, for its owners and users (Rule: PM-ORG-012 — the assembly's
 * decisions bind them, so they see the plans outstanding; the owner's decision on #1156, a narrow view). Its own line
 * in the matrix, READ_PLAN_SUMMARY; the work orders' read is unchanged. Reads only. Serves BOTH modes.
 */
@Service
class PlanSummaries(private val plans: RepairPlanStore, private val orders: WorkOrderStore, private val policy: Policy, private val clock: Clock) {

    // Rule: PM-ORG-012
    // Rule: PM-SEC-001
    @Transactional(readOnly = true)
    fun of(by: Asking, entranceId: UUID): PlanSummary {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        val action = Action.READ_PLAN_SUMMARY
        if (by.login == null || !policy.decide(by, action, Resource.OfEntrance(entranceId), today).allowed) throw WorkOrderForbidden(action.governedBy)
        return planSummary(entranceId, today, plans.versions(entranceId), orders.orders(entranceId))
    }
}

/** The narrow read of an entrance's plan and open works. Who is asking is the request's token, never a parameter. */
@RestController
class PlanSummaryController(private val summaries: PlanSummaries, private val who: WhoIsAsking) {

    // Rule: PM-ORG-012
    @GetMapping("/api/maintenance/entrances/{entranceId}/plan-summary")
    fun summary(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): PlanSummary = summaries.of(who.of(signedIn), entranceId)

    @ExceptionHandler(WorkOrderForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: WorkOrderForbidden): Map<String, String> = mapOf("error" to "read by the entrance's owners and users", "rule" to e.ruleId)
}
