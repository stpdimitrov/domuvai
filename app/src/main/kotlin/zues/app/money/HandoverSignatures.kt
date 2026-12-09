package zues.app.money

import org.springframework.beans.factory.ObjectProvider
import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** The two sides of a fund handover (Rule: PM-FUND-010): the party handing over and the party taking over. */
enum class HandoverSide { OUTGOING, INCOMING }

/** A statement is issued and unsigned until both sides have signed its hash; then it is signed (Rule: PM-FUND-010, ADR-015 §2.3). */
enum class HandoverSigningStatus { ISSUED, SIGNED }

/** What the platform asks a qualified signature provider for (ADR-015 §2.2): a named party to sign a hash — the hash only, never the document. */
data class QesRequest(val hash: String, val signerPartyId: UUID)

/** What the provider returns: the hash it says was signed, its own signature artefact exactly as returned, and when. */
data class QesResult(val signedHash: String, val signature: String, val signedAt: Instant)

/**
 * The provider-neutral signing port (ADR-015 §2.4, Rule: PM-FUND-010): domain code asks it to have a named party sign a
 * hash and gets the signed result back; it never names the provider or sees its wire format. One adapter per provider
 * implements it — Evrotrust's is not built yet (no contract, no sandbox key, ADR-015 §6). With no adapter configured
 * there is no bean, and signing is refused as unavailable: a statement is never pretended signed.
 */
interface QesSigner {
    /** Who signed, as the record keeps it — the adapter's provider name. */
    val provider: String
    fun sign(request: QesRequest): QesResult
}

/** No signing adapter is configured (ADR-015 §2.6) → 503. */
class SigningUnavailable : RuntimeException("qualified signing is not available: no signature provider is configured (ADR-015)")

/** A side that has already signed, or a provider's signature over another hash than the statement's → 409; nothing is recorded. */
class SignatureRefused(message: String) : RuntimeException(message)

/** The sign-in's party is not the party the statement names on that side → 403. */
class NotTheNamedParty(message: String) : RuntimeException(message)

/** A side's signature, recorded beside its statement and never written into its basis (ADR-015 §2.5). Insert-only. */
@Table("fund_handover_signature")
data class HandoverSignatureRow(
    @Id val id: UUID,
    val statementId: UUID,
    val entranceId: UUID,
    val side: String,
    val signerParty: UUID,
    val signedHash: String,
    val provider: String,
    val signature: String,
    val signedAt: Instant,
    val recordedAt: Instant,
)

/** Reads only: a signature is written once, through the aggregate template, and never saved over or deleted. */
interface HandoverSignatureRepository : Repository<HandoverSignatureRow, UUID> {
    fun findByStatementId(statementId: UUID): List<HandoverSignatureRow>
}

/** One side's signature as read back. [signerPartyId] is null on an owner's copy, as the statement's parties are (PM-SEC-002, #253). */
data class HandoverSignatureView(
    val side: HandoverSide,
    val signerPartyId: UUID?,
    val signedHash: String,
    val provider: String,
    val signature: String,
    val signedAt: Instant,
)

/** A statement's signatures and whether it is signed: [status] is SIGNED only with both sides' (Rule: PM-FUND-010). */
data class HandoverSigning(val statementId: UUID, val basisHash: String, val signatures: List<HandoverSignatureView>) {
    val status: HandoverSigningStatus =
        if (signatures.map { it.side }.toSet() == HandoverSide.entries.toSet()) HandoverSigningStatus.SIGNED else HandoverSigningStatus.ISSUED

    /** Rule: PM-SEC-002 — as an owner reads it: every signature, nobody it names. */
    fun withoutParties() = copy(signatures = signatures.map { it.copy(signerPartyId = null) })
}

/**
 * Both parties sign the fund handover statement (Rule: PM-FUND-010; ADR-015): each side, separately, has the party the
 * statement names on it sign the statement's `basis_hash` through the signing port. At most one signature per side;
 * a signature over any other hash is refused and not recorded; a recorded one is never changed (PM-SEC-004).
 */
@Service
class HandoverSignatureService(
    private val handovers: FundHandoverService,
    private val signatures: HandoverSignatureRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val signers: ObjectProvider<QesSigner>,
    private val clock: Clock,
) {
    /**
     * Rule: PM-FUND-010 — [side]'s party signs the statement's hash. [signer] is the sign-in's party: it must be the one the
     * statement names on that side; null only with sign-in switched off, where the named party is taken as signing.
     */
    @Transactional
    fun sign(entranceId: UUID, statementId: UUID, side: HandoverSide, signer: UUID?): HandoverSigning {
        val issued = handovers.find(entranceId, statementId)                          // 404 if absent; refused if tampered
        val named = when (side) {
            HandoverSide.OUTGOING -> issued.statement.outgoingPartyId
            HandoverSide.INCOMING -> issued.statement.incomingPartyId
        } ?: throw NotTheNamedParty("the statement names no $side party")
        if (signer != null && signer != named) throw NotTheNamedParty("the $side side is signed by the party the statement names on it, and only by them")
        if (signatures.findByStatementId(statementId).any { it.side == side.name }) throw SignatureRefused("the $side side has already signed this statement")
        val port = signers.getIfAvailable() ?: throw SigningUnavailable()
        val result = port.sign(QesRequest(issued.basisHash, named))
        if (result.signedHash != issued.basisHash) {
            throw SignatureRefused("the provider returned a signature over another hash than the statement's — not recorded")
        }
        if (result.signature.isBlank()) throw SignatureRefused("the provider returned no signature — not recorded")
        aggregates.insert(
            HandoverSignatureRow(
                UUID.randomUUID(), statementId, entranceId, side.name, named, result.signedHash, port.provider, result.signature,
                result.signedAt.truncatedTo(ChronoUnit.MICROS), clock.instant().truncatedTo(ChronoUnit.MICROS),
            ),
        )
        return signing(entranceId, statementId)
    }

    /** Rule: PM-FUND-010 — the statement's signatures as recorded, and whether both sides have signed. */
    @Transactional(readOnly = true)
    fun signing(entranceId: UUID, statementId: UUID): HandoverSigning {
        val issued = handovers.find(entranceId, statementId)
        val recorded = signatures.findByStatementId(statementId)
            .sortedBy { HandoverSide.valueOf(it.side).ordinal }
            .map { HandoverSignatureView(HandoverSide.valueOf(it.side), it.signerParty, it.signedHash, it.provider, it.signature, it.signedAt) }
        return HandoverSigning(statementId, issued.basisHash, recorded)
    }
}
