package zues.app.registry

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
import zues.app.identity_org.WhoAsks
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.UUID

/**
 * A declaration to file, for which unit and why. The declarant is the sign-in's party; `partyId` names another
 * declarant only when the manager or the board record one handed in (PM-BOOK-005). The filing date is never the caller's.
 */
data class FileDeclarationRequest(val unitId: UUID, val partyId: UUID? = null, val kind: String = DeclarationKind.ACQUISITION.name)

/** A declaration filed; [state] PENDING when it awaits the manager's approval, ENTERED when entered as filed (PM-BOOK-009). */
data class DeclarationFiled(val id: UUID, val filedOn: LocalDate, val templateVersion: String, val state: String)

/** The manager's or the board's answer to a pending declaration: APPROVED or REJECTED, and why (PM-BOOK-009). */
data class DecideDeclarationRequest(val outcome: String, val reason: String)

/**
 * Declarations for entry in the book (PM-BOOK-003, PM-BOOK-004) and who owes one as of a date —
 * omit it and it is today in Sofia (PM-SYS-004).
 */
@RestController
@RequestMapping("/api/registry/entrances/{entranceId}/book/declarations")
class DeclarationController(
    private val filing: DeclarationFiling,
    private val lists: BookLists,
    private val who: WhoAsks,
    private val clock: Clock,
) {

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun file(@PathVariable entranceId: UUID, @RequestBody request: FileDeclarationRequest, signedIn: JwtAuthenticationToken?): DeclarationFiled =
        filing.file(entranceId, request.unitId, request.partyId, request.kind, who.of(signedIn))
            .let { DeclarationFiled(it.id, it.filedOn, it.templateVersion, (if (it.awaitsApproval) DeclarationState.PENDING else DeclarationState.ENTERED).name) }

    /**
     * The entrance's declarations — or one unit's — each with where it stands (PM-BOOK-009); read by the manager, the
     * board and the controller of the entrance, and by an owner for a unit they hold (PM-SEC-002); anybody else is a 403
     * (PM-BOOK-006), and every answer is entered in the book's access log (PM-BOOK-007).
     */
    @GetMapping
    fun declarations(@PathVariable entranceId: UUID, @RequestParam(required = false) unitId: UUID?, signedIn: JwtAuthenticationToken?): List<DeclarationView> =
        lists.declarations(entranceId, unitId, LocalDate.parse(toSofiaDate(clock.instant())), who.of(signedIn)).orForbidden()

    /**
     * The manager or the board approve or reject a declaration awaiting approval, with a reason (PM-BOOK-009) — a
     * decision of its own, the filed declaration untouched (PM-SEC-004). Anybody else is a 403; one already answered, or
     * entered as filed, a 409.
     */
    @PostMapping("/{declarationId}/decision")
    @ResponseStatus(HttpStatus.CREATED)
    fun decide(@PathVariable entranceId: UUID, @PathVariable declarationId: UUID, @RequestBody request: DecideDeclarationRequest, signedIn: JwtAuthenticationToken?): DeclarationView =
        filing.decide(entranceId, declarationId, request.outcome, request.reason, who.of(signedIn))

    /**
     * Who is past the deadline to declare for the book, by name — read by the manager, the board and the controller of
     * the entrance, as the sign-in says who is asking; anybody else is a 403 (PM-BOOK-006). Every answer is entered in
     * the book's access log (PM-BOOK-007).
     */
    @GetMapping("/overdue")
    fun overdue(@PathVariable entranceId: UUID, @RequestParam(required = false) on: String?, signedIn: JwtAuthenticationToken?): List<OverdueDeclaration> =
        lists.overdue(entranceId, on?.let { LocalDate.parse(it) } ?: LocalDate.parse(toSofiaDate(clock.instant())), who.of(signedIn)).orForbidden()

    /** An unknown declaration kind, or a malformed `on` date, is the caller's error. */
    @ExceptionHandler(IllegalArgumentException::class, DateTimeParseException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: RuntimeException): Map<String, String> = mapOf("error" to (e.message ?: "invalid request"))

    /** A declaration already answered, or entered as filed and so with nothing to answer. */
    @ExceptionHandler(IllegalStateException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: IllegalStateException): Map<String, String> = mapOf("error" to (e.message ?: "conflict"))

    /** No such unit, party, declaration or entrance. */
    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))
}
