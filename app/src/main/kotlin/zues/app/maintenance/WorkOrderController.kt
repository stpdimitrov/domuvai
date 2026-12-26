package zues.app.maintenance

import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.policy.WhoIsAsking
import java.util.UUID

/** An entrance's work orders. Who is asking is the request's token, never a parameter. */
@RestController
@RequestMapping("/api/maintenance/entrances/{entranceId}/work-orders")
class WorkOrderController(private val orders: WorkOrders, private val who: WhoIsAsking) {

    // Rule: PM-MNT-001
    @GetMapping
    fun list(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<WorkOrder> = orders.orders(who.of(signedIn), entranceId)

    // Rule: PM-MNT-001
    // Rule: PM-MNT-016
    @PostMapping
    fun raise(@PathVariable entranceId: UUID, @RequestBody order: RaiseWorkOrder, signedIn: JwtAuthenticationToken?): WorkOrder =
        orders.raise(who.of(signedIn), entranceId, order)

    // Rule: PM-MNT-001
    // Rule: PM-MNT-002
    @PostMapping("/{workOrderId}/assembly-decision")
    fun decide(@PathVariable entranceId: UUID, @PathVariable workOrderId: UUID, @RequestBody decision: RecordAssemblyDecision, signedIn: JwtAuthenticationToken?): WorkOrder =
        orders.recordDecision(who.of(signedIn), entranceId, workOrderId, decision)

    // Rule: PM-MNT-003
    @PostMapping("/{workOrderId}/urgent-take")
    fun takeUrgent(@PathVariable entranceId: UUID, @PathVariable workOrderId: UUID, @RequestBody take: TakeUrgentWorks, signedIn: JwtAuthenticationToken?): WorkOrder =
        orders.takeUrgent(who.of(signedIn), entranceId, workOrderId, take)

    // Rule: PM-MNT-016
    @PostMapping("/{workOrderId}/completion")
    fun complete(@PathVariable entranceId: UUID, @PathVariable workOrderId: UUID, @RequestBody completion: RecordCompletion, signedIn: JwtAuthenticationToken?): WorkOrder =
        orders.complete(who.of(signedIn), entranceId, workOrderId, completion)

    @ExceptionHandler(UrgentNotTaken::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onNotTaken(e: UrgentNotTaken): Map<String, String> = mapOf("error" to (e.message ?: "not taken"), "rule" to e.ruleId)

    @ExceptionHandler(WorkOrderForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: WorkOrderForbidden): Map<String, String> = mapOf("error" to "raised by the entrance's manager and board, read by them and its controller", "rule" to e.ruleId)

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    @ExceptionHandler(IllegalStateException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: IllegalStateException): Map<String, String> = mapOf("error" to (e.message ?: "conflict"))

    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}
