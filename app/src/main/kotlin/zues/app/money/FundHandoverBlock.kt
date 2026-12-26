package zues.app.money

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.identity_org.EndedKeeping
import zues.app.identity_org.EndedMandates
import java.time.LocalDate
import java.util.UUID

/** A fund payment or closing refused while a keeper's handover is open (Rule: PM-GOV-018) → 409. */
class HandoverOpen(message: String) : RuntimeException(message)

/**
 * An open handover blocks paying out of the fund (Rule: PM-GOV-018, PM-FUND-010; owner, 2026-12-26). A keeping of the
 * book and fund that has ended on record ([EndedMandates] — identity_org's published answer) stays open until a
 * handover statement naming its holder as the outgoing side, handed over on or after the office's first day, carries
 * the outgoing side's signature over that statement's own hash — qualified (ADR-015), or a paper act recorded with its
 * evidence ([HandoverPaperActService]). Only a keeping ended on or after the configured cut-over day counts. While one is open, no disbursement is signed off or
 * paid out; it is released once that signature is recorded. A statement recorded but not signed by the outgoing side
 * does not release it, nor does a statement of an earlier term or another party. Read from money's own tables and
 * identity_org's published API only. Closing the fund is to pass the same check once it is built (no such operation yet).
 */
@Service
class FundHandoverBlock(
    private val ended: EndedMandates,
    private val statements: FundHandoverRepository,
    private val signatures: HandoverSignatureRepository,
    private val paperActs: HandoverPaperActRepository,
    /** The day the block takes effect: a product cut-over of the deployment, not law. A keeping ended before it is not retro-blocked. */
    @Value("\${domuvai.money.handover-block-from}") private val blockFrom: LocalDate,
) {

    /** Rule: PM-GOV-018 — the keepings of [entranceId] ended by [on] whose handover the outgoing side has not signed. */
    // Rule: PM-GOV-018
    @Transactional(readOnly = true)
    fun open(entranceId: UUID, on: LocalDate): List<EndedKeeping> {
        val keepings = ended.endedBy(entranceId, on).filterNot { it.endedOn.isBefore(blockFrom) }
        if (keepings.isEmpty()) return emptyList()
        val all = statements.findByEntranceIdOrderByIssuedAtDesc(entranceId)
        return keepings.filterNot { k ->
            all.any { s -> s.outgoingParty == k.partyId && !s.handoverOn.isBefore(k.validFrom) && signedByOutgoing(s) }
        }
    }

    /** Rule: PM-GOV-018 — refuses [act] while any handover of [entranceId] is open on [on], naming each one. */
    // Rule: PM-GOV-018
    fun refuseWhileOpen(entranceId: UUID, on: LocalDate, act: String) {
        val open = open(entranceId, on)
        if (open.isEmpty()) return
        val named = open.joinToString("; ") { "mandate ${it.mandateId} of party ${it.partyId}, ended on ${it.endedOn}" }
        throw HandoverOpen("the fund cannot $act while a handover is open — the outgoing side has not signed the handover act ($named) (PM-GOV-018)")
    }

    // Rule: PM-FUND-010
    private fun signedByOutgoing(s: FundHandoverRow) =
        paperActs.findByStatementId(s.id)?.signedHash == s.basisHash ||
            signatures.findByStatementId(s.id).any { it.side == HandoverSide.OUTGOING.name && it.signerParty == s.outgoingParty && it.signedHash == s.basisHash }
}
