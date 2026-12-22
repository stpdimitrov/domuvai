package zues.app.money

import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.HouseRulesReading
import zues.app.identity_org.WhoAsks
import zues.app.registry.Units
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/**
 * What may be posted at the entrance about its arrears (Rule: PM-DEBT-011): the designations of the units that owe,
 * and only when the internal rules in force on [on] permit it — otherwise none. It has no field for a name or an
 * amount, so no notice made from it can carry either. [houseRulesVersion] is the version that decided; none in force
 * permits nothing.
 */
data class ArrearsNotice(
    val entranceId: UUID,
    val on: String,
    val houseRulesVersion: Int?,
    val unitsPermitted: Boolean,
    val units: List<String>,
    val rule: String = "PM-DEBT-011",
)

/**
 * Rule: PM-DEBT-011 — the one place a notice about arrears is made: from the units that owe and their designations,
 * whether the internal rules permit listing them. Not permitted → no unit at all. Pure.
 */
// Rule: PM-DEBT-011
fun arrearsNotice(entranceId: UUID, on: LocalDate, houseRulesVersion: Int?, permitted: Boolean, owing: List<UUID>, designations: Map<UUID, String>): ArrearsNotice {
    val units = if (permitted) owing.map { checkNotNull(designations[it]) { "unit $it owes in entrance $entranceId but the registry does not hold it there" } }.sorted() else emptyList()
    return ArrearsNotice(entranceId, on.toString(), houseRulesVersion, permitted, units)
}

/** The notice for an entrance on a day: its arrears from the ledger, the designations from the registry, the permission from the internal rules. */
@Service
class ArrearsNoticeService(
    private val arrears: ArrearsService,
    private val units: Units,
    private val houseRules: HouseRulesReading,
    private val clock: Clock,
) {
    // Rule: PM-DEBT-011
    fun notice(entranceId: UUID, on: LocalDate?): ArrearsNotice {
        val day = on ?: LocalDate.parse(toSofiaDate(clock.instant()))                                 // Rule: PM-SYS-004
        val rules = houseRules.inForceOn(entranceId, day)
        val permitted = rules?.debtorUnitsMayBePosted == true
        val owing = arrears.forEntrance(entranceId, day).units.map { it.unitId }
        val designations = if (permitted) units.forEntrance(entranceId, day).associate { it.unitId to it.designation } else emptyMap()
        return arrearsNotice(entranceId, day, rules?.number, permitted, owing, designations)
    }
}

/**
 * The notice the manager may post at the entrance about its arrears (Rule: PM-DEBT-011). It is made from other
 * persons' debts, so it is read as the entrance's arrears are: by the manager, the board and the controller
 * (Rule: PM-SEC-002, ADR-002). No `on` asks for the legal today (Rule: PM-SYS-004).
 */
@RestController
@RequestMapping("/api/money/entrances/{entranceId}")
class ArrearsNoticeController(private val notices: ArrearsNoticeService, private val access: MoneyAccess, private val who: WhoAsks) {

    // Rule: PM-DEBT-011, PM-SEC-002
    @GetMapping("/arrears-notice")
    fun notice(@PathVariable entranceId: UUID, @RequestParam(required = false) on: String?, signedIn: JwtAuthenticationToken?): ArrearsNotice {
        access.entranceArrears(entranceId, who.of(signedIn))
        val day = on?.let { runCatching { LocalDate.parse(it) }.getOrNull()?.takeIf { d -> d.year in 1..9999 } ?: throw IllegalArgumentException("on must be an ISO date (YYYY-MM-DD): $on") }
        return notices.notice(entranceId, day)
    }

    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid request"))
}
