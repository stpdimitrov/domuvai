package zues.app.money

import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.WhoAsks
import java.time.LocalDate
import java.util.UUID

/**
 * A unit's arrears, or an entrance's, aged as of a date (Rule: PM-DEBT-001). A unit's are read by its owner, the
 * manager, the board and the controller — not by an occupant, who sees the unit's charges from their stay's first day only; an entrance's — other persons' debts — by the manager, the board and the
 * controller only. The sign-in says who is asking; anybody else is a 403 (Rule: PM-SEC-002, ADR-002).
 */
@RestController
@RequestMapping("/api/money")
class ArrearsController(
    private val arrears: ArrearsService,
    private val byOwner: ArrearsByOwnerService,
    private val access: MoneyAccess,
    private val who: WhoAsks,
) {

    @GetMapping("/units/{unitId}/arrears")
    fun arrears(@PathVariable unitId: UUID, @RequestParam asOf: String, signedIn: JwtAuthenticationToken?): UnitArrears {
        access.unitArrears(unitId, who.of(signedIn))
        return arrears.forUnit(unitId, date(asOf))
    }

    /** The debts a payment valued on the date can settle, the oldest first, for the payer to designate one (Rule: PM-DEBT-008) — read as the unit's arrears are (Rule: PM-SEC-002). */
    @GetMapping("/units/{unitId}/open-debts")
    fun openDebts(@PathVariable unitId: UUID, @RequestParam asOf: String, signedIn: JwtAuthenticationToken?): List<OpenDebt> {
        access.unitArrears(unitId, who.of(signedIn))
        return arrears.openDebts(unitId, date(asOf))
    }

    /**
     * The unit's arrears split at each change of its owners (Rule: PM-DEBT-012): one block per owner period, each with
     * what those owners owe — a charge is theirs by the sale convention (PM-ORG-011), its due day's owner by default. It names
     * the owners, so it is read as the unit's debts by owner are — not by an occupant (Rule: PM-SEC-002); no `on` asks for the legal today (Rule: PM-SYS-004).
     */
    // Rule: PM-DEBT-012, PM-SEC-002
    @GetMapping("/units/{unitId}/arrears-by-owner")
    fun arrearsByOwner(@PathVariable unitId: UUID, @RequestParam(required = false) on: String?, signedIn: JwtAuthenticationToken?): ArrearsByOwner {
        access.unitOwnerDebts(unitId, who.of(signedIn))
        return byOwner.forUnit(unitId, on?.let { runCatching { LocalDate.parse(it) }.getOrElse { _ -> throw IllegalArgumentException("on must be an ISO date (YYYY-MM-DD): $on") } })
    }

    /**
     * Every unit of the entrance that owes on the date, aged, largest first (Rule: PM-DEBT-001) — one read, not one per
     * unit. Money does not know which entrances exist (registry does), so one with no receivable reads as owing nothing.
     */
    @GetMapping("/entrances/{entranceId}/arrears")
    fun entrance(@PathVariable entranceId: UUID, @RequestParam asOf: String, signedIn: JwtAuthenticationToken?): EntranceArrears {
        access.entranceArrears(entranceId, who.of(signedIn))
        return arrears.forEntrance(entranceId, date(asOf))
    }

    private fun date(asOf: String): LocalDate = runCatching { LocalDate.parse(asOf) }
        .getOrElse { throw IllegalArgumentException("asOf must be an ISO date (YYYY-MM-DD): $asOf") }

    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid request"))
}
