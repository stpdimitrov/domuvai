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

/** The day a mandate ended, and the protocol or act that ended it. */
data class EndMandate(val on: LocalDate? = null, val protocolRef: String? = null)

/**
 * Who holds an entrance's offices — its manager, board, controller, cashier — said by the deployment's administrator
 * from the protocol that elected them, and by nobody else (PM-SEC-001). The administrator is the login of the request's
 * token, never a parameter; everybody else gets a 403. A new manager or board ends the mandates it succeeds
 * (PM-GOV-004). Every act, and every refused attempt, is on the record (PM-SEC-004). With sign-in switched off in so
 * many words a mandate is recorded, naming nobody; its end is not.
 */
@RestController
@RequestMapping("/api/identity/entrances/{entranceId}/mandates")
class MandateController(private val administration: MandateAdministration, private val reading: MandateReading, private val who: WhoAsks) {

    /**
     * Every mandate in force in the entrance on [on] — today in Sofia if none is given — and how each stands: in term,
     * an election due and by when, or acting past term and since when (PM-GOV-004, PM-GOV-005). The office-holder is a
     * party's id, with the registry's name beside it for a reader of the book only (PM-BOOK-006). Read by the
     * entrance's manager, board and controller and by the administrator; anybody else is a 403. No task is stored or sent from it.
     */
    @GetMapping
    fun read(@PathVariable entranceId: UUID, @RequestParam(required = false) on: String?, signedIn: JwtAuthenticationToken?): List<StandingMandate> =
        when (val answer = reading.read(who.of(signedIn), entranceId, on?.let(::aDay))) {
            is MandateAnswer.Done -> answer.value
            is MandateAnswer.Refused -> throw MandatesReadForbidden(answer.ruleId)
        }

    /** A day as the caller wrote it: an ISO date of an ordinary year, or the caller's error. */
    private fun aDay(text: String): LocalDate =
        runCatching { LocalDate.parse(text) }.getOrNull()?.takeIf { it.year in 1900..2999 } ?: throw IllegalArgumentException("on must be an ISO date (YYYY-MM-DD)")

    @PostMapping
    fun record(@PathVariable entranceId: UUID, @RequestBody request: RecordMandate, signedIn: JwtAuthenticationToken?): MandateRecorded =
        done(administration.record(who.of(signedIn), entranceId, request))

    /** A management board elected as one act: every member's mandate, or none (PM-GOV-003). */
    // Rule: PM-GOV-003
    @PostMapping("/board")
    fun elect(@PathVariable entranceId: UUID, @RequestBody request: ElectBoard, signedIn: JwtAuthenticationToken?): BoardElected =
        done(administration.elect(who.of(signedIn), entranceId, request))

    @PostMapping("/{mandateId}/end")
    fun end(@PathVariable entranceId: UUID, @PathVariable mandateId: UUID, @RequestBody request: EndMandate, signedIn: JwtAuthenticationToken?): MandateEnded =
        done(administration.end(who.of(signedIn), entranceId, mandateId, request.on, request.protocolRef))

    /** The refusal leaves the service as an answer, so its entry is kept; it becomes a 403 only here. */
    private fun <T> done(answer: MandateAnswer<T>): T = when (answer) {
        is MandateAnswer.Done -> answer.value
        is MandateAnswer.Refused -> throw MandateAdministrationForbidden(answer.ruleId)
    }

    /** Not the deployment's administrator → 403, naming the rule. Nobody signed in is refused the same way. */
    @ExceptionHandler(MandateAdministrationForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: MandateAdministrationForbidden): Map<String, String> = mapOf("error" to "a mandate is recorded by the deployment's administrator", "rule" to e.ruleId)

    /** Not the entrance's manager, board or controller, nor the administrator → 403, naming the rule. */
    @ExceptionHandler(MandatesReadForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onReadForbidden(e: MandatesReadForbidden): Map<String, String> =
        mapOf("error" to "an entrance's mandates are read by its manager, its board, its controller and the deployment's administrator", "rule" to e.ruleId)

    /** No such entrance, or no such mandate in it, when one is recorded or ended → 404 — said only to the administrator. */
    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** A mandate beside or behind one already recorded → 409: mandates are recorded in the order they began. */
    @ExceptionHandler(MandateOutOfOrder::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onOutOfOrder(e: MandateOutOfOrder): Map<String, String> = mapOf("error" to (e.message ?: "out of order"))

    /** The firm's mandate without a passed delegation decision of this entrance → 409, nothing stored (PM-PMC-004). */
    @ExceptionHandler(DelegationNotDecided::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    // Rule: PM-PMC-004
    fun onNotDelegated(e: DelegationNotDecided): Map<String, String> = mapOf("error" to (e.message ?: "no delegation decision"), "rule" to "PM-PMC-004")

    /** A firm's feature asked of a self-managed deployment → 409 naming the rule; nothing stored (PM-PMC-014). */
    @ExceptionHandler(NotInThisDeployment::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    // Rule: PM-PMC-014
    fun onNotInThisDeployment(e: NotInThisDeployment): Map<String, String> = mapOf("error" to (e.message ?: "not in this deployment"), "rule" to "PM-PMC-014")

    /** Another chair of the board in force on a day the new one would be → 409: one chair at a time (PM-FUND-004). */
    @ExceptionHandler(MandateChairTaken::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onChairTaken(e: MandateChairTaken): Map<String, String> = mapOf("error" to (e.message ?: "the board has a chair"), "rule" to "PM-FUND-004")

    /** The party holds no title in the entrance on the mandate's first day → 400: only an owner or a user sits on a board. */
    // Rule: PM-GOV-006
    @ExceptionHandler(MandateHolderUntitled::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onUntitled(e: MandateHolderUntitled): Map<String, String> = mapOf("error" to (e.message ?: "no title"), "rule" to "PM-GOV-006")

    /** A board of an even number of members, or fewer than the law's minimum on its first day → 400, naming the rule; nothing is stored. */
    // Rule: PM-GOV-003
    @ExceptionHandler(BoardSizeUnlawful::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onBoardSize(e: BoardSizeUnlawful): Map<String, String> = mapOf("error" to (e.message ?: "the board's size"), "rule" to "PM-GOV-003")

    /** The mandate has an end already → 409: the day is recorded once. */
    @ExceptionHandler(MandateAlreadyEnded::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onEnded(e: MandateAlreadyEnded): Map<String, String> = mapOf("error" to (e.message ?: "already ended"))

    /** Something the mandate lacks, a party nobody registered, a mandate too long, a day that is not one → 400. */
    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))
}

/** The policy refused this caller; the entry of the refusal, if they are signed in, is already written. */
class MandateAdministrationForbidden(val ruleId: String) : RuntimeException("refused by $ruleId")

/** The policy refused to show this caller the entrance's mandates. */
class MandatesReadForbidden(val ruleId: String) : RuntimeException("refused by $ruleId")
