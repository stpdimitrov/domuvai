package zues.app.compliance

import org.springframework.data.annotation.Id
import org.springframework.data.annotation.ReadOnlyProperty
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Component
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
import zues.app.registry.FilingContacts
import zues.app.registry.FilingParticulars
import zues.app.registry.RegistryService
import zues.kernel.toSofiaDate
import zues.law.CostStream
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/** The five things a municipal filing carries (Rule: PM-REG-003), in the rule's order. */
enum class PacketElement { BUILDING_IDENTIFIER, FORM_OF_MANAGEMENT, BODY_MEMBERS_AND_CONTACTS, REPAIR_FUND_CONTRIBUTION, CERTIFIED_PROTOCOL }

/**
 * One element of the packet: present, or missing with the reason — never defaulted, never blanked. [notCheckable] names
 * what of the element this system cannot judge, present or not — the certification of the protocol's copy.
 */
data class PacketItem(val element: PacketElement, val present: Boolean, val missing: String?, val notCheckable: String? = null)

/**
 * The condominium as the registry publishes it for a filing ([FilingParticulars]): its id, the entrance's label, the
 * building's [address] and the identifiers it carries — the cadastral identifier, the unified construction register's
 * code — each null where none is stored, never defaulted.
 */
data class CondominiumIdentifier(
    val condominiumId: UUID,
    val entranceLabel: String,
    val address: String?,
    val cadastralId: String? = null,
    val eisCode: String? = null,
)

/** The form of management: the entrance's form as registered (GA, ASSOCIATION, …) and its executive's form on the legal date. */
data class FormOfManagement(val managementForm: String, val executive: ExecutiveForm?)

/**
 * A member of the management body on the legal date; [name], [phone] and [email] null where they were not served, and
 * [protocolRef] the protocol that elected the member, as the mandate was recorded with it — null where it carries none.
 */
data class BodyMember(
    val mandateId: UUID,
    val role: Role,
    val chair: Boolean,
    val partyId: UUID?,
    val name: String?,
    val phone: String?,
    val email: String?,
    val protocolRef: String? = null,
)

/**
 * Where the packet's protocol came from: a stored [DOCUMENT] the reader named (it overrides the mandates), the
 * [MANDATES]' own electing protocol (named only: the element stays missing until its certified copy is attached),
 * or [NONE] — no document named and a mandate that names no protocol.
 */
enum class ProtocolSource { DOCUMENT, MANDATES, NONE }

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
    val protocolSource: ProtocolSource,
    val protocolRefs: List<String>,
    val items: List<PacketItem>,
    val complete: Boolean,
)

/**
 * Assembles the packet from what each module answered (Rule: PM-REG-003). Pure: every element is judged here, and a
 * missing one is named with its reason. A member counts only with a party, a name and a contact; the repair-fund
 * contribution only as an adopted REPAIR_FUND line (an adopted 0 is an amount); the protocol, where the reader
 * [documentNamed] one, only as a document of kind PROTOCOL stored for the entrance — and otherwise only where every
 * member's mandate names the protocol that elected it. Whether the copy is certified is never judged: it is named not
 * checkable.
 */
// Rule: PM-REG-003
fun filingPacket(
    task: StatutoryTask,
    condominium: CondominiumIdentifier?,
    form: FormOfManagement?,
    members: List<BodyMember>,
    repairFund: List<AdoptedLine>?,
    protocol: StoredDocument?,
    documentNamed: Boolean = protocol != null,
): FilingPacket {
    val on = LocalDate.parse(task.subject)
    val fund = repairFund?.filter { it.stream == CostStream.REPAIR_FUND.name }.orEmpty()
    val unnamed = members.filter { it.partyId == null || it.name.isNullOrBlank() }
    val noContact = members.filter { it.phone.isNullOrBlank() && it.email.isNullOrBlank() }
    val refs = members.mapNotNull { it.protocolRef?.takeIf(String::isNotBlank) }.distinct()
    val unreferenced = members.count { it.protocolRef.isNullOrBlank() }
    val source = when {
        documentNamed -> ProtocolSource.DOCUMENT
        members.isNotEmpty() && unreferenced == 0 -> ProtocolSource.MANDATES
        else -> ProtocolSource.NONE
    }
    val items = listOf(
        PacketItem(
            PacketElement.BUILDING_IDENTIFIER, condominium?.address?.isNotBlank() == true,
            when {
                condominium == null -> "the registry holds no entrance ${task.entranceId}"
                condominium.address.isNullOrBlank() -> "the registry stores no address for the condominium"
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
                noContact.isNotEmpty() -> "${noContact.size} member(s) with no phone or e-mail served: none is stored, or the reader may not read them"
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
        when (source) {
            ProtocolSource.DOCUMENT -> PacketItem(
                PacketElement.CERTIFIED_PROTOCOL, protocol?.kind == DocumentKind.PROTOCOL && protocol.entranceId == task.entranceId,
                when {
                    protocol == null -> "the document named is not stored for the entrance"
                    protocol.entranceId != task.entranceId -> "the document ${protocol.id} is not the entrance's"
                    protocol.kind != DocumentKind.PROTOCOL -> "the document ${protocol.id} is a ${protocol.kind}, not a protocol"
                    else -> null
                },
                CERTIFICATION,
            )
            ProtocolSource.MANDATES -> PacketItem(PacketElement.CERTIFIED_PROTOCOL, false, "the mandates name the protocol, but its copy is not attached", "$CERTIFICATION; the mandates name the protocol, its copy is not attached")
            ProtocolSource.NONE -> PacketItem(
                PacketElement.CERTIFIED_PROTOCOL, false,
                if (members.isEmpty()) "no document is named and no mandate in force on $on names its electing protocol"
                else "no document is named and $unreferenced mandate(s) in force on $on name no electing protocol",
                CERTIFICATION,
            )
        },
    )
    return FilingPacket(
        task.id, task.entranceId, task.ruleId, on, condominium, form, members, fund,
        protocol?.takeIf { source == ProtocolSource.DOCUMENT && items.last().present }?.id, source, refs, items, items.all { it.present },
    )
}

private const val CERTIFICATION = "whether the copy is certified is not checkable: the system keeps no record of a certification"

/** The reader may not read the entrance's compliance tasks → 403 naming the rule. */
class FilingPacketForbidden(val ruleId: String) : RuntimeException("a filing packet is read by the entrance's manager, board and controller")

/** One serving of a member's contacts in a filing packet (Rule: PM-SEC-004): whose, to whom, allowed by which rule. Insert-only. */
@Table("filing_contact_read")
data class FilingContactReadRow(
    @Id val id: UUID,
    val entranceId: UUID,
    val taskId: UUID,
    val partyId: UUID,
    val actor: UUID?,
    val loginIssuer: String?,
    val loginSubject: String?,
    val ruleId: String,
    @ReadOnlyProperty val at: Instant? = null,
)

/**
 * The contacts of the management body's members for one filing (Rule: PM-REG-003), read through the registry's
 * [FilingParticulars] — personal data, so each party's serving is entered before it is served (Rule: PM-SEC-004), under
 * the rule that allowed the packet's read. A party the registry does not know in the entrance is absent.
 */
@Component
class FilingContactReads(private val particulars: FilingParticulars, private val aggregates: JdbcAggregateTemplate) {
    // Rule: PM-SEC-004
    fun of(entranceId: UUID, taskId: UUID, parties: Set<UUID>, who: Asking, ruleId: String): Map<UUID, FilingContacts> =
        parties.associateWith { party ->
            aggregates.insert(FilingContactReadRow(UUID.randomUUID(), entranceId, taskId, party, who.party, who.login?.issuer, who.login?.subject, ruleId))
            particulars.contacts(entranceId, party)
        }.filterValues { it != null }.mapValues { it.value!! }
}

/**
 * The filing packet of one open municipal filing task (Rule: PM-REG-003), read from each module's published answer as
 * of the election day: the registry's entrance and its building ([FilingParticulars]), identity-org's governance and
 * mandates with their electing protocol (names through [PartyNames], entered in the book's access log; contacts through
 * [FilingContactReads], entered in this module's log — only to a reader the names are served to), money's tariff in
 * force that month, evidence's stored protocol where the reader names one, which overrides the mandates'. Read by
 * those who read the entrance's compliance reporting (READ_DEVIATIONS) — no access rule of its own.
 */
@Service
class FilingPackets(
    private val tasks: StatutoryTaskRepository,
    private val met: StatutoryTaskMetRepository,
    private val registry: RegistryService,
    private val particulars: FilingParticulars,
    private val contacts: FilingContactReads,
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
        val parties = mandates.mapNotNull { it.partyId }.toSet()
        val named = names.named(entranceId, who, parties, PURPOSE)
        // Contacts go only where names do: a reader the book withholds names from is served no contacts, and nothing is entered.
        val reached = if (named == null) emptyMap() else contacts.of(entranceId, taskId, parties, who, decision.ruleId)
        val particularsOf = entrance?.let { particulars.condominium(entranceId) }
        return filingPacket(
            task,
            entrance?.let { CondominiumIdentifier(it.condominiumId, it.label, particularsOf?.address, particularsOf?.cadastralId, particularsOf?.eisCode) },
            entrance?.let { FormOfManagement(it.managementForm, governance.of(entranceId, on).executive) },
            mandates.map {
                val contact = it.partyId?.let(reached::get)
                BodyMember(it.mandateId, it.role, it.chair, it.partyId, it.partyId?.let { p -> named?.get(p) }, contact?.phone, contact?.email, it.protocolRef)
            },
            tariffs.list(entranceId, YearMonth.from(on).toString()).firstOrNull()?.lines,
            protocolDocumentId?.let { documents.find(entranceId, it) },
            documentNamed = protocolDocumentId != null,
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
