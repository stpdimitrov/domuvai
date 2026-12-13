package zues.app.assembly

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.conversion.DbActionExecutionException
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.policy.Asking
import zues.app.policy.Login
import zues.app.registry.BookHouseholds
import zues.app.registry.Holdings
import zues.app.registry.HouseholdAnswer
import zues.app.registry.TitleRole
import zues.kernel.IdempotencyKey
import zues.kernel.KeyDecision
import zues.kernel.toSofiaDate
import zues.law.constantOn
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * An authorisation to represent someone at one assembly (Rule: PM-GA-009): who is represented, by whom,
 * what kind of representative that is, for which part of the agenda, and in what form it was given.
 */
@Table("proxy")
data class Proxy(
    @Id val id: UUID,
    val entranceId: UUID,
    val assemblyId: UUID,
    val principalPartyId: UUID,
    val agentPartyId: UUID,
    val agentKind: String,           // AgentKind
    val scope: String,               // ProxyScope
    val scopeItems: String?,         // the agenda ordinals, "2,3", when the scope is LISTED_ITEMS
    val form: String,                // AuthorisationForm
    val registeredAt: Instant,
    /**
     * The sign-in that registered it, as tied at that moment to whoever registered it — [recordedBy]: the principal, or
     * whoever ran the assembly (PM-SEC-001). Null only on a row from
     * before appointing asked who was signed in: such a proxy was never authenticated, and is not to be counted.
     */
    val loginIssuer: String?,
    val loginSubject: String?,
    /** Who registered it: the principal, or whoever ran the assembly and was handed a written authorisation. */
    val recordedBy: UUID?,
    /** The SHA-256 of that written authorisation; none when the principal appointed in person. */
    val authorisationHash: String?,
    /** The keyed request that registered it (Rule: PM-SYS-014); none on a proxy registered before proxies took a key. */
    val requestKeyId: UUID? = null,
    /** The lawyer's bar registration as stated on a [AuthorisationForm.LAWYER_AUTHORISATION], and only on one (Rule: PM-GA-011). */
    val barRegistration: String? = null,
)

/** Who may be a proxy: an adult household member, another owner, or a third party. Rule: PM-GA-009 */
enum class AgentKind { HOUSEHOLD_MEMBER, OWNER, THIRD_PARTY }

enum class ProxyScope { WHOLE_AGENDA, LISTED_ITEMS }

/**
 * The form the authorisation was given in. Rule: PM-GA-011 — a lawyer's authorisation needs no notarisation, and carries
 * the lawyer's bar registration as stated; no form is required to be notarised (no rule says one is).
 */
enum class AuthorisationForm { WRITTEN, NOTARISED, LAWYER_AUTHORISATION }

interface ProxyRepository : ListCrudRepository<Proxy, UUID> {
    fun findByAssemblyId(assemblyId: UUID): List<Proxy>
    fun findByRequestKeyId(requestKeyId: UUID): List<Proxy>
}

/**
 * A proxy to register, as the service takes it. The principal is the sign-in's party — or, when whoever runs the
 * assembly records a written authorisation, the principal that document names: put here by [AssemblyActs], which
 * decides who may name one.
 */
data class RegisterProxy(
    val principalPartyId: UUID,
    val agentPartyId: UUID,
    val agentKind: String,
    val scope: String,
    val items: List<Int> = emptyList(),
    val form: String,
    /** The lawyer's bar registration, stated with a [AuthorisationForm.LAWYER_AUTHORISATION] and with no other form (PM-GA-011). */
    val barRegistration: String? = null,
)

/** The agent already represents as many as one person may: the refusal carries the limit in force. */
class ProxyLimitReached(val limit: Int, val source: String) : IllegalStateException(
    "one person represents at most $limit principals at an assembly ($source) — PM-GA-010",
)

@Service
class ProxyService(
    private val aggregates: JdbcAggregateTemplate,
    private val assemblies: AssemblyRepository,
    private val agenda: AgendaItemRepository,
    private val proxies: ProxyRepository,
    private val holdings: Holdings,
    private val households: BookHouseholds,
    private val keys: VoteRequestKeys,
    private val clock: Clock,
) {
    // Rule: PM-GA-009
    // Rule: PM-GA-010
    // Rule: PM-GA-011
    // Rule: PM-SYS-014
    /**
     * Registers [request] under [key] (PM-SYS-014): the same request under the same key — a queue replayed — registers
     * nothing and is answered with the proxy the first one made, even once the assembly takes no more proxies or its
     * agent is at the limit; the same key for another request or operation is an [IdempotencyKeyReused].
     */
    @Transactional
    fun register(entranceId: UUID, assemblyId: UUID, key: String, request: RegisterProxy, by: Actor, authorisationHash: String?): Proxy {
        val idempotencyKey = IdempotencyKey(key)
        // appointed in person, or recorded from a document: never a principal named with nothing behind the naming
        if (by.party == request.principalPartyId) {
            require(authorisationHash == null) { "a proxy appointed in person carries no document" }
        } else {
            require(authorisationHash != null && SHA256.matches(authorisationHash)) {
                "a proxy is appointed by the one it represents, or recorded from their written authorisation, given by its SHA-256 in lower-case hex (PM-GA-009)"
            }
        }
        val kind = named<AgentKind>(request.agentKind, "kind of representative")
        val scope = named<ProxyScope>(request.scope, "scope")
        val form = named<AuthorisationForm>(request.form, "form of authorisation")
        val barRegistration = barRegistrationOf(form, request.barRegistration)
        require(request.principalPartyId != request.agentPartyId) { "nobody is their own proxy" }
        // the assembly's row is locked, so two registrations for one agent are counted one after the other
        val assembly = assemblies.lock(assemblyId, entranceId) ?: throw NoSuchElementException("no assembly $assemblyId in entrance $entranceId")
        require((request.items as List<Int?>).none { it == null }) { "an agenda item is named by its number" }
        val items = request.items.distinct().sorted()
        val asked = VoteRequestKeys.hash(assemblyId, by.party, request.principalPartyId, request.agentPartyId, kind.name, scope.name, items.joinToString(","), form.name, authorisationHash,
            *listOfNotNull(barRegistration).toTypedArray())          // only when stated: a key kept before PM-GA-011 hashes as it did
        when (val decided = keys.decide(entranceId, idempotencyKey, VoteRequestKeys.REGISTER_PROXY, asked)) {   // decided under the assembly's lock
            is KeyDecision.Replay -> return proxies.findByRequestKeyId(UUID.fromString(decided.resultId)).single()
            KeyDecision.Reused -> throw IdempotencyKeyReused("Idempotency-Key $key was used for another request (PM-SYS-014)")
            KeyDecision.Apply -> Unit
        }
        check(assembly.status in PROXIES_OPEN) { "an assembly that is ${assembly.status} takes no new proxies" }
        if (scope == ProxyScope.LISTED_ITEMS) {
            require(items.isNotEmpty()) { "a proxy for listed items names at least one" }
            val onAgenda = agenda.findByAssemblyIdOrderByOrdinal(assemblyId).map { it.ordinal }
            require(onAgenda.containsAll(items)) { "the proxy names agenda items ${items - onAgenda.toSet()} that this assembly does not have" }
        } else {
            require(items.isEmpty()) { "a proxy for the whole agenda lists no items" }
        }
        val registered = proxies.findByAssemblyId(assemblyId)
        check(registered.none { it.principalPartyId == request.principalPartyId }) { "this principal already has a proxy at this assembly" }
        // A represented person does not attend, so cannot represent; and nobody passes on what they were given —
        // otherwise one person stands for more than the limit through another's proxies.
        check(registered.none { it.principalPartyId == request.agentPartyId }) { "the representative is represented at this assembly, and cannot represent (PM-GA-010)" }
        check(registered.none { it.agentPartyId == request.principalPartyId }) { "the principal represents others at this assembly, and cannot be represented (PM-GA-010)" }
        // The book is asked only after what this assembly already holds: somebody who has their one proxy learns
        // nothing more about who owns or lives where by trying again.
        val units = requireWhoTheRuleNames(entranceId, request, kind, by)
        requireHouseholdOnTheDay(entranceId, request, kind, units, by, LocalDate.parse(toSofiaDate(assembly.scheduledAt)))
        // TODO(legal): PM-GA-010 — the number is unconfirmed, and so is what it counts: here, the principals (owners or
        // users alike) one party represents at one assembly, whatever kind of representative it is for each. "One
        // person" is one party of the book: a person registered twice is not recognised as one.
        val limit = constantOn("GA_PROXY_MAX_PRINCIPALS", toSofiaDate(assembly.scheduledAt))
        if (registered.count { it.agentPartyId == request.agentPartyId } >= limit.value.toInt()) {
            throw ProxyLimitReached(limit.value.toInt(), limit.source)
        }
        val made = keys.keep(entranceId, idempotencyKey, VoteRequestKeys.REGISTER_PROXY, asked)         // kept with the row, in this transaction
        val proxy = Proxy(
            UUID.randomUUID(), entranceId, assemblyId, request.principalPartyId, request.agentPartyId, kind.name,
            scope.name, items.joinToString(",").ifEmpty { null }, form.name, clock.instant(), by.loginIssuer, by.loginSubject, by.party, authorisationHash, made, barRegistration,
        )
        try {
            return aggregates.insert(proxy)
        } catch (e: DbActionExecutionException) {
            if (missingReference(e) != null) throw IllegalArgumentException("the principal or the representative is not a registered party")
            throw e
        }
    }

    /**
     * "An owner or user … MAY appoint a proxy: an adult household member, another owner, or a third party" — as the
     * book stands today in Sofia, through the registry's port: the principal holds a title in the entrance, an agent
     * called an owner owns in it, and an agent called a household member lives in the principal's own household — a
     * unit the principal holds and lives in too — and is no child under six there. Anybody else is a third party, and
     * is appointed as one. Who lives where is the book's to answer, on its record: only somebody it lets read, or the
     * principal, is told more than that it does not bear the appointment out (Rule: PM-BOOK-006, PM-BOOK-007).
     */
    // Rule: PM-GA-009
    // Rule: PM-BOOK-006
    // Rule: PM-BOOK-007
    // TODO(legal): PM-GA-009 — whose household: the narrow reading is taken (the principal's own, where they live); whether
    // a landlord may name a member of the household living in their unit is not in the catalogue. Nor is which day
    // governs: the day of appointing is asked here, and the day of the meeting too (PM-GA-011, [requireHouseholdOnTheDay]).
    private fun requireWhoTheRuleNames(entranceId: UUID, request: RegisterProxy, kind: AgentKind, by: Actor): Set<UUID> {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))                  // a Sofia calendar day (PM-SYS-004)
        val owned = holdings.inForce(entranceId, today, TitleRole.OWN).holdings
        val principals = (owned + holdings.inForce(entranceId, today, TitleRole.USR).holdings).filter { it.partyId == request.principalPartyId }
        require(principals.isNotEmpty()) { "a proxy is appointed by an owner or a holder of a right of use in the entrance (PM-GA-009)" }
        when (kind) {
            AgentKind.OWNER -> require(owned.any { it.partyId == request.agentPartyId }) { "the representative is called another owner, and owns nothing in the entrance today (PM-GA-009)" }
            AgentKind.HOUSEHOLD_MEMBER -> {
                val asking = Asking(Login(by.loginIssuer, by.loginSubject), by.party)
                when (households.member(entranceId, asking, request.principalPartyId, request.agentPartyId, principals.map { it.unitId }.toSet(), today)) {
                    HouseholdAnswer.MEMBER -> Unit
                    HouseholdAnswer.NOT_LIVING_THERE -> throw IllegalArgumentException(
                        "the representative is called a member of the principal's household, and the book does not have the two living in one of the principal's units today (PM-GA-009)",
                    )
                    HouseholdAnswer.CHILD_UNDER_6 -> throw IllegalArgumentException(
                        "the representative is a member of the principal's household, and the book has them as a child under six: not an adult (PM-GA-009)",
                    )
                    HouseholdAnswer.NOT_BORNE_OUT -> throw IllegalArgumentException(
                        "the representative is called a member of the principal's household, and the book does not bear that out (PM-GA-009)",
                    )
                }
            }
            AgentKind.THIRD_PARTY -> Unit                                          // anybody, under a written authorisation: its form is PM-GA-011's
        }
        return principals.map { it.unitId }.toSet()
    }

    /**
     * "A lawyer's authorisation SHOULD be accepted without notarisation": no notarisation is asked of it, and the
     * lawyer's bar registration is recorded as stated — required, and checked against nothing (no register is reached).
     * Any other form states none. Returns the registration, trimmed.
     */
    // Rule: PM-GA-011
    private fun barRegistrationOf(form: AuthorisationForm, stated: String?): String? {
        if (form != AuthorisationForm.LAWYER_AUTHORISATION) {
            require(stated == null) { "a bar registration is stated only with a lawyer's authorisation (PM-GA-011)" }
            return null
        }
        val registration = stated?.trim()
        require(!registration.isNullOrEmpty()) { "a lawyer's authorisation states the lawyer's bar registration (PM-GA-011)" }
        require(registration.length <= BAR_REGISTRATION_MAX_CHARS) { "a bar registration is at most $BAR_REGISTRATION_MAX_CHARS characters" }
        return registration
    }

    /**
     * "Relatives acting as proxies SHOULD be verified against the book": a household member is checked on the day of
     * appointing (PM-GA-009) and again on the day of the assembly, through the same port and on the same terms —
     * whoever the book does not let read is told only that it does not bear the appointment out. The same day is not
     * asked twice. The principal's units are those held on the day of appointing.
     */
    // Rule: PM-GA-011
    // Rule: PM-BOOK-006
    // Rule: PM-BOOK-007
    private fun requireHouseholdOnTheDay(entranceId: UUID, request: RegisterProxy, kind: AgentKind, units: Set<UUID>, by: Actor, meets: LocalDate) {
        if (kind != AgentKind.HOUSEHOLD_MEMBER || meets == LocalDate.parse(toSofiaDate(clock.instant()))) return
        val asking = Asking(Login(by.loginIssuer, by.loginSubject), by.party)
        when (households.member(entranceId, asking, request.principalPartyId, request.agentPartyId, units, meets)) {
            HouseholdAnswer.MEMBER -> Unit
            HouseholdAnswer.NOT_LIVING_THERE -> throw IllegalArgumentException(
                "the representative is called a member of the principal's household, and the book does not have the two living in one of the principal's units on the day of the assembly, $meets (PM-GA-011)",
            )
            HouseholdAnswer.CHILD_UNDER_6 -> throw IllegalArgumentException(
                "the representative is a member of the principal's household, and the book has them as a child under six on the day of the assembly, $meets (PM-GA-011)",
            )
            HouseholdAnswer.NOT_BORNE_OUT -> throw IllegalArgumentException(
                "the representative is called a member of the principal's household, and the book does not bear that out (PM-GA-011)",
            )
        }
    }

    @Transactional(readOnly = true)
    fun forAssembly(entranceId: UUID, assemblyId: UUID): List<Proxy> {
        assemblies.findById(assemblyId).filter { it.entranceId == entranceId }
            .orElseThrow { NoSuchElementException("no assembly $assemblyId in entrance $entranceId") }
        return proxies.findByAssemblyId(assemblyId)
    }

    private inline fun <reified E : Enum<E>> named(value: String, what: String): E =
        enumValues<E>().firstOrNull { it.name == value }
            ?: throw IllegalArgumentException("unknown $what \"$value\" — one of ${enumValues<E>().joinToString { it.name }}")
}

private val SHA256 = Regex("^[0-9a-f]{64}$")

/** A bound on stored text, not a legal number. */
private const val BAR_REGISTRATION_MAX_CHARS = 64

private val PROXIES_OPEN = setOf(AssemblyStatus.DRAFT.name, AssemblyStatus.NOTICED.name)
