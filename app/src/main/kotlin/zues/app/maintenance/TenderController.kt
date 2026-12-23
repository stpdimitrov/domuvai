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

/** Tendering on an entrance's work orders, and the entrance's tender setting. Who is asking is the request's token, never a parameter. */
@RestController
@RequestMapping("/api/maintenance/entrances/{entranceId}")
class TenderController(private val tenders: Tenders, private val who: WhoIsAsking) {

    // Rule: PM-MNT-013
    @GetMapping("/tender-settings")
    fun settings(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<TenderSetting> = tenders.settings(who.of(signedIn), entranceId)

    // Rule: PM-MNT-013
    @PostMapping("/tender-settings")
    fun recordSetting(@PathVariable entranceId: UUID, @RequestBody r: RecordTenderSetting, signedIn: JwtAuthenticationToken?): TenderSetting =
        tenders.recordSetting(who.of(signedIn), entranceId, r)

    // Rule: PM-MNT-013
    @GetMapping("/work-orders/{workOrderId}/tender")
    fun tender(@PathVariable entranceId: UUID, @PathVariable workOrderId: UUID, signedIn: JwtAuthenticationToken?): Tender = tenders.tender(who.of(signedIn), entranceId, workOrderId)

    // Rule: PM-MNT-013
    @PostMapping("/work-orders/{workOrderId}/tender/quotes")
    fun attach(@PathVariable entranceId: UUID, @PathVariable workOrderId: UUID, @RequestBody q: AttachQuote, signedIn: JwtAuthenticationToken?): Tender =
        tenders.attach(who.of(signedIn), entranceId, workOrderId, q)

    // Rule: PM-MNT-013
    @PostMapping("/work-orders/{workOrderId}/tender/approval")
    fun approve(@PathVariable entranceId: UUID, @PathVariable workOrderId: UUID, @RequestBody a: ApproveTender, signedIn: JwtAuthenticationToken?): Tender =
        tenders.approve(who.of(signedIn), entranceId, workOrderId, a)

    @ExceptionHandler(TooFewQuotes::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onTooFew(e: TooFewQuotes): Map<String, String> = mapOf("error" to (e.message ?: "too few quotes"), "rule" to e.ruleId)

    @ExceptionHandler(WorkOrderForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: WorkOrderForbidden): Map<String, String> = mapOf("error" to "recorded by the entrance's manager and board, read by them and its controller", "rule" to e.ruleId)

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
