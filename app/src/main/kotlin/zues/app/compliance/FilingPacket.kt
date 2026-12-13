package zues.app.compliance

import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.evidence.DocumentKind
import zues.app.evidence.Documents
import zues.app.evidence.StoredDocument
import zues.app.identity_org.ExecutiveForm
import zues.app.identity_org.Governance
import zues.app.identity_org.MandateStanding
import zues.app.identity_org.PartyNames
import zues.app.identity_org.WhoAsks
import zues.app.money.AdoptedLine
import zues.app.money.TariffVersions
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.app.policy.Role
import zues.app.registry.RegistryService
import zues.kernel.toSofiaDate
import zues.law.CostStream
import java.time.Clock
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/** The five things a municipal filing carries (Rule: PM-REG-003), in the rule's order. */
enum class PacketElement { BUILDING_IDENTIFIER, FORM_OF_MANAGEMENT, BODY_MEMBERS_AND_CONTACTS, REPAIR_FUND_CONTRIBUTION, CERTIFIED_PROTOCOL }

/** One element of the packet: present, or missing with the reason — never defaulted, never blanked. */
data class PacketItem(val element: PacketElement, val present: Boolean, val missing: String?)

/** The condominium as the registry publishes it: its id and the entrance's label; [address] null while no read of it is published. */
data class CondominiumIdentifier(val condominiumId: UUID, val entranceLabel: String, val address: String?)

/** The form of management: the entrance's form as registered (GA, ASSOCIATION, …) and its executive's form on the legal date. */
data class FormOfManagement(val managementForm: String, val executive: ExecutiveForm?)

/** A member of the management body on the legal date; [name] and [contact] null where they were not served. */
data class BodyMember(val mandateId: UUID, val role: Role, val chair: Boolean, val partyId: UUID?, val name: String?, val contact: String?)

/**
 * The municipal filing packet of one filing task (Rule: PM-REG-003), as of its legal date — the election day the task
 * names. [complete] only when every one of the five [items] is present.
 */
data class FilingPacket(
    val taskId: UUID,
    val entranceId: UUID,
    val ruleId: String,
    val legalDate: LocalDate,
    val condominium: CondominiumIdentifier?,
    val form: FormOfManagement?,
    val members: List<BodyMember>,
    val repairFund: List<AdoptedLine>,
    val protocolDocumentId: UUID?,
    val items: List<PacketItem>,
    val complete: Boolean,
)

/**
 * Assembles the packet from what each module answered (Rule: PM-REG-003). Pure: every element is judged here, and a
 * missing one is named with its reason. A member counts only with a party, a name and a contact; the repair-fund
 * contribution only as an adopted REPAIR_FUND line (an adopted 0 is an amount); the protocol only as a document of
 * kind PROTOCOL stored for the entrance.
 */
// Rule: PM-REG-003
fun filingPacket(
    task: StatutoryTask,
    condominium: CondominiumIdentifier?,
    form: FormOfManagement?,
    members: List<BodyMember>,
    repairFund: List<AdoptedLine>?,
    protocol: StoredDocument?,
): FilingPacket {
    val on = LocalDate.parse(task.subject)
    val fund = repairFund?.filter { it.stream == CostStream.REPAIR_FUND.name }.orEmpty()
    val unnamed = members.filter { it.partyId == null || it.name.isNullOrBlank() }
    val noContact = members.filter { it.contact.isNullOrBlank() }
    val items = listOf(
        PacketItem(
            PacketElement.BUILDING_IDENTIFIER, condominium?.address?.isNotBlank() == true,
            when {
                condominium == null -> "the registry holds no entrance ${task.entranceId}"
                condominium.address.isNullOrBlank() -> "the condominium's address is not served: the registry publishes no read of it"
                else -> null
            },
        ),
        PacketItem(
            PacketElement.FORM_OF_MANAGEMENT, form?.executive != null,
            when {
                form == null -> "the registry holds no form of management for the entrance"
                form.executive == null -> "no manager or management board in force on $on"
                else -> null
            },
        ),
        PacketItem(
            PacketElement.BODY_MEMBERS_AND_CONTACTS, members.isNotEmpty() && unnamed.isEmpty() && noContact.isEmpty(),
            when {
                members.isEmpty() -> "no member of the management body in force on $on"
                unnamed.isNotEmpty() -> "${unnamed.size} member(s) not named: a seat with no party, or names withheld"
                noContact.isNotEmpty() -> "${noContact.size} member(s) with no contact: no published read serves a party's contacts"
                else -> null
            },
        ),
        PacketItem(
            PacketElement.REPAIR_FUND_CONTRIBUTION, fund.isNotEmpty(),
            when {
                repairFund == null -> "no tariff version in force in ${YearMonth.from(on)}"
                fund.isEmpty() -> "the tariff in force in ${YearMonth.from(on)} adopts no repair-fund contribution"
                else -> null
            },
        ),
        PacketItem(
            PacketElement.CERTIFIED_PROTOCOL, protocol?.kind == DocumentKind.PROTOCOL && protocol.entranceId == task.entranceId,
            when {
                protocol == null -> "no certified copy of the protocol is named, or none is stored for the entrance"
                protocol.entranceId != task.entranceId -> "the document ${protocol.id} is not the entrance's"
                protocol.kind != DocumentKind.PROTOCOL -> "the document ${protocol.id} is a ${protocol.kind}, not a protocol"
                else -> null
            },
        ),
    )
    return FilingPacket(
        task.id, task.entranceId, task.ruleId, on, condominium, form, members, fund,
        protocol?.takeIf { items.last().present }?.id, items, items.all { it.present },
    )
}

/** The reader may not read the entrance's compliance tasks → 403 naming the rule. */
class FilingPacketForbidden(val ruleId: String) : RuntimeException("a filing packet is read by the entrance's manager, board and controller")

/**
 * The filing packet of one open municipal filing task (Rule: PM-REG-003), read from each module's published answer as
 * of the election day: the registry's entrance, identity-org's governance and mandates (names through [PartyNames],
 * entered in the book's access log), money's tariff in force that month, evidence's stored protocol. Read by those who
 * read the entrance's compliance reporting (READ_DEVIATIONS) — no access rule of its own.
 */
@Service
class FilingPackets(
    private val tasks: StatutoryTaskRepository,
    private val met: StatutoryTaskMetRepository,
    private val registry: RegistryService,
    private val governance: Governance,
    private val standing: MandateStanding,
    private val names: PartyNames,
    private val tariffs: TariffVersions,
    private val documents: Documents,
    private val policy: Policy,
    private val clock: Clock,
) {
    // Rule: PM-REG-003
    fun of(entranceId: UUID, taskId: UUID, protocolDocumentId: UUID?, who: Asking): FilingPacket {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))                   // the legal today (PM-SYS-004)
        val decision = policy.decide(who, Action.READ_DEVIATIONS, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed) throw FilingPacketForbidden(decision.ruleId)
        val task = tasks.findById(taskId)?.takeIf { it.entranceId == entranceId && it.ruleId in FILINGS }
            ?: throw NoSuchElementException("no municipal filing task $taskId in this entrance (PM-REG-001, PM-REG-002)")
        if (met.findAllById(listOf(taskId)).isNotEmpty()) throw NoSuchElementException("the filing $taskId is already FILED (PM-REG-008)")
        val on = LocalDate.parse(task.subject)
        val entrance = registry.listEntrances().firstOrNull { it.id == entranceId }
        val mandates = standing.of(entranceId, on).filter { it.role in EXECUTIVE }
        val named = names.named(entranceId, who, mandates.mapNotNull { it.partyId }.toSet(), PURPOSE).orEmpty()
        return filingPacket(
            task,
            entrance?.let { CondominiumIdentifier(it.condominiumId, it.label, null) },
            entrance?.let { FormOfManagement(it.managementForm, governance.of(entranceId, on).executive) },
            mandates.map { BodyMember(it.mandateId, it.role, it.chair, it.partyId, it.partyId?.let(named::get), null) },
            tariffs.list(entranceId, YearMonth.from(on).toString()).firstOrNull()?.lines,
            protocolDocumentId?.let { documents.find(entranceId, it) },
        )
    }

    private companion object {
        val FILINGS = setOf(ComplianceSweep.REG_FILING, ComplianceSweep.REG_CHANGE)
        val EXECUTIVE = setOf(Role.BM, Role.MB)
        const val PURPOSE = "municipal filing packet (чл. 46б ЗУЕС)"
    }
}

@RestController
class FilingPacketController(private val packets: FilingPackets, private val who: WhoAsks) {
    /** The packet of one open municipal filing task, every element present or named missing (PM-REG-003); 403 to anyone but the manager, board and controller. */
    // Rule: PM-REG-003
    @GetMapping("/api/compliance/entrances/{entranceId}/filings/{taskId}/packet")
    fun packet(
        @PathVariable entranceId: UUID,
        @PathVariable taskId: UUID,
        @RequestParam(required = false) protocolDocumentId: UUID?,
        signedIn: JwtAuthenticationToken?,
    ): FilingPacket = packets.of(entranceId, taskId, protocolDocumentId, who.of(signedIn))

    @ExceptionHandler(FilingPacketForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: FilingPacketForbidden): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId)

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to e.message.orEmpty())
}
