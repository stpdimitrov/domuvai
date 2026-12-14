package zues.app.identity_org

import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate
import java.util.UUID

/**
 * The professional manager's register entry beside the entrance's mandates (PM-PMC-001): recorded on the firm's own
 * mandate by the deployment's administrator, as a mandate is; read, with its standing, by whoever reads the mandates.
 * Anybody else is a 403.
 */
@RestController
@RequestMapping("/api/identity/entrances/{entranceId}/mandates")
class PmRegistrationController(private val registrations: PmRegistrations, private val who: WhoAsks, private val insurances: PmInsurances) {

    // Rule: PM-PMC-001
    @PostMapping("/{mandateId}/pm-registration")
    fun record(@PathVariable entranceId: UUID, @PathVariable mandateId: UUID, @RequestBody request: RecordPmRegistration, signedIn: JwtAuthenticationToken?): PmRegistrationEntry =
        when (val answer = registrations.record(who.of(signedIn), entranceId, mandateId, request)) {
            is MandateAnswer.Done -> answer.value
            is MandateAnswer.Refused -> throw MandateAdministrationForbidden(answer.ruleId)
        }

    /** A liability insurance policy on the firm's own mandate, recorded as the register entry is (PM-PMC-003). */
    // Rule: PM-PMC-003
    @PostMapping("/{mandateId}/pm-insurance")
    fun recordInsurance(@PathVariable entranceId: UUID, @PathVariable mandateId: UUID, @RequestBody request: RecordPmInsurance, signedIn: JwtAuthenticationToken?): InsurancePolicy =
        when (val answer = insurances.record(who.of(signedIn), entranceId, mandateId, request)) {
            is MandateAnswer.Done -> answer.value
            is MandateAnswer.Refused -> throw MandateAdministrationForbidden(answer.ruleId)
        }

    // Rule: PM-PMC-001
    // Rule: PM-PMC-003
    @GetMapping("/pm-registration")
    fun read(@PathVariable entranceId: UUID, @RequestParam(required = false) on: String?, signedIn: JwtAuthenticationToken?): PmRegistrationStanding =
        when (val answer = registrations.read(who.of(signedIn), entranceId, on?.let(::aDay))) {
            is MandateAnswer.Done -> answer.value
            is MandateAnswer.Refused -> throw MandatesReadForbidden(answer.ruleId)
        }

    private fun aDay(text: String): LocalDate =
        runCatching { LocalDate.parse(text) }.getOrNull()?.takeIf { it.year in 1900..2999 } ?: throw IllegalArgumentException("on must be an ISO date (YYYY-MM-DD)")

    /** Another office's mandate → 400 naming the rule; nothing is stored. */
    // Rule: PM-PMC-001
    @ExceptionHandler(NotTheFirmsMandate::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onNotTheFirm(e: NotTheFirmsMandate): Map<String, String> = mapOf("error" to (e.message ?: "not the firm's mandate"), "rule" to (Regex("PM-PMC-00[13]").find(e.message.orEmpty())?.value ?: "PM-PMC-001"))

    /** A firm's feature asked of a self-managed deployment → 409 naming the rule; nothing stored (PM-PMC-014). */
    @ExceptionHandler(NotInThisDeployment::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    // Rule: PM-PMC-014
    fun onNotInThisDeployment(e: NotInThisDeployment): Map<String, String> = mapOf("error" to (e.message ?: "not in this deployment"), "rule" to "PM-PMC-014")

    @ExceptionHandler(MandateAdministrationForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: MandateAdministrationForbidden): Map<String, String> = mapOf("error" to "a register entry is recorded by the deployment's administrator", "rule" to e.ruleId)

    @ExceptionHandler(MandatesReadForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onReadForbidden(e: MandatesReadForbidden): Map<String, String> =
        mapOf("error" to "the firm's register entry is read by whoever reads the entrance's mandates", "rule" to e.ruleId)

    /** No such mandate in the entrance → 404, said only to the administrator. */
    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** Something the entry lacks, or a day that is not one → 400. */
    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}
