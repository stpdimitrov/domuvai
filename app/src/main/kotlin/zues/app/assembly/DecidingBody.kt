package zues.app.assembly

import org.springframework.stereotype.Component
import zues.app.registry.RegistryService
import java.util.UUID

/**
 * The body that decides: the general assembly of the owners, or the owners' association. Where an entrance has both, they
 * are two tracks with two sets of protocols (Rule: PM-GOV-014) — an assembly and a paper decision each carry one, and
 * a protocol, being one assembly's or one paper decision's, never carries two.
 */
enum class DecidingBody { GENERAL_ASSEMBLY, ASSOCIATION }

/** The management form of an entrance with both an association and a general assembly (PM-GOV-001). */
internal const val BOTH_BODIES = "GA+ASSOCIATION"

/** The entrance's management form (PM-GOV-001), as the registry publishes it; none for no such entrance. */
fun interface ManagementForms {
    fun of(entranceId: UUID): String?
}

/** Read through the registry's published list of entrances — never its tables (ADR-003). */
@Component
class RegistryManagementForms(private val registry: RegistryService) : ManagementForms {
    override fun of(entranceId: UUID): String? = registry.listEntrances().firstOrNull { it.id == entranceId }?.managementForm
}

/** A deciding body the entrance's management form does not have: understood, and not this entrance's (→ 409). */
class BodyNotOfThisEntrance(message: String) : IllegalStateException(message)

/**
 * The body that decides in an entrance of management [form], given the one [asked] for. With both an association and a
 * general assembly (`GA+ASSOCIATION`) it is chosen, never assumed: none asked is a 400. With one of them it is that one,
 * and the other is refused as not this entrance's. A closed complex is read the strictest way: its owners decide in
 * general assembly and no association is assumed (no rule gives a closed complex an association track).
 */
// Rule: PM-GOV-014
fun decidingBody(form: String, asked: String?): DecidingBody {
    val named = asked?.let { a ->
        DecidingBody.entries.firstOrNull { it.name == a }
            ?: throw IllegalArgumentException("the deciding body is GENERAL_ASSEMBLY or ASSOCIATION (PM-GOV-014), not \"$a\"")
    }
    val only = when (form) {
        BOTH_BODIES -> return named
            ?: throw IllegalArgumentException("this entrance has both an association and a general assembly: say which decides, GENERAL_ASSEMBLY or ASSOCIATION (PM-GOV-014)")
        "GA", "CLOSED_COMPLEX" -> DecidingBody.GENERAL_ASSEMBLY
        "ASSOCIATION" -> DecidingBody.ASSOCIATION
        else -> throw IllegalStateException("unknown management form \"$form\" (PM-GOV-001)")
    }
    if (named != null && named != only) throw BodyNotOfThisEntrance("an entrance managed as $form decides as $only, not as $named (PM-GOV-014)")
    return only
}
