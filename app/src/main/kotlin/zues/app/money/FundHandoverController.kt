package zues.app.money

import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.WhoAsks
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.UUID

/** A handover to state the fund for (PM-FUND-010): ISO dates, the two sides, and the balance on the bank's own statement. Who records it is the sign-in's party. */
data class IssueHandoverRequest(
    val handoverOn: String,
    val from: String? = null,                     // the period's first day; without it, from the fund's first record
    val outgoingPartyId: UUID,
    val incomingPartyId: UUID,
    val bankBalanceMinor: Long? = null,           // required: the balance on the bank's own statement, never a default
)

/** Which side signs (PM-FUND-010): OUTGOING or INCOMING. Who signs is the sign-in's party, never a body's word. */
data class SignHandoverRequest(val side: HandoverSide)

/** The outgoing side's paper signature of the act (PM-GOV-018): the hash it covers, the evidence document's reference, the ISO day signed. */
data class PaperActRequest(val signedHash: String, val evidenceRef: String, val signedOn: String)

/**
 * The repair fund's handover statements (Rule: PM-FUND-010): issued once, read back as issued, listed newest first.
 * Issuing takes an `Idempotency-Key` (DEVBRIEF §8): a repeat returns the statement first issued, never a second one.
 */
@RestController
@RequestMapping("/api/money/entrances/{entranceId}/fund/handover-statements")
class FundHandoverController(
    private val handovers: FundHandoverService,
    private val signing: HandoverSignatureService,
    private val paper: HandoverPaperActService,
    private val access: MoneyAccess,
    private val who: WhoAsks,
) {

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun issue(
        @PathVariable entranceId: UUID,
        @RequestHeader("Idempotency-Key") idempotencyKey: String,
        @RequestBody request: IssueHandoverRequest,
        signedIn: JwtAuthenticationToken?,
    ): HandoverStatementView {
        val recordedBy = access.keeper(entranceId, who.of(signedIn))
        return handovers.issue(
            entranceId, idempotencyKey,
            IssueHandover(
                LocalDate.parse(request.handoverOn), request.from?.let(LocalDate::parse),
                request.outgoingPartyId, request.incomingPartyId,
                requireNotNull(request.bankBalanceMinor) { "bankBalanceMinor is the balance on the bank's own statement for the handover date — required" },
                recordedBy,
            ),
        )
    }

    @GetMapping
    fun list(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<HandoverStatementView> {
        val asking = who.of(signedIn)
        access.fund(entranceId, asking)
        val parties = access.seesFundParties(entranceId, asking)                       // Rule: PM-SEC-002
        return handovers.list(entranceId).map { if (parties) it else it.withoutParties() }
    }

    @GetMapping("/{statementId}")
    fun find(@PathVariable entranceId: UUID, @PathVariable statementId: UUID, signedIn: JwtAuthenticationToken?): HandoverStatementView {
        val asking = who.of(signedIn)
        access.fund(entranceId, asking)
        return handovers.find(entranceId, statementId).let { if (access.seesFundParties(entranceId, asking)) it else it.withoutParties() }
    }

    /** Rule: PM-FUND-010 — one side signs the statement's hash through the signing port (ADR-015): only the party the statement names on it. */
    @PostMapping("/{statementId}/signatures")
    @ResponseStatus(HttpStatus.CREATED)
    fun sign(
        @PathVariable entranceId: UUID, @PathVariable statementId: UUID, @RequestBody request: SignHandoverRequest, signedIn: JwtAuthenticationToken?,
    ): HandoverSigning = signing.sign(entranceId, statementId, request.side, access.signer(who.of(signedIn)))

    /** Rule: PM-FUND-010 — the statement's signatures and whether it is SIGNED; read as the fund is, an owner without who signed (PM-SEC-002). */
    @GetMapping("/{statementId}/signatures")
    fun signatures(@PathVariable entranceId: UUID, @PathVariable statementId: UUID, signedIn: JwtAuthenticationToken?): HandoverSigning {
        val asking = who.of(signedIn)
        access.fund(entranceId, asking)
        return signing.signing(entranceId, statementId).let { if (access.seesFundParties(entranceId, asking)) it else it.withoutParties() }
    }

    /** Rule: PM-GOV-018 — the outgoing side signed on paper: recorded by the incoming party the statement names, or the administrator. */
    @PostMapping("/{statementId}/paper-act")
    @ResponseStatus(HttpStatus.CREATED)
    fun recordPaperAct(
        @PathVariable entranceId: UUID, @PathVariable statementId: UUID, @RequestBody request: PaperActRequest, signedIn: JwtAuthenticationToken?,
    ): HandoverPaperActView = paper.record(
        entranceId, statementId, RecordPaperAct(request.signedHash, request.evidenceRef, LocalDate.parse(request.signedOn)),
        access.paperRecorder(entranceId, who.of(signedIn)),
    )

    /** Rule: PM-GOV-018 — the statement's paper act, read as the fund is: an owner without who recorded it (PM-SEC-002). 404 when none. */
    @GetMapping("/{statementId}/paper-act")
    fun paperAct(@PathVariable entranceId: UUID, @PathVariable statementId: UUID, signedIn: JwtAuthenticationToken?): HandoverPaperActView {
        val asking = who.of(signedIn)
        access.fund(entranceId, asking)
        val act = paper.find(entranceId, statementId) ?: throw NoSuchElementException("statement $statementId has no paper act recorded")
        return if (access.seesFundParties(entranceId, asking)) act else act.withoutParties()
    }

    /** Signed in as another party than the one the statement names on that side, or as no party → 403. */
    @ExceptionHandler(NotTheNamedParty::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onNotNamed(e: NotTheNamedParty): Map<String, String> = mapOf("error" to (e.message ?: "not the party named on the statement"), "rule" to "PM-FUND-010")

    /** No signature provider configured → 503: the statement stays issued and unsigned (ADR-015 §2.6). */
    @ExceptionHandler(SigningUnavailable::class)
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    fun onUnavailable(e: SigningUnavailable): Map<String, String> = mapOf("error" to (e.message ?: "signing unavailable"))

    /** A side that has already signed, or a signature over another hash than the statement's → 409; nothing is recorded. */
    @ExceptionHandler(SignatureRefused::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onSigningConflict(e: SignatureRefused): Map<String, String> = mapOf("error" to (e.message ?: "the signature conflicts with the statement"))

    /** A missing bank balance, a handover date after today, a period starting after it, or one party on both sides → 400. */
    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid handover"))

    @ExceptionHandler(DateTimeParseException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onBadDate(e: DateTimeParseException): Map<String, String> = mapOf("error" to "handoverOn and from are ISO dates (YYYY-MM-DD)")

    /** No repair fund account, or no such statement for the entrance → 404. */
    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** A key already used for a different request, or taken by one racing this → 409. */
    @ExceptionHandler(IdempotencyKeyReused::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onKeyReused(e: RuntimeException): Map<String, String> =
        mapOf("error" to "Idempotency-Key was already used for a different request")

    /** Backstop for the table: a party that is not registered, or a check the statement fails → 409. */
    @ExceptionHandler(DataIntegrityViolationException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onIntegrity(e: DataIntegrityViolationException): Map<String, String> =
        mapOf("error" to "the statement conflicts with the fund's records, or a party named on it is not registered")
}
