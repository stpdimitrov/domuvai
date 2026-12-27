package zues.app.agent

import org.springframework.stereotype.Component
import zues.app.assembly.NoticeDraft
import zues.app.assembly.NOTICE_KIND
import zues.app.assembly.NoticeDrafts
import java.util.UUID

/**
 * Assembly's [NoticeDrafts] port, answered from the published [Proposals] (ADR-016 §2.4 step 2): the stored proposal,
 * read in the asker's scope — row-level security hides another entrance's. A read: nothing is written.
 */
@Component
class ProposedNoticeDrafts(private val proposals: Proposals) : NoticeDrafts {
    // Rule: PM-AI-002
    // Rule: PM-AI-006
    override fun find(proposalId: UUID): NoticeDraft? = proposals.find(proposalId)?.let(::draft)

    // Rule: PM-AI-002
    // Rule: PM-AI-006
    override fun citing(entranceId: UUID, sourceId: UUID): List<NoticeDraft> = proposals.citing(entranceId, NOTICE_KIND, sourceId).map(::draft)

    private fun draft(it: StoredProposal) = NoticeDraft(
        it.id, it.entranceId, it.targetKind, it.capability.name, it.content, it.contentHash, it.grounding.canonical(), it.basisHash,
        it.lawVersion, it.engineVersion, it.createdAt,
    )
}
