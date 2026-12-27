package zues.app.assembly

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Role
import zues.kernel.toSofiaDate
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** What a convenor states when convening. Who convenes is the sign-in's party; the office stated must be theirs today. */
data class ConveneRequest(
    val convenedAs: String,
    val scheduledAt: Instant,
    val place: String,
    val mode: String,
    val urgent: Boolean = false,
    val urgencyReason: String? = null,
    /** GENERAL_ASSEMBLY or ASSOCIATION — required where the entrance has both (PM-GOV-014), implied where it has one. */
    val decidingBody: String? = null,
)

/**
 * Every act on an assembly, asked by somebody (ADR-002): who acts is the party the sign-in is tied to, and whether
 * they may is the policy's to say today, before anything is looked up — a caller the policy allows nothing learns
 * nothing, not even whether the assembly exists.
 *
 * An assembly convened in an office is run — its agenda, its date and place, its posting act — by that office (the
 * owner's decisions of 2026-10-11 and 2026-10-21): by the convenor while they hold the office they convened in, and
 * once they no longer do, by whoever holds that same office today *and* has succeeded the convenor in it, as
 * `identity_org` reads succession (`Succession`, `Mandate.succeeds`). Another office never touches it: it could
 * otherwise void the notice for ever. The accepted cost: if nobody has succeeded the convenor, nobody carries the
 * assembly on, and it is convened anew. An assembly the owners convened on their petition stays with the owner
 * who convened it, while they own. Whoever runs an assembly may also record a written proxy they were handed.
 */
@Service
class AssemblyActs(
    private val acting: Acting,
    private val assemblies: AssemblyRepository,
    private val convening: AssemblyService,
    private val notices: NoticeService,
    private val proxies: ProxyService,
    private val attendance: AttendanceService,
    private val sittings: SittingService,
    private val pending: PendingAgendaAdapter,
    private val template: AgendaTemplate,
) {
    // Rule: PM-GA-002
    // Rule: PM-SEC-001
    // Rule: PM-MNT-003
    // Rule: PM-GOV-007
    @Transactional
    fun convene(who: Asking, entranceId: UUID, request: ConveneRequest): Assembly {
        // an office the policy does not know convenes nothing; one it knows must be this party's today
        val office = Role.entries.firstOrNull { it.name == request.convenedAs && it.name in OFFICES }
            ?: run { acting.actor(who, Action.CONVENE_ASSEMBLY, entranceId); throw IllegalArgumentException("an assembly is convened as MB, BM or CTL (PM-GA-002), not as \"${request.convenedAs}\"") }
        val by = acting.officeHolder(who, entranceId, office)
        val convened = convening.convene(
            entranceId, Convene(by.party, office.name, request.scheduledAt, request.place, request.mode, request.urgent, request.urgencyReason, request.decidingBody), by,
        )
        // the template's items (PM-GOV-007), then what waits for the next assembly (PM-MNT-003); the assembly then reads as it now stands
        val templated = template.apply(convened)
        val carried = pending.carry(entranceId)
        return if (templated || carried) assemblies.findById(convened.id).orElseThrow() else convened
    }

    /** The controller's report item is taken off the agenda only by whoever runs the assembly, saying why. */
    // Rule: PM-GOV-007
    // Rule: PM-GA-002
    @Transactional
    fun removeAgendaItem(who: Asking, entranceId: UUID, assemblyId: UUID, itemId: UUID, reason: String): RemovedAgendaItem {
        val by = running(who, entranceId, assemblyId)
        notOnceTheRegisterIsOpen(assemblyId)
        return template.remove(entranceId, assemblyId, itemId, reason, by)
    }

    // Rule: PM-GA-002
    // Rule: PM-GA-006
    // Rule: PM-GA-017
    // Rule: PM-VOTE-006
    // Rule: PM-VOTE-008
    // Rule: PM-MNT-003
    @Transactional
    fun addAgendaItem(
        who: Asking, entranceId: UUID, assemblyId: UUID, text: String, itemType: String, absenteeEligible: Boolean = false, respondentPartyId: UUID? = null,
        necessaryReason: String? = null,
    ): AgendaItemBound {
        running(who, entranceId, assemblyId)
        notOnceTheRegisterIsOpen(assemblyId)
        pending.carry(entranceId)   // an assembly convened on a petition gets what waits as its agenda is built (PM-MNT-003)
        return convening.addAgendaItem(entranceId, assemblyId, text, itemType, absenteeEligible, respondentPartyId, necessaryReason)
    }

    // Rule: PM-GA-002
    // Rule: PM-GA-004
    @Transactional
    fun reschedule(who: Asking, entranceId: UUID, assemblyId: UUID, scheduledAt: Instant, place: String): Assembly {
        running(who, entranceId, assemblyId)
        notOnceTheRegisterIsOpen(assemblyId)
        return convening.reschedule(entranceId, assemblyId, scheduledAt, place)
    }

    // Rule: PM-GA-007
    @Transactional
    fun recordPosting(
        who: Asking, entranceId: UUID, assemblyId: UUID, postedAt: Instant, coSignatoryPartyId: UUID, photoHash: String, releaseId: UUID? = null,
    ): NoticePosting {
        val (signer, assembly) = runningIt(who, entranceId, assemblyId)
        // Whoever certifies that a notice went up held the office that day too: a successor does not sign for a posting
        // from before their time. TODO(legal): PM-GA-007 — the strictest reading, pending the owner's answer.
        if (assembly.convenedAs in OFFICES &&
            !acting.heldOn(signer.party, entranceId, Role.valueOf(assembly.convenedAs), LocalDate.parse(toSofiaDate(postedAt)))
        ) {
            throw ActRefused("PM-GA-007")
        }
        return notices.recordPosting(entranceId, assemblyId, signer, postedAt, coSignatoryPartyId, photoHash, releaseId)
    }

    /**
     * A proxy (the owner's decision of 2026-10-11): appointed by the principal signed in, for themselves; or recorded
     * by whoever runs the assembly, for the principal a written authorisation names, with that document's SHA-256.
     * Nobody else names a principal. The checks on who the principal and the agent are apply to both ways.
     */
    // Rule: PM-GA-009
    // Rule: PM-SEC-001
    // Rule: PM-SYS-014
    @Transactional
    fun registerProxy(who: Asking, entranceId: UUID, assemblyId: UUID, key: String, request: AppointProxyRequest): Proxy {
        val named = request.principalPartyId
        if (named == null || named == who.party) {
            val principal = acting.actor(who, Action.APPOINT_PROXY, entranceId)
            notAlreadyPresent(assemblyId, principal.party)
            require(request.authorisationHash == null) { "a proxy appointed in person carries no document: the sign-in is the appointment" }
            return proxies.register(entranceId, assemblyId, key, command(principal.party, request), principal, authorisationHash = null)
        }
        // the policy's own line first (PM-SEC-001: the grant is in the matrix), then: is this assembly theirs to run
        acting.actor(who, Action.RECORD_PROXY, entranceId)
        val recorder = try {
            running(who, entranceId, assemblyId)
        } catch (e: ActRefused) {
            throw ActRefused(Action.RECORD_PROXY.governedBy)
        }
        val document = request.authorisationHash
            ?: throw IllegalArgumentException("a proxy recorded for somebody else is a written authorisation: its SHA-256 is required (PM-GA-009)")
        // Nobody records an authorisation that names themself: the one who wants them as proxy signs in and appoints them.
        // TODO(legal): PM-GA-009 — the strictest reading, pending the owner's answer.
        require(request.agentPartyId != recorder.party) { "whoever records a written proxy is not the proxy it names (PM-GA-009)" }
        notAlreadyPresent(assemblyId, named)
        return proxies.register(entranceId, assemblyId, key, command(named, request), recorder, document)
    }

    /** The register is kept by whoever runs the assembly: who is present, and that a remote participant was identified. */
    // Rule: PM-GA-012
    // Rule: PM-SEC-001
    // Rule: PM-SYS-014
    @Transactional
    fun recordAttendance(who: Asking, entranceId: UUID, assemblyId: UUID, key: String, attendeePartyId: UUID, channel: String): Present =
        attendance.record(entranceId, assemblyId, key, keepingTheRegister(who, entranceId, assemblyId), attendeePartyId, channel)

    // Rule: PM-GA-016
    // Rule: PM-SEC-001
    @Transactional
    fun verifyIdentity(who: Asking, entranceId: UUID, assemblyId: UUID, attendanceId: UUID, how: String): Present =
        attendance.verifyIdentity(entranceId, assemblyId, attendanceId, keepingTheRegister(who, entranceId, assemblyId), how)

    /** Quorum is weighed and the sitting opened by whoever runs the assembly, once, at the hour the notice stated or after. */
    // Rule: PM-GA-012
    // Rule: PM-SEC-001
    @Transactional
    fun openSitting(who: Asking, entranceId: UUID, assemblyId: UUID): Sitting {
        acting.actor(who, Action.OPEN_SITTING, entranceId)
        val by = try {
            running(who, entranceId, assemblyId)
        } catch (e: ActRefused) {
            throw ActRefused(Action.OPEN_SITTING.governedBy)
        }
        return sittings.open(entranceId, assemblyId, by)
    }

    /** The policy's [action] first, then: is this assembly theirs to run — refused under [action]'s rule either way. */
    internal fun runBy(who: Asking, entranceId: UUID, assemblyId: UUID, action: Action): Actor {
        acting.actor(who, action, entranceId)
        return try {
            running(who, entranceId, assemblyId)
        } catch (e: ActRefused) {
            throw ActRefused(action.governedBy)
        }
    }

    /** The policy's own line first, then: is this assembly theirs to run — refused under the register's rule either way. */
    private fun keepingTheRegister(who: Asking, entranceId: UUID, assemblyId: UUID): Actor {
        acting.actor(who, Action.KEEP_REGISTER, entranceId)
        return try {
            running(who, entranceId, assemblyId)
        } catch (e: ActRefused) {
            throw ActRefused(Action.KEEP_REGISTER.governedBy)
        }
    }

    /**
     * Once somebody is on the register the sitting has begun: its date, place and agenda are what the notice stated,
     * and the people entered are present at that meeting and no other.
     */
    private fun notOnceTheRegisterIsOpen(assemblyId: UUID) =
        check(!attendance.begun(assemblyId) && !sittings.weighed(assemblyId)) {
            "people are already on the register of this assembly, or its quorum is weighed: its date, place and agenda no longer change"
        }

    /** Nobody is present twice: a person on the register does not then hand their presence to another (Rule: PM-ORG-005). */
    // Rule: PM-ORG-005
    private fun notAlreadyPresent(assemblyId: UUID, principal: UUID) =
        check(!attendance.isPresent(assemblyId, principal)) { "this person is on the register of the assembly: they are present, and give no proxy (PM-ORG-005)" }

    private fun command(principal: UUID, request: AppointProxyRequest) =
        RegisterProxy(principal, request.agentPartyId, request.agentKind, request.scope, request.items, request.form, request.barRegistration)

    /**
     * Who is running this assembly, or [ActRefused]. The policy is asked first, about the entrance in the path; only
     * somebody it allows something reaches the assembly, and then it must be theirs to run: they are the convenor, or
     * they hold today the office it was convened in and have succeeded the convenor in it.
     */
    // Rule: PM-GA-002
    // Rule: PM-GOV-004
    private fun running(who: Asking, entranceId: UUID, assemblyId: UUID): Actor = runningIt(who, entranceId, assemblyId).first

    /** Whoever may record the assembly's posting act — the one running it — for an act that goes with that posting (PM-GA-008). */
    // Rule: PM-GA-002
    internal fun runner(who: Asking, entranceId: UUID, assemblyId: UUID): Actor = running(who, entranceId, assemblyId)

    /**
     * Who may release an agent-drafted notice (ADR-016 §2.4 step 4): the one running the assembly in the office it was
     * convened in, and that office — derived today, never stated. An assembly the owners convened has no office to
     * name: its notice is not released from a draft (the strictest reading of PM-AI-002's "holding the corresponding role").
     */
    // Rule: PM-AI-002
    // Rule: PM-GA-002
    internal fun releaser(who: Asking, entranceId: UUID, assemblyId: UUID): Pair<Actor, Role> {
        val (actor, assembly) = runningIt(who, entranceId, assemblyId)
        if (assembly.convenedAs !in OFFICES) throw ActRefused("PM-AI-002")
        return actor to Role.valueOf(assembly.convenedAs)
    }

    private fun runningIt(who: Asking, entranceId: UUID, assemblyId: UUID): Pair<Actor, Assembly> {
        val allowed = acting.allowedAny(who, entranceId, Action.CONVENE_ASSEMBLY, Action.CONVENE_ON_PETITION)
        val assembly = assemblies.findById(assemblyId).filter { it.entranceId == entranceId }
            .orElseThrow { NoSuchElementException("no assembly $assemblyId in entrance $entranceId") }
        val rule = if (assembly.convenedAs == OWNERS) Action.CONVENE_ON_PETITION.governedBy else Action.CONVENE_ASSEMBLY.governedBy
        val convenor = allowed.actor.party == assembly.convenedBy
        when (assembly.convenedAs) {
            OWNERS -> if (!convenor || Action.CONVENE_ON_PETITION !in allowed.actions) throw ActRefused(rule)
            in OFFICES -> {
                val office = Role.valueOf(assembly.convenedAs)
                acting.officeHolder(who, entranceId, office)                                           // the office it was convened in, theirs today
                // a successor carries it on, and only one: while the convenor holds the office nobody has succeeded them
                if (!convenor && !acting.hasSucceeded(allowed.actor.party, assembly.convenedBy, entranceId, office)) throw ActRefused(rule)
            }
            else -> throw ActRefused(rule)                                                             // a capacity this code does not know runs nothing
        }
        // An assembly from before a convening named its sign-in has nobody accountable behind it: it is not carried on.
        check(assembly.convenedLoginIssuer != null && assembly.convenedLoginSubject != null) {
            "this assembly was convened before a convening recorded who signed in; convene it anew"
        }
        return allowed.actor to assembly
    }

    private companion object {
        val OFFICES = ConvenorOffice.entries.map { it.name }.toSet()
    }
}
