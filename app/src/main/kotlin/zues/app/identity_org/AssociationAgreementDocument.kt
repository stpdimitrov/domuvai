package zues.app.identity_org

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.Language
import zues.kernel.assertStatutoryLanguage
import zues.kernel.toSofiaDate
import java.security.MessageDigest
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/** The agreement's document as evidence keeps it: its id and the hash of its bytes. */
data class AgreementDocument(val documentId: UUID, val contentHash: String)

/** The association agreement's document as generated: the agreement it was drawn from, the document, and whether this call stored it. */
data class GeneratedAgreement(val agreementId: UUID, val documentId: UUID, val contentHash: String, val stored: Boolean)

/**
 * Where the agreement's document is kept (Rule: PM-GOV-013): evidence, which answers it through its published API. Declared
 * here, answered there — evidence already names this module, so this module cannot name it back (ADR-003).
 */
interface AssociationAgreementDocuments {
    /** The latest version stored of the agreement's document, null while none is. */
    fun latest(entranceId: UUID, agreementId: UUID): AgreementDocument?

    /** Stores [content] as the agreement's document, authored by [author], a new version of [supersedes] where one is named. */
    fun store(entranceId: UUID, agreementId: UUID, content: ByteArray, author: UUID, supersedes: UUID?): AgreementDocument
}

/** The stored agreement lacks a field the rule says it records: no document is generated → 409 naming the fields. */
class AssociationAgreementIncomplete(val missing: List<String>) :
    RuntimeException("the association agreement does not record ${missing.joinToString(", ")} (PM-GOV-013)")

/** The sign-in may not generate the agreement's document → 403 naming the rule. */
class AgreementGenerationRefused(val ruleId: String, message: String) : RuntimeException(message)

/**
 * The fields the rule says the agreement records that the stored one leaves blank (Rule: PM-GOV-013): its name, seat,
 * purpose, decision-making order, and the composition and mandate of each of its bodies — at least one body. Pure.
 */
// Rule: PM-GOV-013
fun missingAgreementFields(a: AssociationAgreement): List<String> = buildList {
    if (a.name.isBlank()) add("name")
    if (a.seat.isBlank()) add("seat")
    if (a.purpose.isBlank()) add("purpose")
    if (a.decisionOrder.isBlank()) add("decisionOrder")
    if (a.bodies.isEmpty()) add("bodies")
    a.bodies.forEachIndexed { i, b ->
        if (b.name.isBlank()) add("bodies[$i].name")
        if (b.composition.isBlank()) add("bodies[$i].composition")
        if (b.mandate.isBlank()) add("bodies[$i].mandate")
    }
}

/**
 * The agreement's text (Rule: PM-GOV-013), laid out from the stored fields and nothing else: no clause is written that the
 * founders did not agree. A statutory document, so Bulgarian only (Rule: PM-SYS-003). The same agreement renders the same
 * bytes. Pure.
 */
// Rule: PM-GOV-013
// Rule: PM-SYS-003
fun renderAssociationAgreement(language: Language, a: AssociationAgreement): ByteArray {
    assertStatutoryLanguage(language)
    missingAgreementFields(a).takeIf { it.isNotEmpty() }?.let { throw AssociationAgreementIncomplete(it) }
    return buildString {
        append("СПОРАЗУМЕНИЕ ЗА СЪЗДАВАНЕ НА СДРУЖЕНИЕ НА СОБСТВЕНИЦИТЕ\n")
        append("по чл. 28 от Закона за управление на етажната собственост\n\n")
        append("Етажна собственост (вход): ${a.entranceId}\n")
        append("Дата на споразумението: ${a.agreedOn}\n\n")
        append("1. Наименование: ${a.name}\n")
        append("2. Седалище: ${a.seat}\n")
        append("3. Цел: ${a.purpose}\n")
        append("4. Ред за вземане на решения: ${a.decisionOrder}\n")
        append("5. Органи на сдружението:\n")
        a.bodies.forEachIndexed { i, b ->
            append("  5.${i + 1}. ${b.name}\n")
            append("       Състав: ${b.composition}\n")
            append("       Мандат: ${b.mandate}\n")
        }
        append("\nУчредители (лица в регистъра) и идеалните им части: ${a.foundersPct.toPlainString()}%\n")
        a.founders.forEach { append("  ${it.partyId}: ${it.idealPartsPct.toPlainString()}% — подпис: ____________\n") }
    }.toByteArray(Charsets.UTF_8)
}

/**
 * The association agreement generated from the stored agreement (Rule: PM-GOV-013) and kept as evidence with its hash, by
 * the manager or the board — who record the association's founding evidence (PM-GOV-012), by that policy line — each a
 * registered person, the document's author. Generated again, the same agreement gives the same bytes: the document already
 * stored is returned, nothing stored twice. Serves BOTH modes.
 */
@Service
class AssociationAgreementGeneration(
    private val store: AssociationStore,
    private val documents: AssociationAgreementDocuments,
    private val policy: Policy,
    private val clock: Clock,
) {
    // Rule: PM-GOV-013
    // Rule: PM-SYS-003
    @Transactional
    fun generate(by: Asking, entranceId: UUID, language: Language?): GeneratedAgreement {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        val decision = policy.decide(by, Action.FILE_FOUNDING_EVIDENCE, Resource.OfEntrance(entranceId), today)
        if (by.login == null || !decision.allowed) throw AgreementGenerationRefused(decision.ruleId, "refused by the policy (${decision.ruleId})")
        val author = by.party ?: throw AgreementGenerationRefused(decision.ruleId, "the agreement's document is generated by a registered person")
        val agreement = store.of(entranceId) ?: throw NoSuchElementException("the entrance has no association agreement recorded")
        val text = renderAssociationAgreement(language ?: Language.BG, agreement)
        val latest = documents.latest(entranceId, agreement.agreementId)
        if (latest?.contentHash == sha256(text)) return GeneratedAgreement(agreement.agreementId, latest.documentId, latest.contentHash, stored = false)
        val doc = documents.store(entranceId, agreement.agreementId, text, author, latest?.documentId)
        return GeneratedAgreement(agreement.agreementId, doc.documentId, doc.contentHash, stored = true)
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
