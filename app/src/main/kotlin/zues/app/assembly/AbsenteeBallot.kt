package zues.app.assembly

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.stereotype.Service
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.beans.factory.ObjectProvider
import zues.app.evidence.QesValidation
import zues.app.evidence.QesValidationUnavailable
import zues.app.evidence.QesValidator
import zues.app.identity_org.PartyNames
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.registry.Holding
import zues.app.registry.Holdings
import zues.app.registry.TitleRole
import zues.kernel.CivilDate
import zues.kernel.IdempotencyKey
import zues.kernel.KeyDecision
import zues.kernel.toSofiaDate
import zues.law.absenteeVotingOn
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.Base64
import java.util.Locale
import java.util.UUID

/**
 * An absent owner's ballot on an eligible item, for one unit they own (Rule: PM-GA-017): [weight] is their title share
 * of its ideal parts on the sitting's day. A handwritten-signed declaration (Rule: PM-GA-018), received on
 * [receivedOn], entered with its reference and the SHA-256 of its scan — or a ballot document signed with a qualified
 * electronic signature, entered with the SHA-256 of the document the platform generated and the `qes*` evidence of its
 * validation (docs/legal/assumptions-2026-12-30.md §A8): the provider, the hash signed, the SHA-256 of the artefact
 * (the artefact itself is not kept here: its certificate carries the signer's ЕГН), the three outcomes, the signing
 * time and the name match [recordedBy] confirmed. Never edited; merged into the tally later (PM-VOTE-013, S-G2-02m).
 */
@Table("absentee_ballot")
data class AbsenteeBallot(
    @Id val id: UUID,
    val entranceId: UUID,
    val assemblyId: UUID,
    val agendaItemId: UUID,
    val partyId: UUID,
    val unitId: UUID,
    val weight: BigDecimal,
    val choice: String,             // VoteChoice
    val signature: String,          // HANDWRITTEN | QES
    val documentRef: String,
    val documentSha256: String,
    val receivedOn: LocalDate,
    val recordedBy: UUID,
    val loginIssuer: String,
    val loginSubject: String,
    val recordedAt: Instant,
    /** The keyed request that entered it (Rule: PM-SYS-014); none on a ballot entered before ballots took a key. */
    val requestKeyId: UUID? = null,
    val qesProvider: String? = null,
    val qesSignedHash: String? = null,
    val qesSignatureSha256: String? = null,
    val qesQualified: Boolean? = null,
    val qesTrustedListIssuer: Boolean? = null,
    val qesCertificateValid: Boolean? = null,
    val qesSignedAt: Instant? = null,
    val qesNameMatched: Boolean? = null,
    /** The template the signed ballot document was generated from ([BALLOT_TEMPLATE]); with this row, its item and its decision it regenerates the document. */
    val qesDocumentVersion: String? = null,
)

interface AbsenteeBallotRepository : ListCrudRepository<AbsenteeBallot, UUID> {
    fun findByAgendaItemId(agendaItemId: UUID): List<AbsenteeBallot>
    fun findByRequestKeyId(requestKeyId: UUID): List<AbsenteeBallot>
}

/**
 * An absent owner's ballot, as entered from their declaration: [signature] HANDWRITTEN or QES, [receivedOn] a day,
 * yyyy-MM-dd. A QES ballot attaches [qes]; its [documentSha256] is the SHA-256 of the ballot document the platform
 * generated for this owner, sitting and choice ([ballotDocument]).
 */
data class BallotRequest(
    val ownerPartyId: UUID,
    val choice: String,
    val signature: String,
    val documentRef: String,
    val documentSha256: String,
    val receivedOn: String,
    val qes: QesAttached? = null,
)

/** The signature artefact exactly as the signer returned it, base64; and the enterer's confirmation that its certificate names the owner. */
data class QesAttached(val signature: String, val nameMatchConfirmed: Boolean)

/** The ballot document an absent owner signs with a QES, and its SHA-256 — the hash the signature must be over (PM-GA-018). */
data class BallotDocument(val document: String, val sha256: String)

/** A QES ballot whose signature does not meet PM-GA-018 → 409 naming the rule; nothing is entered. */
class QesRefused(message: String) : RuntimeException("$message: not a qualified electronic signature on this ballot (PM-GA-018)")

/**
 * A ballot is received after the sitting and by day 7 after it — the last day the one deadline utility gives (PM-SYS-005)
 * — and entered by then: "the tally reopens until day 7", no later.
 */
// Rule: PM-GA-017
fun withinAbsenteeWindow(decidedOn: CivilDate, receivedOn: CivilDate, today: CivilDate) {
    val closes = standing(decidedOn, null, today).absenteeCloses
    require(receivedOn in decidedOn..closes) { "a ballot is received from the sitting, $decidedOn, to day 7 after it, $closes; not $receivedOn" }
    require(receivedOn <= today) { "a ballot received on $receivedOn is not entered before, on $today" }
    check(today <= closes) { "the absentee window closed on $closes: no ballot is entered after it" }
}

/**
 * A signed declaration, entered by whoever runs the assembly — never the owner's own act, never a portal click
 * (PM-GA-018): handwritten, with its scan's reference and hash, or signed with a QES, with the signed document's
 * reference and hash; a QES ballot is entered only with its signature attached ([qualifiedBallot]).
 */
// Rule: PM-GA-018
fun signedDeclaration(signature: String, documentRef: String, documentSha256: String) {
    require(signature == "HANDWRITTEN" || signature == "QES") { "a ballot is a handwritten-signed declaration or signed with a qualified electronic signature, not \"$signature\" (PM-GA-018)" }
    require(documentRef.isNotBlank()) { "a ballot names the declaration it is entered from" }
    documentHash(documentSha256)
}

/** The form of a ballot's hash, asked of it both as it is validated and as it is recorded. */
// Rule: PM-GA-018
private fun documentHash(sha256: String) =
    require(Regex("^[0-9a-f]{64}$").matches(sha256)) { "a ballot carries the SHA-256 of the declaration's scan, 64 hex digits" }

/** The version of the ballot document's template, stored with each QES ballot so its hash is reproduced; a new wording is a new version. */
const val BALLOT_TEMPLATE = "absentee-ballot/1"

/**
 * The ballot document the platform generates for one absent owner's choice on one item at one sitting (PM-GA-018, §A8 a),
 * from [BALLOT_TEMPLATE]: the item's own wording and the same fields always give the same text, so its SHA-256 is what
 * a QES on that ballot signs — and a signature over another owner's, item's, sitting's or choice's document is over
 * another hash. The text is not stored (the wording is sealed, PM-SEC-010); the template version, the ballot row, its
 * item and its decision regenerate it.
 */
// Rule: PM-GA-018
fun ballotDocument(entranceId: UUID, assemblyId: UUID, sessionNo: Int, itemId: UUID, itemType: String, itemText: String, owner: UUID, choice: VoteChoice): BallotDocument {
    val text = listOf(
        "Бюлетина за гласуване на неприсъстващ собственик (чл. 17а ЗУЕС)", "template: $BALLOT_TEMPLATE",
        "entrance: $entranceId", "assembly: $assemblyId", "sitting: $sessionNo", "item: $itemId", "item type: $itemType",
        "item text: ${itemText.length}:$itemText", "owner: $owner", "choice: ${choice.name}",
    ).joinToString("\n", postfix = "\n")
    return BallotDocument(text, sha256Hex(text))
}

private fun sha256Hex(bytes: ByteArray): String = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

private fun String.asNamed() = trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)

/** The four things PM-GA-018 asks of a QES ballot (docs/legal/assumptions-2026-12-30.md §A8 a–d). */
enum class QesCheckName { BALLOT_HASH, QUALIFIED_SIGNATURE, SIGNING_TIME, SIGNER_NAME }

/** One check's verdict: [reason] says why it failed, and is absent where it passed. */
data class QesCheck(val check: QesCheckName, val passed: Boolean, val reason: String? = null)

/**
 * The four checks of a QES ballot (PM-GA-018, §A8), each with its first failure: (a) the ballot's hash is the generated
 * document's, and the signature is over it; (b) the provider reports a qualified signature, its issuer on the EU trusted
 * list, its certificate valid at the signing time; (c) it was signed no earlier than [opensAt], the instant the item's
 * decision was taken, on or before the day it was received, and no later than the absentee window's last day (PM-GA-017);
 * (d) the certificate's name is the owner's of record — a name withheld from the enterer fails on its own.
 */
// Rule: PM-GA-018
// Rule: PM-GA-017
fun qesChecks(generated: BallotDocument, documentSha256: String, v: QesValidation, opensAt: Instant, receivedOn: CivilDate, closes: CivilDate, nameOfRecord: String?): List<QesCheck> {
    val signedOn = toSofiaDate(v.signedAt)
    fun verdict(check: QesCheckName, failure: String?) = QesCheck(check, failure == null, failure)
    return listOf(
        verdict(
            QesCheckName.BALLOT_HASH,
            when {
                documentSha256 != generated.sha256 -> "the ballot's hash is not the SHA-256 of the ballot document generated for this owner, sitting and choice"
                v.signedHash.lowercase(Locale.ROOT) != generated.sha256 -> "the signature is over another hash than the ballot document's"
                else -> null
            },
        ),
        verdict(
            QesCheckName.QUALIFIED_SIGNATURE,
            when {
                !v.qualified -> "the provider reports an electronic signature that is not qualified"
                !v.trustedListIssuer -> "the certificate's issuer is not a qualified trust service provider on the EU trusted list"
                !v.certificateValidAtSigning -> "the certificate was not valid at the signing time"
                else -> null
            },
        ),
        verdict(
            QesCheckName.SIGNING_TIME,
            when {
                v.signedAt < opensAt -> "it was signed at ${v.signedAt}, before the item's decision was taken at $opensAt"
                signedOn > receivedOn -> "it was signed on $signedOn, after the day it is entered as received, $receivedOn"
                signedOn > closes -> "it was signed on $signedOn, after the absentee window's last day, $closes"
                else -> null
            },
        ),
        verdict(
            QesCheckName.SIGNER_NAME,
            when {
                nameOfRecord == null -> NAME_WITHHELD
                v.certificateName.asNamed() != nameOfRecord.asNamed() -> "the certificate's name is not the owner's name of record"
                else -> null
            },
        ),
    )
}

private const val NOTHING_ATTACHED = "a portal entry without a qualified electronic signature attached"

private const val NAME_WITHHELD = "the owner's name of record is withheld from whoever enters it — only one who may read the book (PM-BOOK-006) can match the certificate's name"

/**
 * A QES ballot is accepted only when all four [qesChecks] hold and the enterer confirmed that the certificate names the
 * owner (§A8 d). Anything less is a [QesRefused].
 */
// Rule: PM-GA-018
fun qualifiedBallot(generated: BallotDocument, documentSha256: String, v: QesValidation, opensAt: Instant, receivedOn: CivilDate, closes: CivilDate, nameOfRecord: String?, confirmed: Boolean) {
    qesChecks(generated, documentSha256, v, opensAt, receivedOn, closes, nameOfRecord).firstOrNull { !it.passed }?.let { throw QesRefused(it.reason!!) }
    if (!confirmed) throw QesRefused("whoever enters it has not confirmed that the certificate names the owner")
}

/** A QES ballot to validate before it is recorded: what the record call takes of the owner, choice and signature. */
data class BallotValidationRequest(val ownerPartyId: UUID, val choice: String, val documentSha256: String, val receivedOn: String, val qesSignature: String)

/** What the provider and the four checks say of a QES ballot, before it is recorded: [acceptable] when all pass. Nothing is kept. */
data class BallotValidationView(val signerName: String, val provider: String, val signedAt: Instant, val acceptable: Boolean, val checks: List<QesCheck>)

/**
 * The QES side of an absentee ballot (PM-GA-018): the provider's validation through the evidence module's port, and the
 * owner's name of record from the book. The name is read in a transaction of its own, so its access-log entry
 * (PM-BOOK-007) stays when the ballot is then refused and its own transaction rolled back.
 */
@Component
class QesBallotEvidence(private val validators: ObjectProvider<QesValidator>, private val names: PartyNames) {
    // Rule: PM-GA-018
    fun validate(signature: ByteArray): Pair<String, QesValidation> {
        val validator = validators.getIfAvailable() ?: throw QesValidationUnavailable()
        return validator.provider to validator.validate(signature)
    }

    // Rule: PM-GA-018
    // Rule: PM-BOOK-007
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun nameOfRecord(entranceId: UUID, who: Asking, owner: UUID): String? = names.named(entranceId, who, listOf(owner), NamedRead.QES_NAME)?.get(owner)
}

@Service
class AbsenteeBallotService(
    private val acts: AssemblyActs,
    private val assemblies: AssemblyRepository,
    private val agenda: AgendaItemRepository,
    private val sittings: SittingRepository,
    private val attendance: AttendanceService,
    private val decisions: DecisionRepository,
    private val ballots: AbsenteeBallotRepository,
    private val holdings: Holdings,
    private val keys: VoteRequestKeys,
    private val aggregates: JdbcAggregateTemplate,
    private val qesEvidence: QesBallotEvidence,
    private val rows: AssemblyRows,
    private val clock: Clock,
) {
    /**
     * The ballot document [owner] signs with a QES for [choice] on [itemId] (PM-GA-018, §A8 a), for whoever runs the
     * assembly (RECORD_VOTE, PM-SEC-001): only on an item tagged eligible, closed, and whose sitting decided to hold
     * absentee voting on it (PM-GA-017).
     */
    // Rule: PM-GA-018
    // Rule: PM-GA-017
    // Rule: PM-SEC-001
    fun document(who: Asking, entranceId: UUID, assemblyId: UUID, itemId: UUID, owner: UUID, choice: String): BallotDocument {
        acts.runBy(who, entranceId, assemblyId, Action.RECORD_VOTE)
        val chose = VoteChoice.entries.firstOrNull { it.name == choice } ?: throw IllegalArgumentException("a ballot is FOR, AGAINST or ABSTAIN, not \"$choice\"")
        val (item, decision) = heldOn(entranceId, assemblyId, itemId)
        return ballotDocument(entranceId, assemblyId, decision.sessionNo, itemId, item.itemType, rows.itemText(item), owner, chose)
    }

    private fun heldOn(entranceId: UUID, assemblyId: UUID, itemId: UUID): Pair<AgendaItem, Decision> {
        val item = agenda.findById(itemId).filter { it.assemblyId == assemblyId && it.entranceId == entranceId }
            .orElseThrow { NoSuchElementException("no item $itemId on the agenda of assembly $assemblyId") }
        check(item.absenteeEligible) { "this item is not tagged for absentee ballots (PM-GA-017)" }
        val decision = decisions.findByAgendaItemId(itemId) ?: throw IllegalStateException("absentee ballots are entered after the item is closed at its sitting")
        if (!decision.absenteeHeld) throw AbsenteeNotHeld("the assembly did not decide at the sitting to hold absentee voting on this item, as its minutes would record: no absent owner's ballot (PM-GA-017)")
        return item to decision
    }

    /**
     * What the four checks say of a QES ballot before it is recorded (PM-GA-018, §A8), for whoever runs the assembly
     * (RECORD_VOTE, PM-SEC-001), so that they see the certificate's name before confirming that it names the owner. The
     * ballot must be one [enter] would take; no ballot and no key is written. The name of record is read as [enter]
     * reads it, so each answered call is in the book's access log (PM-SEC-004, PM-BOOK-007); one from whom that name is
     * withheld is refused, and is given no name at all.
     */
    // Rule: PM-GA-018
    // Rule: PM-GA-017
    // Rule: PM-SEC-001
    // Rule: PM-SEC-004
    @Transactional
    fun validate(who: Asking, entranceId: UUID, assemblyId: UUID, itemId: UUID, request: BallotValidationRequest): BallotValidationView {
        acts.runBy(who, entranceId, assemblyId, Action.RECORD_VOTE)
        val chose = VoteChoice.entries.firstOrNull { it.name == request.choice } ?: throw IllegalArgumentException("a ballot is FOR, AGAINST or ABSTAIN, not \"${request.choice}\"")
        documentHash(request.documentSha256)
        val artefact = decoded(request.qesSignature)
        if (artefact.isEmpty()) throw QesRefused(NOTHING_ATTACHED)
        val receivedOn = day(request.receivedOn)
        val open = openTo(entranceId, assemblyId, itemId, request.ownerPartyId, receivedOn)
        val (provider, validation) = qesEvidence.validate(artefact)
        val nameOfRecord = qesEvidence.nameOfRecord(entranceId, who, request.ownerPartyId) ?: throw QesRefused(NAME_WITHHELD)
        val checks = qesChecks(open.document(chose), request.documentSha256, validation, open.decision.decidedAt, receivedOn.toString(), open.closes, nameOfRecord)
        return BallotValidationView(validation.certificateName, provider, validation.signedAt, checks.all { it.passed }, checks)
    }

    private fun decoded(signature: String): ByteArray =
        runCatching { Base64.getDecoder().decode(signature) }.getOrElse { throw IllegalArgumentException("a QES is attached as base64") }

    private fun day(receivedOn: String): LocalDate =
        runCatching { LocalDate.parse(receivedOn) }.getOrElse { throw IllegalArgumentException("receivedOn is a day, yyyy-MM-dd") }

    /** An item on which [owner] may have an absentee ballot entered, received on a given day: what it is checked against and weighed by. */
    private inner class Open(
        val entranceId: UUID, val assemblyId: UUID, val item: AgendaItem, val decision: Decision, val sessionNo: Int, val owner: UUID, val closes: CivilDate, val theirs: List<Holding>,
    ) {
        fun document(choice: VoteChoice) = ballotDocument(entranceId, assemblyId, sessionNo, item.id, item.itemType, rows.itemText(item), owner, choice)
    }

    // Rule: PM-GA-017
    private fun openTo(entranceId: UUID, assemblyId: UUID, itemId: UUID, owner: UUID, receivedOn: LocalDate): Open {
        val (item, decision) = heldOn(entranceId, assemblyId, itemId)
        check(absenteeVotingOn(item.itemType, toSofiaDate(decision.decidedAt)) != null) {   // a backstop for an item tagged before the type was checked
            "absent owners vote in writing only on a decision under чл. 17 ал. 2 т. 3–6, from 2023-12-31 — not on an item of type ${item.itemType} (PM-GA-017)"
        }
        val decidedOn = toSofiaDate(decision.decidedAt)
        withinAbsenteeWindow(decidedOn, receivedOn.toString(), toSofiaDate(clock.instant()))
        val sitting = sittings.findByAssemblyIdOrderBySessionNo(assemblyId).single { it.sessionNo == decision.sessionNo }
        require(attendance.register(entranceId, assemblyId, sitting.sessionNo).none { owner in it.represented }) {
            "this owner was represented at the sitting: they voted there, not by an absentee ballot (PM-GA-017)"
        }
        check(ballots.findByAgendaItemId(itemId).none { it.partyId == owner }) { "this owner's ballot on the item is entered" }

        val owned = holdings.inForce(entranceId, sitting.weighedOn, TitleRole.OWN)
        val bothRoles = holdings.inForce(entranceId, sitting.weighedOn, TitleRole.USR).holdings.map { it.unitId }.toSet()
        val theirs = owned.holdings.filter { it.partyId == owner }
        require(theirs.isNotEmpty()) { "this party owns no unit of the entrance on the sitting's day" }
        check(theirs.none { it.unitId in bothRoles || it.unitId in owned.overHeldUnitIds }) {
            "a unit of this owner has both an owner and a holder of a right of use, or is owned for more than the whole of it: it is not weighed, so not voted on (TODO(legal): PM-GA-012, PM-ORG-005)"
        }
        return Open(entranceId, assemblyId, item, decision, sitting.sessionNo, owner, standing(decidedOn, null, decidedOn).absenteeCloses, theirs)
    }

    /**
     * Enters [request]'s ballot on [itemId], by whoever runs the assembly (RECORD_VOTE, PM-SEC-001): the item is tagged
     * eligible and closed, its sitting decided to hold absentee voting on it (PM-GA-017), the owner was not represented at its sitting, and has no ballot on it yet. One row per unit
     * they own on the sitting's day, weighed as a vote is. The request carries [key] (PM-SYS-014): the same request under
     * the same key — a queue replayed — enters nothing and is answered with the rows the first one made, even once the
     * window has closed; the same key for another request or operation is an [IdempotencyKeyReused].
     */
    // Rule: PM-GA-017
    // Rule: PM-GA-018
    // Rule: PM-SEC-001
    // Rule: PM-SYS-014
    @Transactional
    fun enter(who: Asking, entranceId: UUID, assemblyId: UUID, itemId: UUID, key: String, request: BallotRequest): List<AbsenteeBallot> {
        val by = acts.runBy(who, entranceId, assemblyId, Action.RECORD_VOTE)                                  // asked before the key is looked up
        val idempotencyKey = IdempotencyKey(key)
        val chose = VoteChoice.entries.firstOrNull { it.name == request.choice } ?: throw IllegalArgumentException("a ballot is FOR, AGAINST or ABSTAIN, not \"${request.choice}\"")
        signedDeclaration(request.signature, request.documentRef, request.documentSha256)
        val artefact = request.qes?.let { decoded(it.signature) }
        if (request.signature == "QES") {
            if (artefact == null || artefact.isEmpty()) throw QesRefused(NOTHING_ATTACHED)
        } else {
            require(artefact == null) { "a handwritten-signed declaration attaches no electronic signature" }
        }
        val receivedOn = day(request.receivedOn)
        assemblies.lock(assemblyId, entranceId) ?: throw NoSuchElementException("no assembly $assemblyId in entrance $entranceId")   // one ballot per owner, never two at once
        val fields = listOf(assemblyId, itemId, by.party, request.ownerPartyId, chose.name, request.signature, request.documentRef.trim(), request.documentSha256, receivedOn) +
            (artefact?.let { listOf(sha256Hex(it), request.qes!!.nameMatchConfirmed) } ?: emptyList())   // a handwritten ballot hashes as it did before QES
        val asked = VoteRequestKeys.hash(*fields.toTypedArray())
        when (val decided = keys.decide(entranceId, idempotencyKey, VoteRequestKeys.ENTER_ABSENTEE_BALLOT, asked)) {   // decided under the assembly's lock
            is KeyDecision.Replay -> return ballots.findByRequestKeyId(UUID.fromString(decided.resultId)).sortedBy { it.id.toString() }
            KeyDecision.Reused -> throw IdempotencyKeyReused("Idempotency-Key $key was used for another request (PM-SYS-014)")
            KeyDecision.Apply -> Unit
        }
        val owner = request.ownerPartyId
        val open = openTo(entranceId, assemblyId, itemId, owner, receivedOn)
        val qes = artefact?.let {
            val validated = qesEvidence.validate(it)
            qualifiedBallot(
                open.document(chose), request.documentSha256, validated.second, open.decision.decidedAt, receivedOn.toString(), open.closes,
                qesEvidence.nameOfRecord(entranceId, who, owner), request.qes!!.nameMatchConfirmed,
            )
            validated
        }
        val made = keys.keep(entranceId, idempotencyKey, VoteRequestKeys.ENTER_ABSENTEE_BALLOT, asked)
        val now = clock.instant()
        return open.theirs.groupBy { it.unitId }.map { (unit, held) ->
            aggregates.insert(
                AbsenteeBallot(
                    UUID.randomUUID(), entranceId, assemblyId, itemId, owner, unit, held.fold(BigDecimal.ZERO) { sum, h -> sum + BigDecimal(h.idealParts) },
                    chose.name, request.signature, request.documentRef.trim(), request.documentSha256, receivedOn, by.party, by.loginIssuer, by.loginSubject, now, made,
                    qes?.first, qes?.second?.signedHash?.lowercase(Locale.ROOT), artefact?.let { sha256Hex(it) }, qes?.second?.qualified, qes?.second?.trustedListIssuer,
                    qes?.second?.certificateValidAtSigning, qes?.second?.signedAt, qes?.let { true }, qes?.let { BALLOT_TEMPLATE },
                ),
            )
        }.sortedBy { it.id.toString() }                                                                      // the order a replay answers in
    }
}
