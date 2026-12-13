package zues.app.identity_org

import org.springframework.stereotype.Service
import java.time.LocalDate
import java.util.UUID

/** What a body of the entrance does (Rule: PM-GOV-002): the assembly deliberates, the executive carries out. */
enum class BodyFunction { DELIBERATIVE, EXECUTIVE }

/**
 * The bodies an entrance has (Rule: PM-GOV-002, чл. 10 ЗУЕС) — these two and no third: the general assembly, which
 * deliberates, and the executive, which is the management board or the sole manager. There is no other body type to
 * create: a mandate is recorded only under an office of the executive (or the controller's or the cashier's, which are
 * offices, not bodies), and anything else is refused before it is stored.
 */
// Rule: PM-GOV-002
enum class GoverningBody(val function: BodyFunction) {
    GENERAL_ASSEMBLY(BodyFunction.DELIBERATIVE),
    EXECUTIVE(BodyFunction.EXECUTIVE),
}

/**
 * The form the executive takes (Rule: PM-GOV-002): a management board, or a sole manager. A firm the powers were
 * delegated to (`PMC`, PM-GOV-010) acts as that manager — it is the executive's form, not a third body.
 */
// Rule: PM-GOV-002
enum class ExecutiveForm {
    BOARD,
    MANAGER,
    ;

    companion object {
        private val OF_OFFICE = mapOf("MB" to BOARD, "BM" to MANAGER, "PMC" to MANAGER)

        /** The executive form a mandate's office is — none for the controller's and the cashier's, which are no body. */
        // Rule: PM-GOV-002
        fun of(office: String): ExecutiveForm? = OF_OFFICE[office]
    }
}

/**
 * An entrance's governance on a date (Rule: PM-GOV-002): its [bodies], exactly the two, and the [executive]'s form that
 * day — the board's or the manager's, never both; null while no executive mandate is in force.
 */
data class EntranceGovernance(val entranceId: UUID, val on: LocalDate, val executive: ExecutiveForm?) {
    val bodies: List<GoverningBody> get() = GoverningBody.entries
}

/**
 * The entrance's two bodies as the mandates on record give them, for other modules to ask (Rule: PM-GOV-002). Which
 * mandates count on a date is [Mandate]'s to say; that a board and a manager do not stand side by side is the
 * recording side's ([MandateAdministration]) — this only reads.
 */
@Service
class Governance(private val mandates: MandateStore) {

    // Rule: PM-GOV-002
    fun of(entranceId: UUID, on: LocalDate): EntranceGovernance {
        val all = mandates.ofEntrance(entranceId)
        val forms = all.filter { it.inForceOn(on, all) }.mapNotNull { ExecutiveForm.of(it.body) }.toSet()
        check(forms.size <= 1) { "entrance $entranceId has a board and a manager in force on $on — the executive is one or the other (PM-GOV-002)" }
        return EntranceGovernance(entranceId, on, forms.singleOrNull())
    }
}
