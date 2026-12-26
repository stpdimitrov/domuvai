package zues.app.money

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.policy.Login
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Who records a paper handover act (Rule: PM-GOV-018): the incoming keeper the statement names, or the administrator. */
enum class PaperRecordedAs { INCOMING, ADMINISTRATOR }

/** Who is recording, as the policy decided it: the sign-in's party and login. Null party only for the administrator. */
data class PaperRecorder(val recordedAs: PaperRecordedAs, val party: UUID?, val login: Login?)

/** The paper act: the statement's hash it covers, the reference of the document that evidences it, and the day it was signed. */
data class RecordPaperAct(val signedHash: String, val evidenceRef: String, val signedOn: LocalDate)

/** The outgoing side's paper signature of a handover act, beside the qualified one (ADR-015). Insert-only (PM-SEC-004). */
@Table("fund_handover_paper_act")
data class HandoverPaperActRow(
    @Id val id: UUID,
    val statementId: UUID,
    val entranceId: UUID,
    val signedHash: String,
    val evidenceRef: String,
    val signedOn: LocalDate,
    val recordedAs: String,
    val recordedByParty: UUID?,
    val loginIssuer: String?,
    val loginSubject: String?,
    val recordedOn: LocalDate,
    val recordedAt: Instant,
)

/** Reads only: an act is written once, through the aggregate template, and never saved over or deleted. */
interface HandoverPaperActRepository : Repository<HandoverPaperActRow, UUID> {
    fun findByStatementId(statementId: UUID): HandoverPaperActRow?
}

/** A paper act as read back. [recordedByParty] is null on an owner's copy, as the statement's parties are (PM-SEC-002). */
data class HandoverPaperActView(
    val id: UUID,
    val statementId: UUID,
    val signedHash: String,
    val evidenceRef: String,
    val signedOn: LocalDate,
    val recordedAs: PaperRecordedAs,
    val recordedByParty: UUID?,
    val recordedOn: LocalDate,
) {
    fun withoutParties() = copy(recordedByParty = null)

    companion object {
        fun of(row: HandoverPaperActRow) = HandoverPaperActView(
            row.id, row.statementId, row.signedHash, row.evidenceRef, row.signedOn, PaperRecordedAs.valueOf(row.recordedAs), row.recordedByParty, row.recordedOn,
        )
    }
}

/**
 * The outgoing side signed the handover act on paper (Rule: PM-GOV-018): with no qualified signature available, the
 * incoming keeper the statement names, or the administrator, records the paper act — the reference of the document
 * that evidences it and the statement's hash it covers. It counts as the outgoing side's signature for releasing the
 * open-handover block ([FundHandoverBlock]); the statement's own signing status (PM-FUND-010, both sides by QES) is not
 * changed. One per statement, never changed; who recorded it, as which and when is kept with it.
 */
@Service
class HandoverPaperActService(
    private val handovers: FundHandoverService,
    private val acts: HandoverPaperActRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val clock: Clock,
) {

    /** Rule: PM-GOV-018 — [by] is who the policy let record it; null only with sign-in switched off, recorded as the incoming side. */
    // Rule: PM-GOV-018
    @Transactional
    fun record(entranceId: UUID, statementId: UUID, command: RecordPaperAct, by: PaperRecorder?): HandoverPaperActView {
        val issued = handovers.find(entranceId, statementId)                          // 404 if absent; refused if tampered
        require(command.evidenceRef.isNotBlank()) { "a paper handover act names the document that evidences it (PM-GOV-018)" }
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        require(!command.signedOn.isAfter(today)) { "a paper handover act cannot be signed after today ($today)" }
        require(!command.signedOn.isBefore(issued.statement.handoverOn)) { "a paper handover act is signed on or after the handover day (${issued.statement.handoverOn})" }
        if (command.signedHash != issued.basisHash) throw SignatureRefused("the paper act covers another hash than the statement's — not recorded")
        val incoming = issued.statement.incomingPartyId
        val recorder = by ?: PaperRecorder(PaperRecordedAs.INCOMING, incoming, null)
        if (recorder.recordedAs == PaperRecordedAs.INCOMING && (recorder.party == null || recorder.party != incoming)) {
            throw NotTheNamedParty("a paper handover act is recorded by the incoming party the statement names, or by the administrator")
        }
        if (acts.findByStatementId(statementId) != null) throw SignatureRefused("a paper act is already recorded for this statement")
        val row = aggregates.insert(
            HandoverPaperActRow(
                UUID.randomUUID(), statementId, entranceId, issued.basisHash, command.evidenceRef.trim(), command.signedOn,
                recorder.recordedAs.name, recorder.party, recorder.login?.issuer, recorder.login?.subject, today,
                clock.instant().truncatedTo(ChronoUnit.MICROS),
            ),
        )
        return HandoverPaperActView.of(row)
    }

    /** Rule: PM-GOV-018 — the statement's paper act, if one is recorded. */
    @Transactional(readOnly = true)
    fun find(entranceId: UUID, statementId: UUID): HandoverPaperActView? {
        handovers.find(entranceId, statementId)
        return acts.findByStatementId(statementId)?.let(HandoverPaperActView::of)
    }
}
