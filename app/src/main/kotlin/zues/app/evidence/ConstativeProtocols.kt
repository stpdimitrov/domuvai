package zues.app.evidence

import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.ExecutiveForm
import zues.app.identity_org.Governance
import zues.app.identity_org.MandateRoles
import zues.app.identity_org.RoleHolder
import zues.app.identity_org.WhoAsks
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.app.policy.Role
import zues.kernel.Language
import zues.kernel.assertStatutoryLanguage
import zues.kernel.toSofiaDate
import zues.law.CONSTATIVE_PROTOCOL_OWNER_SIGNATORIES
import zues.law.constantOn
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID

/** A violation as the module keeping the register recorded it — what a constative protocol is drawn from (PM-DOC-003). */
data class RecordedBreach(
    val violationId: UUID, val kind: String, val description: String, val observedOn: LocalDate,
    val photoDocumentIds: List<UUID>, val houseRulesNumber: Int?, val open: Boolean,
)

/**
 * The register of violations, as evidence asks it (Rule: PM-DOC-003). The module that keeps it answers — maintenance,
 * which already stores its photos and protocols here — so evidence names no module above it (ADR-003).
 */
fun interface BreachRegister {
    fun recorded(entranceId: UUID, violationId: UUID): RecordedBreach?
}

/** The breaches a protocol is drawn for, in the words it records them (PM-SYS-003): the register's kinds, and no other. */
val BREACH_KINDS_BG: Map<String, String> = mapOf(
    "LOAD_BEARING_STRUCTURE" to "увреждане на носещата конструкция на сградата",
    "ARCHITECTURAL_APPEARANCE" to "промяна на архитектурния облик на сградата",
    "SEIZURE_OF_COMMON_PARTS" to "завземане на общи части",
)

/** Who signs (Rule: PM-DOC-003): the management board where one is in office; otherwise the manager and two owners or users. */
enum class ProtocolExecutive { BOARD, MANAGER }
enum class SignatoryCapacity { BOARD_MEMBER, MANAGER, OWNER_OR_USER }

/** The signatories a protocol needs, fixed on the day it is drawn by the governance then in office. */
/** [ownersOrUsers] is the law's number in force that day (zues.law), none for a board's protocol. */
data class RequiredSignatories(val executive: ProtocolExecutive, val boardMembers: Set<UUID>, val manager: UUID?, val ownersOrUsers: Int = 0)

data class ProtocolSignature(val partyId: UUID, val capacity: SignatoryCapacity, val signedHash: String, val signedAt: Instant)

data class ConstativeProtocol(
    val documentId: UUID, val contentHash: String, val violationId: UUID, val drawnOn: LocalDate,
    val required: RequiredSignatories, val signatures: List<ProtocolSignature>,
) {
    val complete: Boolean get() = protocolComplete(required, signatures)
}

/** What the manager or the board says when drawing: who committed the breach, and where. */
data class DrawProtocol(val violationId: UUID? = null, val breachingPartyId: UUID? = null, val location: String? = null, val language: Language? = null)

/** The sign-in may not do this, or is not among the protocol's signatories → 403. */
class ProtocolRefused(val ruleId: String, message: String) : RuntimeException(message)

/**
 * The signatories from the governance in office (Rule: PM-DOC-003): every board member in office where the executive
 * is a board — the rule says "the board" and no fewer of it; otherwise the one manager. A firm's mandate alone gives no
 * manager who signs as a person: refused until the owner says who signs for a firm.
 */
// Rule: PM-DOC-003
fun requiredSignatories(form: ExecutiveForm?, holders: Set<RoleHolder>, ownersOrUsers: Int): RequiredSignatories = when (form) {
    ExecutiveForm.BOARD -> holders.filter { it.role == Role.MB }.mapTo(mutableSetOf()) { it.partyId }
        .also { check(it.isNotEmpty()) { "the board in office names no member to sign the protocol (PM-DOC-003)" } }
        .let { RequiredSignatories(ProtocolExecutive.BOARD, it, null) }
    ExecutiveForm.MANAGER -> holders.filter { it.role == Role.BM }.map { it.partyId }.distinct()
        .also { check(it.size == 1) { "no manager in office signs the protocol as a person (PM-DOC-003)" } }
        .let { RequiredSignatories(ProtocolExecutive.MANAGER, emptySet(), it.single(), ownersOrUsers) }
    null -> throw IllegalStateException("no board and no manager in office: nobody to sign the protocol (PM-DOC-003)")
}

/**
 * In which capacity [signer] signs (Rule: PM-DOC-003), or why not: a board member of a board's protocol; the manager, or
 * an owner or user of the entrance on the day, of a manager's — as many as the law says, each a person other than the manager.
 */
// Rule: PM-DOC-003
fun capacityToSign(required: RequiredSignatories, signed: List<ProtocolSignature>, signer: UUID, roles: Set<Role>): SignatoryCapacity {
    check(signed.none { it.partyId == signer }) { "you have signed this protocol already: a signature is recorded once (PM-DOC-003)" }
    val capacity = when (required.executive) {
        ProtocolExecutive.BOARD -> SignatoryCapacity.BOARD_MEMBER.takeIf { signer in required.boardMembers }
        ProtocolExecutive.MANAGER -> when {
            signer == required.manager -> SignatoryCapacity.MANAGER
            roles.any { it == Role.OWN || it == Role.USR } -> SignatoryCapacity.OWNER_OR_USER
            else -> null
        }
    } ?: throw ProtocolRefused("PM-DOC-003", "you are not among this protocol's signatories: ${signatoriesText(required)} (PM-DOC-003)")
    check(capacity != SignatoryCapacity.OWNER_OR_USER || signed.count { it.capacity == capacity } < required.ownersOrUsers) {
        "the ${required.ownersOrUsers} owners or users have signed this protocol already (PM-DOC-003)"
    }
    return capacity
}

/** Whether [reader] has signed this protocol or could sign it now (Rule: PM-DOC-003): what one signs, one may read. */
// Rule: PM-DOC-003
fun isSignatory(required: RequiredSignatories, signed: List<ProtocolSignature>, reader: UUID, roles: Set<Role>): Boolean =
    signed.any { it.partyId == reader } || runCatching { capacityToSign(required, signed, reader, roles) }.isSuccess

/** Complete once every required signature is recorded (Rule: PM-DOC-003): the whole board, or the manager and the owners/users. */
// Rule: PM-DOC-003
fun protocolComplete(required: RequiredSignatories, signed: List<ProtocolSignature>): Boolean = when (required.executive) {
    ProtocolExecutive.BOARD -> signed.filter { it.capacity == SignatoryCapacity.BOARD_MEMBER }.map { it.partyId }.containsAll(required.boardMembers)
    ProtocolExecutive.MANAGER -> signed.any { it.capacity == SignatoryCapacity.MANAGER && it.partyId == required.manager } &&
        signed.filter { it.capacity == SignatoryCapacity.OWNER_OR_USER && it.partyId != required.manager }.distinctBy { it.partyId }.size >= required.ownersOrUsers
}

/** The protocol's text (Rule: PM-DOC-003): a statutory document, so Bulgarian only (Rule: PM-SYS-003). Pure. */
// Rule: PM-DOC-003
// Rule: PM-SYS-003
fun renderConstativeProtocol(
    language: Language, entranceId: UUID, drawnOn: LocalDate, breach: RecordedBreach, breachingParty: UUID, location: String, required: RequiredSignatories,
): ByteArray {
    assertStatutoryLanguage(language)
    val what = BREACH_KINDS_BG[breach.kind] ?: throw IllegalArgumentException("no constative protocol is drawn for a breach of kind ${breach.kind} (PM-DOC-003)")
    return buildString {
        append("КОНСТАТИВЕН ПРОТОКОЛ\n")
        append("за нарушение в етажната собственост по чл. 57 от Закона за управление на етажната собственост\n\n")
        append("Етажна собственост (вход): $entranceId\n")
        append("Съставен на: $drawnOn\n")
        append("Нарушение: $what\n")
        append("Описание: ${breach.description}\n")
        append("Установено на: ${breach.observedOn}\n")
        append("Място: $location\n")
        append("Извършител (лице в регистъра): $breachingParty\n")
        breach.houseRulesNumber?.let { append("Правилник за вътрешния ред в сила на деня: № $it\n") }
        append("Снимки (документи): ${breach.photoDocumentIds.joinToString(", ")}\n")
        append("Регистър на нарушенията: ${breach.violationId}\n\n")
        append("Подписи: ${signatoriesText(required)}\n")
        required.boardMembers.sorted().forEach { append("  член на управителния съвет $it: ____________\n") }
        required.manager?.let { append("  управител $it: ____________\n") }
        repeat(required.ownersOrUsers) { append("  собственик или ползвател: ____________\n") }
    }.toByteArray(Charsets.UTF_8)
}

private fun signatoriesText(required: RequiredSignatories) = when (required.executive) {
    ProtocolExecutive.BOARD -> "всички членове на управителния съвет"
    ProtocolExecutive.MANAGER -> "управителят и ${required.ownersOrUsers} собственици или ползватели"
}
private val SOFIA: ZoneId = ZoneId.of("Europe/Sofia")

/**
 * The constative protocol of a breach (Rule: PM-DOC-003): drawn from the violation register, in Bulgarian, stored as a
 * document of the violation, by the manager or the board — the register's own access; signed, each for themselves, by
 * the signatories the governance in office on the day it was drawn requires; complete once they all have. Signing is
 * append-only. Read by those who read the register, and by each signatory: the policy lets them sign, and this
 * protocol takes, or has taken, their signature. Serves BOTH modes.
 */
@Service
class ConstativeProtocols(
    private val breaches: BreachRegister, private val documents: Documents, private val store: ConstativeProtocolStore,
    private val governance: Governance, private val mandates: MandateRoles, private val policy: Policy, private val clock: Clock,
) {
    // Rule: PM-DOC-003
    // Rule: PM-SYS-003
    @Transactional
    fun draw(by: Asking, entranceId: UUID, r: DrawProtocol): ConstativeProtocol {
        val today = gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val author = by.party ?: throw ProtocolRefused(Action.RECORD_WORK_ORDER.governedBy, "a protocol is drawn by a registered person")
        val violationId = requireNotNull(r.violationId) { "the violation is required (PM-DOC-003)" }
        val party = requireNotNull(r.breachingPartyId) { "who committed the breach is required (PM-DOC-003, PM-DOC-004)" }
        val location = r.location.orEmpty().filterNot { it.isISOControl() }.trim()
        require(location.isNotEmpty() && location.length <= 500) { "where the breach is, in at most 500 characters (PM-DOC-004)" }   // not-legal: a column width
        val breach = breaches.recorded(entranceId, violationId) ?: throw NoSuchElementException("no violation $violationId in entrance $entranceId")
        check(breach.open) { "violation $violationId is no longer open: its protocol has confirmed it (PM-MNT-011)" }
        val owners = constantOn(CONSTATIVE_PROTOCOL_OWNER_SIGNATORIES, today.toString()).value.toInt()
        val required = requiredSignatories(governance.of(entranceId, today).executive, mandates.holdersOn(entranceId, today), owners)
        val text = renderConstativeProtocol(r.language ?: Language.BG, entranceId, today, breach, party, location, required)
        val document = documents.store(
            StoreDocument(
                entranceId, "violation:$violationId", DocumentKind.CONSTATIVE_PROTOCOL.name, "text/plain", text, author,
                breach = BreachRecord(party, breach.description, breach.observedOn.atStartOfDay(SOFIA).toInstant(), location),
            ),
        )
        val protocol = ConstativeProtocol(document.id, document.contentHash, violationId, today, required, emptyList())
        store.add(entranceId, protocol, author, now())
        return protocol
    }

    // Rule: PM-DOC-003
    @Transactional
    fun sign(by: Asking, entranceId: UUID, documentId: UUID): ConstativeProtocol {
        val today = gate(by, Action.SIGN_CONSTATIVE_PROTOCOL, entranceId)
        val signer = by.party ?: throw ProtocolRefused("PM-DOC-003", "a protocol is signed by a registered person")
        val protocol = store.lock(entranceId, documentId) ?: throw NoSuchElementException("no constative protocol $documentId in entrance $entranceId")
        val roles = policy.rolesOf(by, entranceId, today).mapTo(mutableSetOf()) { it.role }
        val capacity = capacityToSign(protocol.required, protocol.signatures, signer, roles)
        store.sign(entranceId, documentId, ProtocolSignature(signer, capacity, protocol.contentHash, now()))
        return checkNotNull(store.find(entranceId, documentId))
    }

    // Rule: PM-DOC-003
    // Rule: PM-SEC-002
    @Transactional(readOnly = true)
    fun read(by: Asking, entranceId: UUID, documentId: UUID): ConstativeProtocol {
        val register = policy.decide(by, Action.READ_WORK_ORDERS, Resource.OfEntrance(entranceId), today())
        if (by.login != null && register.allowed) {
            return store.find(entranceId, documentId) ?: throw NoSuchElementException("no constative protocol $documentId in entrance $entranceId")
        }
        asSignatory(by, entranceId, documentId)?.let { return it }
        // one who may sign here is told an id is no protocol of this entrance; anyone else is only refused
        if (maySign(by, entranceId, today()) && store.find(entranceId, documentId) == null) {
            throw NoSuchElementException("no constative protocol $documentId in entrance $entranceId")
        }
        throw ProtocolRefused(register.ruleId, "refused by the policy (${register.ruleId})")
    }

    /** The protocol [documentId] of the entrance, to one of its signatories; null to anyone else, or if it is none. */
    // Rule: PM-DOC-003
    // Rule: PM-SEC-002
    @Transactional(readOnly = true)
    fun asSignatory(by: Asking, entranceId: UUID, documentId: UUID): ConstativeProtocol? {
        val today = today()
        val reader = by.party ?: return null
        if (!maySign(by, entranceId, today)) return null
        val protocol = store.find(entranceId, documentId) ?: return null
        val roles = policy.rolesOf(by, entranceId, today).mapTo(mutableSetOf()) { it.role }
        return protocol.takeIf { isSignatory(it.required, it.signatures, reader, roles) }
    }

    private fun maySign(by: Asking, entranceId: UUID, today: LocalDate) =
        by.login != null && policy.decide(by, Action.SIGN_CONSTATIVE_PROTOCOL, Resource.OfEntrance(entranceId), today).allowed

    private fun today(): LocalDate = LocalDate.parse(toSofiaDate(clock.instant()))

    private fun gate(by: Asking, action: Action, entranceId: UUID): LocalDate {
        val today = today()
        val decision = policy.decide(by, action, Resource.OfEntrance(entranceId), today)
        if (by.login == null || !decision.allowed) throw ProtocolRefused(decision.ruleId, "refused by the policy (${decision.ruleId})")
        return today
    }

    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}

/** The protocols and their signatures: insert-only, the database sees to that (V202612252224). */
@Repository
class ConstativeProtocolStore(private val jdbc: JdbcClient) {
    fun add(entranceId: UUID, p: ConstativeProtocol, drawnBy: UUID, at: Instant) {
        jdbc.sql(
            "INSERT INTO evidence.constative_protocol (document_id, content_hash, entrance_id, violation_id, executive, board_members, manager_party, owners_or_users, drawn_on, drawn_by, recorded_at) " +
                "VALUES (?, ?, ?, ?, ?, ?::uuid[], ?, ?, ?, ?, ?)",
        ).params(
            p.documentId, p.contentHash, entranceId, p.violationId, p.required.executive.name, p.required.boardMembers.joinToString(",", "{", "}"),
            p.required.manager, p.required.ownersOrUsers, p.drawnOn, drawnBy, Timestamp.from(at),
        ).update()
    }

    fun sign(entranceId: UUID, documentId: UUID, s: ProtocolSignature) {
        jdbc.sql("INSERT INTO evidence.constative_protocol_signature (document_id, entrance_id, party_id, capacity, signed_hash, signed_at) VALUES (?, ?, ?, ?, ?, ?)")
            .params(documentId, entranceId, s.partyId, s.capacity.name, s.signedHash, Timestamp.from(s.signedAt)).update()
    }

    /** The protocol, its row locked so two signatures of it are taken one after the other. */
    fun lock(entranceId: UUID, documentId: UUID): ConstativeProtocol? = read(entranceId, documentId, " FOR UPDATE")

    fun find(entranceId: UUID, documentId: UUID): ConstativeProtocol? = read(entranceId, documentId, "")

    private fun read(entranceId: UUID, documentId: UUID, lock: String): ConstativeProtocol? {
        val signatures = jdbc.sql("SELECT party_id, capacity, signed_hash, signed_at FROM evidence.constative_protocol_signature WHERE document_id = ? AND entrance_id = ? ORDER BY signed_at, party_id")
            .params(documentId, entranceId).query { rs, _ ->
                ProtocolSignature(rs.getObject("party_id", UUID::class.java), SignatoryCapacity.valueOf(rs.getString("capacity")), rs.getString("signed_hash"), rs.getTimestamp("signed_at").toInstant())
            }.list()
        return jdbc.sql("SELECT document_id, content_hash, violation_id, executive, board_members, manager_party, owners_or_users, drawn_on FROM evidence.constative_protocol WHERE document_id = ? AND entrance_id = ?$lock")
            .params(documentId, entranceId).query { rs, _ ->
                @Suppress("UNCHECKED_CAST")
                val board = (rs.getArray("board_members").array as Array<UUID>).toSet()
                ConstativeProtocol(
                    rs.getObject("document_id", UUID::class.java), rs.getString("content_hash"), rs.getObject("violation_id", UUID::class.java),
                    rs.getObject("drawn_on", LocalDate::class.java),
                    RequiredSignatories(ProtocolExecutive.valueOf(rs.getString("executive")), board, rs.getObject("manager_party", UUID::class.java), rs.getInt("owners_or_users")), signatures,
                )
            }.optional().orElse(null)
    }
}

@RestController
@RequestMapping("/api/evidence/entrances/{entranceId}/constative-protocols")
class ConstativeProtocolController(private val protocols: ConstativeProtocols, private val who: WhoAsks) {

    // Rule: PM-DOC-003
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    fun draw(@PathVariable entranceId: UUID, @RequestBody r: DrawProtocol, signedIn: JwtAuthenticationToken?): ConstativeProtocol =
        protocols.draw(who.of(signedIn), entranceId, r)

    // Rule: PM-DOC-003
    @GetMapping("/{documentId}")
    fun read(@PathVariable entranceId: UUID, @PathVariable documentId: UUID, signedIn: JwtAuthenticationToken?): ConstativeProtocol =
        protocols.read(who.of(signedIn), entranceId, documentId)

    // Rule: PM-DOC-003
    @PostMapping("/{documentId}/signatures")
    fun sign(@PathVariable entranceId: UUID, @PathVariable documentId: UUID, signedIn: JwtAuthenticationToken?): ConstativeProtocol =
        protocols.sign(who.of(signedIn), entranceId, documentId)

    @ExceptionHandler(ProtocolRefused::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onRefused(e: ProtocolRefused): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId)

    @ExceptionHandler(IllegalArgumentException::class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    fun onInvalid(e: IllegalArgumentException): Map<String, String> = mapOf("error" to (e.message ?: "invalid"))

    @ExceptionHandler(NoSuchElementException::class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    fun onMissing(e: NoSuchElementException): Map<String, String> = mapOf("error" to (e.message ?: "not found"))

    @ExceptionHandler(IllegalStateException::class)
    @ResponseStatus(HttpStatus.CONFLICT)
    fun onConflict(e: IllegalStateException): Map<String, String> = mapOf("error" to (e.message ?: "conflict"))
}
