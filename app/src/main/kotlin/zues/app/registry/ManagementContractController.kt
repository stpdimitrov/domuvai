package zues.app.registry

import org.springframework.dao.DataIntegrityViolationException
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
import zues.app.identity_org.WhoAsks
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.UUID

/** A closed complex's management contract as recorded: dates are ISO days; the entry reference and date both or neither. */
data class RecordManagementContractRequest(
    val notaryDeed: String? = null,
    val deedDate: String? = null,
    val entryReference: String? = null,
    val entryDate: String? = null,
    val documentId: UUID? = null,
    val supersedes: UUID? = null,
)

data class ManagementContractView(
    val id: UUID,
    val notaryDeed: String,
    val deedDate: LocalDate,
    val entryReference: String?,
    val entryDate: LocalDate?,
    val documentId: UUID,
    val documentHash: String,
    val supersedes: UUID?,
)

/** A clause of a stored contract: its reference as the contract numbers it, what it rules on, and an optional note. */
data class RecordContractClauseRequest(
    val clauseRef: String? = null,
    val subject: ContractClauseSubject? = null,
    val note: String? = null,
)

data class ContractClauseView(
    val id: UUID,
    val contractId: UUID,
    val clauseRef: String,
    val subject: ContractClauseSubject,
    val note: String?,
)

/**
 * A closed complex's management contract over HTTP (PM-ORG-006, PM-ORG-007): recorded and read by the deployment's
 * administrator, as the sign-in says who is asking; anybody else is a 403. Recorded for any other management form → 409.
 */
@RestController
@RequestMapping("/api/registry/entrances/{entranceId}/management-contracts")
class ManagementContractController(private val contracts: ManagementContracts, private val who: WhoAsks) {

    // Rule: PM-ORG-006
    // Rule: PM-ORG-007
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun record(
        @PathVariable entranceId: UUID,
        @RequestBody request: RecordManagementContractRequest,
        signedIn: JwtAuthenticationToken?,
    ): ManagementContractView = view(
        contracts.record(
            entranceId,
            RecordManagementContract(
                request.notaryDeed, request.deedDate?.let(LocalDate::parse), request.entryReference,
                request.entryDate?.let(LocalDate::parse), request.documentId, request.supersedes,
            ),
            who.of(signedIn),
        ),
    )

    // Rule: PM-ORG-006
    @GetMapping
    fun history(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): List<ManagementContractView> =
        contracts.history(entranceId, who.of(signedIn)).map { view(it) }

    // Rule: PM-ORG-006
    @PostMapping("/{contractId}/clauses")
    @ResponseStatus(HttpStatus.CREATED)
    fun recordClause(
        @PathVariable entranceId: UUID,
        @PathVariable contractId: UUID,
        @RequestBody request: RecordContractClauseRequest,
        signedIn: JwtAuthenticationToken?,
    ): ContractClauseView = view(
        contracts.recordClause(entranceId, contractId, RecordContractClause(request.clauseRef, request.subject, request.note), who.of(signedIn)),
    )

    // Rule: PM-ORG-006
    @GetMapping("/{contractId}/clauses")
    fun clauses(
        @PathVariable entranceId: UUID,
        @PathVariable contractId: UUID,
        signedIn: JwtAuthenticationToken?,
    ): List<ContractClauseView> = contracts.clausesOf(entranceId, contractId, who.of(signedIn)).map { view(it) }

    private fun view(c: ManagementContractClause) = ContractClauseView(c.id, c.contractId, c.clauseRef, c.subject, c.note)

    private fun view(c: ManagementContract) =
        ManagementContractView(c.id, c.notaryDeed, c.deedDate, c.entryReference, c.entryDate, c.documentId, c.documentHash, c.supersedes)

    @ExceptionHandler(IllegalArgumentException::class, DateTimeParseException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: RuntimeException): Map<String, String> = mapOf("error" to (e.message ?: "invalid request"))

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** Not a closed complex, a stale supersede, or a second record racing the first. */
    @ExceptionHandler(ManagementContractConflict::class, DataIntegrityViolationException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: RuntimeException): Map<String, String> =
        mapOf("error" to ((e as? ManagementContractConflict)?.message ?: "PM-ORG-006: a new record supersedes the latest"))
}
