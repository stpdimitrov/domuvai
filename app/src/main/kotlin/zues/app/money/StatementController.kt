package zues.app.money

import org.springframework.stereotype.Service
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.WhoAsks
import zues.app.policy.Asking
import java.util.UUID

/**
 * A unit's itemised statement (Rule: PM-FEE-018) — what it owes and the derivation of every line. Read by the unit's
 * owner, the manager, the board and the controller, as the sign-in says who is asking; by an occupant, from the first
 * day of their stay only and with no balance; anybody else is a 403 (Rule: PM-SEC-002, ADR-002).
 */
@RestController
@RequestMapping("/api/money/units/{unitId}")
class StatementController(private val statements: UnitStatements, private val who: WhoAsks) {

    @GetMapping("/statement")
    fun statement(@PathVariable unitId: UUID, signedIn: JwtAuthenticationToken?): UnitStatement = statements.read(unitId, who.of(signedIn))
}

/**
 * A unit's statement, read as [who] may read it (Rule: PM-SEC-002, PM-FEE-018): whole, from the first day of an occupant's
 * stay, or refused with [MoneyReadForbidden] — the statement endpoint's own decision. Money's published read for another
 * module that asks as a person (the agent, ADR-016 §2.2): it is decided like every other read, never on the caller's word.
 */
fun interface UnitStatements {
    fun read(unitId: UUID, who: Asking): UnitStatement
}

@Service
class StatementReading(private val statements: StatementService, private val access: MoneyAccess) : UnitStatements {
    // Rule: PM-SEC-002
    override fun read(unitId: UUID, who: Asking): UnitStatement {
        val since = access.unitCharges(unitId, who)
        return if (since == null) statements.forUnit(unitId) else statements.forUnitSince(unitId, since)
    }
}
