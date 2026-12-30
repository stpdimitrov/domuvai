package zues.app.money

import org.springframework.dao.DuplicateKeyException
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
import java.util.UUID

/** The decision a packet is issued under (Rule: PM-DEBT-003). */
/** [debtorPartyId], where given, limits the packet to the claim against that debtor (Rule: PM-DEBT-012). */
data class EnforcementPacketRequest(val decisionId: String, val debtorPartyId: UUID? = null)

/**
 * чл. 410 ал. 1 т. 1 ГПК application packets for a unit (Rule: PM-DEBT-003, PM-DEBT-004): issued by the manager or the
 * board — never a firm's staff, though they may keep the accounts (PM-PMC-017) — in one call; read by them and the controller, as the entrance's arrears are. Refused
 * 409 where the announcement act is missing. Every issue and every read is logged (PM-SEC-004).
 */
@RestController
@RequestMapping("/api/money/entrances/{entranceId}/units/{unitId}/enforcement-packets")
class EnforcementPacketController(
    private val packets: EnforcementPacketService,
    private val access: MoneyAccess,
    private val who: WhoAsks,
) {
    // Rule: PM-DEBT-003
    // Rule: PM-DEBT-004
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun issue(
        @PathVariable entranceId: UUID,
        @PathVariable unitId: UUID,
        @RequestHeader("Idempotency-Key") idempotencyKey: String,
        @RequestBody request: EnforcementPacketRequest,
        signedIn: JwtAuthenticationToken?,
    ): EnforcementPacketView {
        val asking = who.of(signedIn)
        val rule = access.claimant(entranceId, asking)
        return packets.issue(entranceId, unitId, request.decisionId, idempotencyKey, asking, rule, request.debtorPartyId)
    }

    // Rule: PM-DEBT-003
    @GetMapping
    fun list(@PathVariable entranceId: UUID, @PathVariable unitId: UUID, signedIn: JwtAuthenticationToken?): List<EnforcementPacketView> {
        val asking = who.of(signedIn)
        return packets.list(entranceId, unitId, asking, access.arrearsReader(entranceId, asking))
    }

    // Rule: PM-DEBT-004
    @GetMapping("/{packetId}")
    fun read(
        @PathVariable entranceId: UUID,
        @PathVariable unitId: UUID,
        @PathVariable packetId: UUID,
        signedIn: JwtAuthenticationToken?,
    ): EnforcementPacketView {
        val asking = who.of(signedIn)
        return packets.read(entranceId, unitId, packetId, asking, access.arrearsReader(entranceId, asking))
    }

    /** A blank Idempotency-Key → 400. */
    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid request"))

    /** A unit not in the entrance, or a packet not issued for it → 404. */
    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    /** No announcement act, no passed decision, no debtor, nothing claimed, or a key used for another unit → 409. */
    @ExceptionHandler(PacketRefused::class, IdempotencyKeyReused::class, DuplicateKeyException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: RuntimeException): Map<String, String> =
        mapOf("error" to (if (e is DuplicateKeyException) "Idempotency-Key was already used for another packet" else e.message ?: "conflict"))
}
