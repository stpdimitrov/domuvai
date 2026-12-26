package zues.app.evidence

import org.springframework.stereotype.Component
import zues.app.identity_org.AgreementDocument
import zues.app.identity_org.AssociationAgreementDocuments
import java.util.UUID

/**
 * The association agreement's document kept here (Rule: PM-GOV-013), as identity_org asks through its port: a typed
 * ASSOCIATION_AGREEMENT of `association:<agreement id>`, stored through [Documents] like any other, never changed.
 */
@Component
class AssociationAgreementFiling(private val documents: Documents) : AssociationAgreementDocuments {

    // Rule: PM-GOV-013
    override fun latest(entranceId: UUID, agreementId: UUID): AgreementDocument? =
        documents.exportCaseFile(entranceId, ref(agreementId)).filter { it.kind == DocumentKind.ASSOCIATION_AGREEMENT }
            .maxByOrNull { it.versionNo }?.let { AgreementDocument(it.id, it.contentHash) }

    // Rule: PM-GOV-013
    // Rule: PM-DOC-001
    override fun store(entranceId: UUID, agreementId: UUID, content: ByteArray, author: UUID, supersedes: UUID?): AgreementDocument =
        documents.store(
            StoreDocument(entranceId, ref(agreementId), DocumentKind.ASSOCIATION_AGREEMENT.name, "text/plain", content, author, supersedes = supersedes),
        ).let { AgreementDocument(it.id, it.contentHash) }

    private fun ref(agreementId: UUID) = "association:$agreementId"
}
