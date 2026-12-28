package zues.app.assembly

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
import zues.app.identity_org.PartyNames
import zues.app.identity_org.WhoAsks
import java.time.Instant
import java.util.UUID

data class ProxyView(
    val id: UUID,
    val principalPartyId: UUID,
    val agentPartyId: UUID,
    val agentKind: String,
    val scope: String,
    val items: List<Int>,
    val form: String,
    val registeredAt: Instant,
    val recordedBy: UUID?,
    val authorisationHash: String?,
    /** The lawyer's bar registration, as stated with a lawyer's authorisation (PM-GA-011); absent with any other form. */
    val barRegistration: String? = null,
    /** The name of the principal and of the agent, to the manager, the board and the controller only — absent otherwise. */
    val names: Map<UUID, String>? = null,
)

/** A refusal; [limit] is the number one person may represent, when that is why (PM-GA-010). */
data class ProxyRefused(val error: String, val limit: Int? = null)

/** What a principal states when appointing their proxy. Who the principal is, is the sign-in's party. */
data class AppointProxyRequest(
    val agentPartyId: UUID,
    val agentKind: String,
    val scope: String,
    val items: List<Int> = emptyList(),
    val form: String,
    /** Named only by whoever runs the assembly, recording a written authorisation; anybody else naming another is refused. */
    val principalPartyId: UUID? = null,
    /** The SHA-256 of the written authorisation handed over — required with a principal other than the caller, and only then. */
    val authorisationHash: String? = null,
    /** The lawyer's bar registration — required with a LAWYER_AUTHORISATION, and only then; recorded as stated (PM-GA-011). */
    val barRegistration: String? = null,
)

/**
 * Proxies for a general assembly (PM-GA-009, PM-GA-010). A proxy is appointed by the one it represents, signed in —
 * an owner or a holder of use in the entrance today — or recorded by whoever runs the assembly from a written
 * authorisation they were handed, with the document's SHA-256 (PM-SEC-001). Anybody else naming a principal is a 403.
 * A proxy is registered under an `Idempotency-Key` (PM-SYS-014): the same request sent again — a device's queue
 * replayed — registers nothing more and is answered with the proxy it first made; the same key for another request is a 409.
 * The proxies are read as the assembly is.
 * A body that cannot be read is a 400 for anyone.
 */
@RestController
@RequestMapping("/api/assembly/entrances/{entranceId}/assemblies/{assemblyId}/proxies")
class ProxyController(private val acts: AssemblyActs, private val proxies: ProxyService, private val reads: AssemblyReads, private val who: WhoAsks, private val names: PartyNames, private val rows: AssemblyRows) {

    // Rule: PM-GA-009
    // Rule: PM-GA-011
    // Rule: PM-SEC-001
    // Rule: PM-SYS-014
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun register(
        @PathVariable entranceId: UUID, @PathVariable assemblyId: UUID, @RequestBody request: AppointProxyRequest,
        @RequestHeader("Idempotency-Key") idempotencyKey: String, signedIn: JwtAuthenticationToken?,
    ): ProxyView = view(acts.registerProxy(who.of(signedIn), entranceId, assemblyId, idempotencyKey, request))

    // Rule: PM-SEC-001
    // Rule: PM-BOOK-006
    // Rule: PM-BOOK-007
    // Rule: PM-BOOK-011
    // Rule: PM-SEC-002
    @GetMapping
    fun list(@PathVariable entranceId: UUID, @PathVariable assemblyId: UUID, signedIn: JwtAuthenticationToken?): List<ProxyView> {
        val asking = who.of(signedIn)
        reads.require(entranceId, asking)
        val appointed = proxies.forAssembly(entranceId, assemblyId)
        val served = names.beside(entranceId, asking, appointed.flatMap { listOf(it.principalPartyId, it.agentPartyId) }, NamedRead.PROXIES)
        return appointed.map { view(it, served) }
    }

    private fun view(p: Proxy, served: Map<UUID, String>? = null) = ProxyView(
        p.id, p.principalPartyId, p.agentPartyId, p.agentKind, p.scope,
        p.scopeItems?.split(",")?.map { it.toInt() } ?: emptyList(), p.form, p.registeredAt, p.recordedBy, p.authorisationHash,
        rows.open(p.entranceId, BAR_REGISTRATION, p.barRegistrationSealed, p.barRegistration),   // PM-SEC-010
        served.of(p.principalPartyId, p.agentPartyId),
    )

    /** The policy refuses, or nobody a record could name is asking. */
    @ExceptionHandler(ActRefused::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onRefused(e: ActRefused) = ProxyRefused(e.message ?: "not allowed")

    /** Also a blank key. */
    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException) = ProxyRefused(e.message ?: "invalid request")

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException) = ProxyRefused(e.message ?: "not found")

    /** The agent is at the limit, the principal already has a proxy, the assembly takes none any more, or the key was used for another request. */
    @ExceptionHandler(IllegalStateException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: IllegalStateException) = ProxyRefused(e.message ?: "conflict", (e as? ProxyLimitReached)?.limit)
}
