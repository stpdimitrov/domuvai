package zues.app.compliance

import org.springframework.http.HttpStatus
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import zues.app.identity_org.WhoAsks
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/** A category of personal data the platform holds — one entry of the records-of-processing register (GDPR art. 30). */
enum class DataCategory { BOOK_ENTRIES, OCCUPANTS, LOGINS, MANAGEMENT_BODIES, VOTES_AND_PROXIES, PAYMENTS, DOCUMENTS, ACCESS_AUDIT }

/**
 * The GDPR art. 6 basis a purpose rests on. Not ours to choose: until counsel answers owner-question #787 every purpose
 * reads [PENDING_COUNSEL]. TODO(legal): PM-SEC-005 — the bases counsel names are added here, and set per purpose, then.
 */
enum class LegalBasis { PENDING_COUNSEL }

/** Why the data is processed, in the console's words, with the catalogue rules that require it and its legal basis. */
data class Purpose(val text: String, val rules: List<String>, val legalBasis: LegalBasis = LegalBasis.PENDING_COUNSEL)

/** One category: what it holds, and every purpose it is processed for (PM-SEC-005: a purpose attached to each category). */
data class RegisterEntry(val category: DataCategory, val holds: String, val purposes: List<Purpose>)

/** The register as an entrance's manager, board and controller read it — the same for every entrance, held in one place. */
data class ProcessingRegister(val entranceId: UUID, val on: LocalDate, val rule: String, val basisQuestion: String, val entries: List<RegisterEntry>)

/**
 * The records-of-processing register (Rule: PM-SEC-005): data in one place, read by nobody's table. [TABLES] says which
 * table holds which category, and [NO_PERSONAL_DATA] which tables hold none; a test reads every migration and fails on
 * a table that is in neither, so a new table of personal data cannot land without its category.
 */
object Register {
    const val RULE = "PM-SEC-005"
    const val BASIS_QUESTION = "#787"

    // Rule: PM-SEC-005
    val ENTRIES: List<RegisterEntry> = listOf(
        RegisterEntry(
            DataCategory.BOOK_ENTRIES, "собствениците и ползвателите, техните права върху обектите, декларациите им и уговорените между тях права",
            listOf(
                Purpose("воденето на книгата на етажната собственост", listOf("PM-BOOK-001", "PM-BOOK-002", "PM-BOOK-003", "PM-BOOK-006")),
                Purpose("кой участва в общото събрание и кой дължи разходите", listOf("PM-GA-012", "PM-FEE-002")),
                Purpose("доставката на събитията между модулите; доставените се пазят до изтичане на конфигурирания срок", listOf("PM-SEC-005")),
            ),
        ),
        RegisterEntry(
            DataCategory.OCCUPANTS, "членовете на домакинствата и месецът и годината им на раждане, временно пребиваващите, домашните животни и периодите на отсъствие",
            listOf(
                Purpose("разделите на книгата на етажната собственост", listOf("PM-BOOK-002", "PM-BOOK-005", "PM-BOOK-008")),
                Purpose("разпределянето на разходите на брой лица", listOf("PM-FEE-002")),
                Purpose("децата под шест години не се броят за разходите за управление и поддържане", listOf("PM-FEE-005")),
            ),
        ),
        RegisterEntry(
            DataCategory.LOGINS, "кой вход в системата на кое лице принадлежи, и кога е свързан или развързан",
            listOf(Purpose("достъп според ролята в етажната собственост", listOf("PM-SEC-001"))),
        ),
        RegisterEntry(
            DataCategory.MANAGEMENT_BODIES, "мандатите на управител, управителен съвет, контрольор и касиер, отказите, вписването на фирмата и отговорниците за задължения",
            listOf(
                Purpose("кой заема длъжност в органите на управление към дата", listOf("PM-GOV-002", "PM-GOV-004", "PM-SEC-011")),
                Purpose("календарът на законовите задължения", listOf("PM-SYS-011")),
                Purpose("основанието на задача от календара, записана преди шифроването, назовава проверяващия или издателя на техническия паспорт", listOf("PM-SYS-011", "PM-SEC-010")),
                Purpose("вписването на отказ да се участва в управителния съвет и законовото му основание, което може да е здравословно състояние", listOf("PM-GOV-009")),
                Purpose("договорът за управление на затворения комплекс и вписването му в Агенцията по вписванията", listOf("PM-ORG-006", "PM-ORG-007")),
                Purpose("подаването на данните на етажната собственост в общинския регистър и потвърждението му", listOf("PM-REG-001", "PM-REG-002", "PM-REG-008")),
                Purpose("каталогът на общите части на етажната собственост и кой е вписал всяка", listOf("PM-ORG-008")),
            ),
        ),
        RegisterEntry(
            DataCategory.VOTES_AND_PROXIES, "гласовете, писмените гласове, пълномощията, присъствието, проверката на самоличност, подписките и поканите",
            listOf(
                Purpose("кворумът и мнозинството на общото събрание", listOf("PM-GA-012")),
                Purpose("упълномощаването на представител", listOf("PM-GA-009")),
                Purpose("искането на собствениците за свикване", listOf("PM-GA-003")),
                Purpose("неизменимият запис на гласуването", listOf("PM-VOTE-014")),
                Purpose("точката за утвърждаване на неотложни работи повтаря описанието им, което може да назовава лице", listOf("PM-MNT-003")),
            ),
        ),
        RegisterEntry(
            DataCategory.PAYMENTS, "начисленията, плащанията, задълженията, опрощаванията, поканите за плащане, удостоверенията, сметките и предаването на фонда",
            listOf(
                Purpose("начисляването и събирането на разходите", listOf("PM-FEE-001", "PM-FEE-002", "PM-DEBT-001", "PM-DEBT-003")),
                Purpose("фондът „Ремонт и обновяване“", listOf("PM-FUND-001")),
                Purpose("доставката на събитията за плащанията между модулите; доставените се пазят до изтичане на конфигурирания срок", listOf("PM-SEC-005")),
            ),
        ),
        RegisterEntry(
            DataCategory.DOCUMENTS, "съхранените документи и тяхното съдържание",
            listOf(Purpose("неизменимото доказателство за правно значимите документи", listOf("PM-DOC-001", "PM-DOC-002"))),
        ),
        RegisterEntry(
            DataCategory.ACCESS_AUDIT, "кой какво е прочел, разкрил или вписал, и кога",
            listOf(
                Purpose("отчетността за достъпа до лични данни", listOf("PM-BOOK-007", "PM-SEC-003", "PM-SEC-004")),
                Purpose("изпълнението на исканията на субектите на данни в срок", listOf("PM-SEC-007")),
                Purpose("откриването на нарушенията на сигурността на личните данни и уведомяването за тях в срок", listOf("PM-SEC-008")),
            ),
        ),
    )

    /** The schemas whose every table is classified here: every schema a migration creates a table in. */
    val SCHEMAS: Set<String> = setOf("registry", "identity_org", "assembly", "money", "evidence", "compliance", "intake", "maintenance", "law", "policy", "agent", "app", "rail")

    /** Which tables hold which category. A table holding several sits under the one it exists for. */
    // Rule: PM-SEC-005
    val TABLES: Map<DataCategory, Set<String>> = mapOf(
        DataCategory.BOOK_ENTRIES to setOf("registry.party", "registry.title", "registry.unit", "registry.book_declaration", "registry.book_declaration_decision", "registry.owner_user_rights", "registry.party_entrance_tie",
            // The outbox (ADR-003): payloads of the events a listener takes, kept until purged ([OutboxRetention]). It sits here
            // for the most it holds — the owners' names and household counts of an adopted import (ImportCommitted); it also
            // holds the party that acted and their free text (DeviationTaken, ImportReverted, ImportCommitted's committedBy).
            // It carries payments too (PaymentPosted: unit and amount), registered as a purpose under PAYMENTS; a table sits under one category.
            "registry.event_publication",
        ),
        DataCategory.OCCUPANTS to setOf("registry.household_member", "registry.household_member_birth", "registry.temporary_occupant", "registry.animal", "registry.absence_declaration", "registry.zmdt_statement"),
        DataCategory.LOGINS to setOf("identity_org.login", "identity_org.login_act"),
        DataCategory.MANAGEMENT_BODIES to setOf(
            "compliance.statutory_task", "compliance.statutory_task_met",   // a basis of before SEC10-11 names an inspector or a passport's issuer (PM-SYS-011)
            "identity_org.management_mandate", "identity_org.mandate_act", "identity_org.board_service_refusal", "identity_org.pm_registration", "identity_org.pm_insurance", "identity_org.pm_data_agreement", "identity_org.staff_assignment", "identity_org.staff_assignment_act", "identity_org.delegated_powers", "identity_org.service_level", "compliance.task",
            "registry.management_contract", "registry.management_contract_clause",
            "identity_org.municipal_access", "identity_org.municipal_access_end", "identity_org.municipal_access_act",   // name the party given the municipality's export and the login that recorded it (PM-SEC-001)
            "identity_org.association_agreement", "identity_org.association_body", "identity_org.association_founder", "identity_org.association_bulstat", "compliance.filing_acknowledgement",
            "compliance.cashbox_report",   // names the controller who filed it (PM-GOV-007)
            "compliance.association_activity", "compliance.association_report_task",   // names the board member who answered (PM-REG-012)
            "assembly.agenda_removal",   // names who took the controller's report item off an agenda (PM-GOV-007)
            "compliance.founding_filing",   // names who recorded each founding step (PM-GOV-012)
            "compliance.filing_lodged",   // names who lodged a filing with its acknowledgement to follow (PM-REG-008)
            "compliance.obligation_record",   // names who reassigned an obligation or named its evidence (PM-MNT-006)
            "registry.party_contact_entry", "registry.container_application", "registry.container_acknowledgement",
            "registry.common_part_entry",   // names who entered each part of the catalogue of common parts (PM-ORG-008)
            "maintenance.work_order",   // the free text of the works, which may name or describe a person (PM-MNT-001)
            "maintenance.work_order_entry",   // names the manager or board member who recorded each step (PM-MNT-003)
            "maintenance.work_completion",   // names who recorded it, and the contractor — a sole trader is a person (PM-MNT-016)
            "maintenance.technical_passport",   // names who recorded it, and its issuer — an engineer may be a person (PM-MNT-005)
            "maintenance.repair_plan",   // names who recorded the version the assembly adopted (PM-MNT-015)
            "maintenance.asset", "maintenance.asset_contract", "maintenance.feature_profile",   // name who recorded them, and the contractor — a sole trader is a person (PM-MNT-007, PM-MNT-009)
            "maintenance.asset_inspection",   // names who recorded it, and the inspector — an inspector may be a person (PM-MNT-009)
            "maintenance.access_request", "maintenance.access_answer", "maintenance.access_escalation", "maintenance.access_mayor_request", "maintenance.access_mayor_order",   // name who recorded them, the unit asked into and an owner's refusal and its reason (PM-MNT-004)
            "maintenance.violation", "maintenance.violation_step",   // name who recorded them and the unit whose owner is said to have done the works (PM-MNT-011)
            "maintenance.energy_programme", "maintenance.energy_programme_stage",   // name who recorded them, and a stage's free-text note (PM-MNT-012)
            "maintenance.tender_setting", "maintenance.work_quote", "maintenance.tender_approval",   // name who recorded them; a quote its contractor — a sole trader is a person (PM-MNT-013)
            "maintenance.defect_report", "maintenance.defect_report_entry", "maintenance.defect_sla_setting",   // name the resident who reported, the unit and who recorded each step (PM-MNT-014)
            "maintenance.shared_facility", "maintenance.share_agreement", "maintenance.share_participant", "maintenance.joint_meeting_representative",   // name who recorded them, and each entrance's representatives at a joint meeting with their votes (PM-ORG-010)
        ),
        DataCategory.VOTES_AND_PROXIES to setOf(
            "assembly.pending_agenda_item",   // its text repeats a work order's description, which may name a person (PM-MNT-003)
            "assembly.vote", "assembly.absentee_ballot", "assembly.proxy", "assembly.attendance", "assembly.identity_verification",
            "assembly.petition", "assembly.petition_signature", "assembly.petition_unlock", "assembly.assembly", "assembly.notice_posting",
            "assembly.notice_send", "assembly.protocol_posting", "assembly.paper_protocol_posting", "assembly.merged_decision",
            "assembly.paper_decision", "assembly.protocol_archive", "assembly.execution_court_act", "assembly.expulsion_step", "assembly.remission_mark", "assembly.session", "assembly.agenda_item",
            "assembly.decision", "assembly.notice_release",   // who released an agent-drafted notice (PM-AI-002)
        ),
        DataCategory.PAYMENTS to setOf(
            "money.charge_line", "money.posting", "money.payment", "money.arrear", "money.remission", "money.dunning_step",
            "money.obligation_certificate", "money.enforcement_packet", "money.fund_account", "money.fund_disbursement",
            "money.fund_handover_statement", "money.fund_handover_signature", "money.fund_handover_paper_act", "money.monthly_report", "money.monthly_report_posting", "intake.fee_import",
            "intake.fee_sheet_reproduction",   // a go-live reproduction of a fee sheet: each unit's figures and who recorded it (PM-FEE-014)
            "money.monthly_report_correction",   // a corrected report snapshot names who issued it (PM-SYS-012)
            "money.posting_bgn_origin",   // the lev amount of a pre-2026 posting, beside it (PM-FEE-016)
            "money.charge_note",   // a credit or debit note on a unit's charge, its reason and who issued it (PM-FEE-015)
            "money.common_income", "money.common_income_use",   // the common parts' income and its uses, and who recorded them (PM-FEE-020)
            "rail.payment_intent",   // a payment a unit initiated into its entrance's fund: the unit and the amount (PM-FUND-004, ADR-007)
            "money.firm_invoice", "money.firm_posting",   // the firm's own invoices and ledger: the firm, the entrance billed and who issued it (PM-PMC-009)
        ),
        DataCategory.DOCUMENTS to setOf(
            "evidence.document", "evidence.blob", "evidence.handover_pack",
            "evidence.sealed_blob",   // an uploaded file, sealed under its entrance's key: it may carry anyone's personal data (PM-DOC-001, PM-SEC-010)
            "evidence.constative_protocol", "evidence.constative_protocol_signature",   // name who drew a protocol and who must sign and signed it (PM-DOC-003)
            "agent.proposal",   // a draft the assistant wrote for a human to release, and the login of the person who asked (PM-AI-002, PM-AI-006)
        ),
        DataCategory.ACCESS_AUDIT to setOf(
            "registry.book_access", "registry.book_disclosure", "registry.book_disclosure_unit", "assembly.vote_read", "assembly.minutes_read",
            "assembly.paper_decision_read", "assembly.protocol_archive_read", "money.obligation_certificate_log", "money.enforcement_packet_log", "evidence.deletion_log", "evidence.case_file_export",
            "identity_org.house_rules_act", "compliance.precondition_deviation", "compliance.filing_contact_read",
            "registry.condominium_identifier_entry",
            "policy.subject_request", "policy.subject_request_answer", "policy.personal_data_act", "policy.breach_incident", "policy.breach_report",
            "maintenance.shared_facility_disclosure",   // who of a participating entrance read the custodian's facility (PM-ORG-010, ADR-004 §4.4)
            "agent.capability_class_log",   // who made an assistant capability stricter for the entrance, and when (PM-AI-003)
            "agent.interaction",   // who asked the assistant what, what it was sent and answered, kept as evidence (PM-AI-007)
            "agent.interaction_release",   // who released an assistant's output, and where (PM-AI-007)
            "agent.escalation",   // who handed their interaction with the assistant to the manager, and when (PM-AI-011)
            "agent.escalation_read",   // who of the entrance read its escalations, and which (PM-SEC-004)
            "agent.escalation_mark",   // who of the entrance marked an escalation read or closed it, and when (PM-AI-011)
            "agent.interaction_read",   // who of the entrance read an interaction's evidence, which and when (PM-AI-007, PM-SEC-004)
            "agent.processing_mode_log",   // who set where the entrance's personal data may meet a model, and when (PM-AI-013)
            "agent.provider_agreement",   // who of the deployment recorded a model provider's processing agreement, and when (PM-AI-013)
            "compliance.demotion_notice_seen",   // who of the entrance saw a demotion notice, and when (PM-AI-014)
        ),
    )

    /**
     * The columns that hold personal data itself, `schema.table.column` (Rule: PM-SEC-005; ADR-017 §2.3): each is stored
     * only sealed, through the field cipher (PM-SEC-010), as `<column>_sealed bytea`. The register is the one home of
     * this list; a test keeps it and the migrations and the writes equal, both ways. Marked so far: a party's contacts
     * as entered, its current contact document, its name and its identity number, a temporary occupant's display name
     * and the officer named in a disclosure of the book; the name a fund account is held in; a handover signature, why a disbursement was urgent, an emergency or cancelled, why a charge or a report was corrected; the handover pack's archive and a document's signature validation reports, the older one too, which carry names; an uploaded file, who keeps a document's paper original and what a recorded breach was; in the assembly, who keeps a paper decision's and a protocol's original, a lawyer's bar registration, why a vote was corrected and why a report left an agenda, a paper decision's text and why it was corrected, why an item is necessary and a meeting urgent; the words of an agenda item and of a pending one; who signed a document; who composes a body of an association and the ground of a refusal to serve on the board; and, in the access rules' records, a data subject's request reference and what a recorded breach was. In maintenance, the names and free text listed below. In the book, an animal's passport number, a management contract's notary deed, the agreed owner–user terms and the reason of an answered declaration. In money also, what a management-fee invoice is for and the decision's text an enforcement packet copies. Each table's other personal columns follow, one module a slice.
     */
    val PERSONAL_FIELDS: Set<String> = setOf(
        "registry.party_contact_entry.phone", "registry.party_contact_entry.email", "registry.party.contact",
        "registry.party.full_name", "registry.party.id_value",
        "registry.temporary_occupant.display_name", "registry.book_disclosure.officer_name",
        // the book's remaining personal fields (SEC10-15). Left plaintext: book_disclosure.request_reference, the registry
        // number of the Ministry's own letter, which names no person
        "registry.animal.vet_passport_no", "registry.management_contract.notary_deed", "registry.management_contract_clause.note",
        "registry.owner_user_rights.terms",
        "registry.book_declaration_decision.reason",
        // SEC10-19 (#1383). Left plaintext: management_contract.entry_reference, the Registry Agency's number of an entry,
        // which names no person
        "registry.book_access.purpose", "registry.owner_user_rights.document_ref",
        "money.fund_account.holder_name",
        "money.fund_handover_signature.signature", "money.fund_disbursement.emergency_justification",
        "money.fund_disbursement.urgent_reason", "money.fund_disbursement.cancel_reason",
        "money.charge_note.reason", "money.monthly_report_correction.reason",
        "money.firm_invoice.description",
        // SEC10-23: the decision's text an enforcement packet's basis copies from the agenda item. Left plaintext: its
        // announcement's place (where the protocol was posted) and protocol reference, which name no person
        "money.enforcement_packet.decision_text",
        "evidence.handover_pack.archive", "evidence.document.signature_report",
        "evidence.sealed_blob.bytes", "evidence.document.paper_custodian", "evidence.document.breach_description",
        "evidence.document.signature_validation_report",
        "evidence.document.signed_by",
        // maintenance (SEC10-11): a meeting's representatives, contractors, inspectors and a passport's issuer — each may
        // be a person, a sole trader included — and the free text written about a defect, a violation, access or a stage
        "maintenance.joint_meeting_representative.name", "maintenance.asset_contract.contractor", "maintenance.asset_inspection.inspector",
        "maintenance.work_quote.contractor", "maintenance.work_completion.contractor", "maintenance.defect_report.description",
        // SEC10-17: a work order's description copies a defect's. Left plaintext: a passport measure's, an asset's and a
        // plan item's text (the building's works and equipment), a defect's common_part and a shared facility's name (places)
        "maintenance.work_order.description",
        "maintenance.violation.description", "maintenance.violation_step.note", "maintenance.access_answer.refusal_reason",
        "maintenance.access_escalation.note", "maintenance.energy_programme_stage.note", "maintenance.technical_passport.issuer",
        "assembly.paper_decision.custodian", "assembly.protocol_archive.custodian", "assembly.proxy.bar_registration",
        "assembly.vote.correction", "assembly.agenda_removal.reason",
        // free text that may name a person (SEC10-16)
        "assembly.paper_decision.decision_text", "assembly.paper_decision.correction_reason",
        "assembly.agenda_item.necessary_reason", "assembly.assembly.urgency_reason",
        // an agenda item's words, and a pending one's, which repeats a work order's description (SEC10-20). Left plaintext:
        // agenda_removal.text, only ever the template's own item, which code composes
        "assembly.agenda_item.text", "assembly.pending_agenda_item.text",
        // the agenda a notice states and the released notice's text, which repeat those words
        "assembly.notice_posting.stated_agenda", "assembly.notice_release.stated_agenda", "assembly.notice_release.content",
        // the agent's words and what it said back, its drafts, and a mode's reason (SEC10-10); its basis, retrieved ids
        // and the reasons code composes (interaction.reason, capability_class_log.reason) name no person, and stay plaintext
        // (SEC10-27: each one's hash is keyed under the key version that sealed it, as the released notice's are)
        "agent.interaction.prompt", "agent.interaction.question", "agent.interaction.reply", "agent.interaction.output",
        "agent.interaction.released", "agent.proposal.content", "agent.processing_mode_log.reason", "agent.escalation_mark.reason",   // why an escalation was closed (PM-AI-011)
        "policy.subject_request.reference", "policy.breach_incident.description",
        // who composes an association's body, and a named person's ground (health) for refusing to serve (SEC10-12); a
        // firm's insurance policy number and register number name no person, and stay plaintext
        "identity_org.association_body.composition", "identity_org.board_service_refusal.reason",
    )

    /** Tables the framework creates at start, not a migration: the outbox, in the first schema of the search path. */
    val FRAMEWORK_TABLES: Set<String> = setOf("registry.event_publication")

    /** Tables that name no person, no login and no unit: an entrance, its decisions, budgets, runs and idempotency keys. */
    val NO_PERSONAL_DATA: Set<String> = setOf(
        "registry.condominium", "registry.entrance", "registry.reverted_import",
        "assembly.protocol", "assembly.execution_task",
        "assembly.execution_due_recomputed", "assembly.standing_authorisation", "assembly.vote_request_key", "assembly.agenda_binding",
        "money.charge_run", "money.tariff_version", "money.budget", "money.annual_accounts", "money.fund_measure", "money.fund_request_key",
        "identity_org.house_rules_version", "compliance.sweep_run",
        "compliance.registry_filing", "compliance.demotion_notice", "compliance.escalation_notice", "maintenance.plaintext_left_log", "maintenance.passport_measure", "maintenance.repair_plan_item",
        "law.source_document", "law.source_retrieval", "law.review_task", "law.source_incident", "law.watch_item",   // the statute as published
        "money.plaintext_left_log",   // which bases the one-off sealing left as written: row ids, no value (PM-SEC-004)
        "assembly.plaintext_kept_log",   // which paper decisions keep plaintext in their hashed basis: ids only (PM-SEC-004)
        "agent.unkeyed_hash_log",   // which agent rows keep an unkeyed hash of their text, written before the keying: ids only (PM-SEC-004)
        "evidence.plaintext_purge_log",   // which rows the one-off command emptied of plaintext: ids, hashes and column names (PM-SEC-004)
        "registry.book_retention_pass",   // how many records each retention pass anonymised, per field group: counts only (PM-BOOK-010, PM-SEC-004)
        "app.entrance_key",   // an entrance's wrapped DEK and its KEK's id: the key that seals personal data, none itself (PM-SEC-010)
    )
}

/** The policy refused the reader → 403 naming the rule. */
class ProcessingRegisterForbidden(val ruleId: String) : RuntimeException("the processing register is read by the entrance's manager, board and controller")

/**
 * The register for an entrance (Rule: PM-SEC-005). Compliance reporting, so read by those who read its deviations
 * (READ_DEVIATIONS, PM-SYS-006) — its manager, board and controller; no access rule of its own.
 */
@Service
class ProcessingRegisterReading(private val policy: Policy, private val clock: Clock) {
    // Rule: PM-SEC-005
    fun of(entranceId: UUID, who: Asking): ProcessingRegister {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))               // the legal today (PM-SYS-004)
        val decision = policy.decide(who, Action.READ_DEVIATIONS, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed) throw ProcessingRegisterForbidden(decision.ruleId)
        return ProcessingRegister(entranceId, today, Register.RULE, Register.BASIS_QUESTION, Register.ENTRIES)
    }
}

@RestController
class ProcessingRegisterController(private val register: ProcessingRegisterReading, private val who: WhoAsks) {
    /** Every category of personal data held, each with its purposes, their rules and their legal basis (PM-SEC-005); 403 to anyone but the manager, board and controller. */
    // Rule: PM-SEC-005
    @GetMapping("/api/compliance/entrances/{entranceId}/processing-register")
    fun register(@PathVariable entranceId: UUID, signedIn: JwtAuthenticationToken?): ProcessingRegister = register.of(entranceId, who.of(signedIn))

    @ExceptionHandler(ProcessingRegisterForbidden::class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    fun onForbidden(e: ProcessingRegisterForbidden): Map<String, String> = mapOf("error" to e.message.orEmpty(), "rule" to e.ruleId)
}
