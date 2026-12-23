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

/** Residents' defect reports, their triage and the entrance's SLA setting. Who is asking is the request's token, never a parameter. */
@RestController
@RequestMapping("/api/maintenance/entrances/{entranceId}")
class DefectReportController(private val defects: DefectReports, private val who: WhoIsAsking) {

    // Rule: PM-MNT-014
    @PostMapping("/defect-reports")
    fun report(@PathVariable entranceId: UUID, @RequestBody r: ReportDefect, signedIn: JwtAuthenticationToken?): DefectReport = defects.report(who.of(signedIn), entranceId, r)

    // Rule: PM-MNT-014
    @GetMapping("/defect-reports/mine")
    fun mine(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<DefectReport> = defects.mine(who.of(signedIn), entranceId)

    // Rule: PM-MNT-014
    @GetMapping("/defect-reports")
    fun all(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<DefectReport> = defects.all(who.of(signedIn), entranceId)

    // Rule: PM-MNT-014
    @PostMapping("/defect-reports/{reportId}/triage")
    fun triage(@PathVariable entranceId: UUID, @PathVariable reportId: UUID, @RequestBody t: TriageDefect, signedIn: JwtAuthenticationToken?): DefectReport =
        defects.triage(who.of(signedIn), entranceId, reportId, t)

    // Rule: PM-MNT-014
    @PostMapping("/defect-reports/{reportId}/work-order")
    fun convert(@PathVariable entranceId: UUID, @PathVariable reportId: UUID, @RequestBody c: ConvertDefect, signedIn: JwtAuthenticationToken?): DefectReport =
        defects.convert(who.of(signedIn), entranceId, reportId, c)

    // Rule: PM-MNT-014
    @PostMapping("/defect-reports/{reportId}/resolution")
    fun resolve(@PathVariable entranceId: UUID, @PathVariable reportId: UUID, signedIn: JwtAuthenticationToken?): DefectReport = defects.resolve(who.of(signedIn), entranceId, reportId)

    // Rule: PM-MNT-014
    @GetMapping("/defect-sla-settings")
    fun slas(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<DefectSla> = defects.slas(who.of(signedIn), entranceId)

    // Rule: PM-MNT-014
    @PostMapping("/defect-sla-settings")
    fun recordSla(@PathVariable entranceId: UUID, @RequestBody r: RecordDefectSla, signedIn: JwtAuthenticationToken?): DefectSla = defects.recordSla(who.of(signedIn), entranceId, r)

    @ExceptionHandler(DefectForbidden::class, WorkOrderForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: RuntimeException): Map<String, String> = mapOf(
        "error" to "reported and read as one's own by the entrance's owners and users; triaged by its manager and board, read by them and its controller",
        "rule" to ((e as? DefectForbidden)?.ruleId ?: (e as WorkOrderForbidden).ruleId),
    )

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
