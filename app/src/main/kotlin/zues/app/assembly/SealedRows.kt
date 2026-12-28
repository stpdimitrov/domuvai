package zues.app.assembly

import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.PlaintextToSeal
import java.security.MessageDigest
import java.sql.Timestamp
import java.util.Base64
import java.util.UUID

// Assembly's personal fields (PM-SEC-005, PM-SEC-010; ADR-017 §2.3): each is stored only sealed under its entrance's key.
internal val PAPER_DECISION_CUSTODIAN = PersonalField("assembly.paper_decision.custodian")
internal val ARCHIVE_CUSTODIAN = PersonalField("assembly.protocol_archive.custodian")
internal val BAR_REGISTRATION = PersonalField("assembly.proxy.bar_registration")
internal val VOTE_CORRECTION = PersonalField("assembly.vote.correction")
internal val REMOVAL_REASON = PersonalField("assembly.agenda_removal.reason")
internal val DECISION_TEXT = PersonalField("assembly.paper_decision.decision_text")
internal val CORRECTION_REASON = PersonalField("assembly.paper_decision.correction_reason")
internal val NECESSARY_REASON = PersonalField("assembly.agenda_item.necessary_reason")
internal val URGENCY_REASON = PersonalField("assembly.assembly.urgency_reason")
internal val AGENDA_TEXT = PersonalField("assembly.agenda_item.text")
internal val PENDING_TEXT = PersonalField("assembly.pending_agenda_item.text")
internal val POSTED_AGENDA = PersonalField("assembly.notice_posting.stated_agenda")
internal val RELEASED_AGENDA = PersonalField("assembly.notice_release.stated_agenda")
internal val RELEASED_CONTENT = PersonalField("assembly.notice_release.content")
/** The one label a stated agenda's blind index is made under, a posting's and a release's alike, so the two compare. */
private val AGENDA_INDEX = RELEASED_AGENDA

/**
 * The writes of assembly's rows that hold personal data, and the one way such a value is read back (Rule: PM-SEC-010).
 * A row handed in carries its value in plaintext and no sealed bytes; what is stored is the sealed value alone. A row
 * read back carries the sealed bytes — or, written before the cipher, its plaintext — and [open] answers either.
 */
interface AssemblyRows {
    /** [basisWith] gives the record's canonical basis around the custodian and the text as the basis may hold them: sealed, never plaintext. */
    fun insert(row: PaperDecision, basisWith: (keeper: String, text: String) -> String): PaperDecision

    /** The row as stored, its reason sealed: what a later save of it writes back. */
    fun insert(row: Assembly): Assembly
    fun insert(row: AgendaItem): AgendaItem
    fun insert(row: ProtocolArchive): ProtocolArchive
    fun insert(row: Vote): Vote
    fun insert(row: Proxy): Proxy
    /** [asRelease] is the sealed agenda of the release the posting is compared with: its index is made under that key version. */
    fun insert(row: NoticePosting, asRelease: ByteArray?): NoticePosting
    fun insert(row: NoticeRelease): NoticeRelease
    /** Whether the release's text, opened, is still the one its content hash is of (PM-AI-002). */
    fun holdsItsContent(row: NoticeRelease): Boolean
    fun open(entranceId: UUID, field: PersonalField, sealed: ByteArray?, plaintext: String?): String?

    // Rule: PM-SEC-010
    fun decisionText(row: PaperDecision): String = checkNotNull(open(row.entranceId, DECISION_TEXT, row.decisionTextSealed, row.decisionText))

    // Rule: PM-SEC-010
    fun itemText(row: AgendaItem): String = checkNotNull(open(row.entranceId, AGENDA_TEXT, row.textSealed, row.text))

    /** [row] with its words in plaintext, for the papers and notices that state them; never one to save back. */
    // Rule: PM-SEC-010
    fun opened(row: AgendaItem): AgendaItem = row.copy(text = itemText(row))

    /** [row] with the agenda it stated in plaintext, for those who may read the notice; never one to save back. */
    // Rule: PM-SEC-010
    fun opened(row: NoticePosting): NoticePosting = row.copy(statedAgenda = open(row.entranceId, POSTED_AGENDA, row.statedAgendaSealed, row.statedAgenda))

    // Rule: PM-SEC-010
    fun agendaStated(row: NoticeRelease): String? = open(row.entranceId, RELEASED_AGENDA, row.statedAgendaSealed, row.statedAgenda)
}

internal fun sha256Hex(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

@Component
class SealedAssemblyRows(private val jdbc: JdbcTemplate, private val cipher: FieldCipher, private val aggregates: JdbcAggregateTemplate) : AssemblyRows {

    // Rule: PM-SEC-010 — opened under the row's own entrance; a row not yet sealed is read as it stands
    override fun open(entranceId: UUID, field: PersonalField, sealed: ByteArray?, plaintext: String?): String? =
        sealed?.let { cipher.open(entranceId, field, it) } ?: plaintext

    // Rule: PM-SEC-010 — the basis is kept as long as the record, so it carries the sealed custodian and text; basis_hash covers it as stored
    // Rule: PM-SEC-004
    override fun insert(row: PaperDecision, basisWith: (keeper: String, text: String) -> String): PaperDecision {
        val sealedCustodian = cipher.seal(row.entranceId, PAPER_DECISION_CUSTODIAN, checkNotNull(row.custodian))
        val sealedText = cipher.seal(row.entranceId, DECISION_TEXT, checkNotNull(row.decisionText))
        val sealedReason = row.correctionReason?.let { cipher.seal(row.entranceId, CORRECTION_REASON, it) }
        fun inBasis(sealed: ByteArray) = "sealed:" + Base64.getEncoder().encodeToString(sealed)
        val basis = basisWith(inBasis(sealedCustodian), inBasis(sealedText))
        val stored = row.copy(
            basis = basis, basisHash = sha256Hex(basis), custodianSealed = sealedCustodian, decisionTextSealed = sealedText, correctionReasonSealed = sealedReason,
        )
        jdbc.update(
            """INSERT INTO assembly.paper_decision (id, entrance_id, decision_text_sealed, protocol_date, protocol_ref, archive_location, custodian_sealed,
                 basis, basis_hash, law_version, engine_version, login_issuer, login_subject, recorded_at, request_key_id, spending_purpose,
                 spending_ceiling_minor, stated_term, delegation_for_parts, delegation_majority_rule_id, deciding_body, supersedes,
                 correction_reason_sealed, item_type, item_for_parts, item_majority_rule_id)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            stored.id, stored.entranceId, sealedText, stored.protocolDate, stored.protocolRef, stored.archiveLocation, sealedCustodian,
            stored.basis, stored.basisHash, stored.lawVersion, stored.engineVersion, stored.loginIssuer, stored.loginSubject,
            Timestamp.from(stored.recordedAt), stored.requestKeyId, stored.spendingPurpose, stored.spendingCeilingMinor, stored.statedTerm,
            stored.delegationForParts, stored.delegationMajorityRuleId, stored.decidingBody, stored.supersedes, sealedReason,
            stored.itemType, stored.itemForParts, stored.itemMajorityRuleId,
        )
        return stored
    }

    // Rule: PM-SEC-010 — why the meeting is urgent is stored only sealed
    override fun insert(row: Assembly): Assembly = aggregates.insert(
        row.copy(urgencyReason = null, urgencyReasonSealed = row.urgencyReason?.let { cipher.seal(row.entranceId, URGENCY_REASON, it) }),
    )

    // Rule: PM-SEC-010 — the item's words and why it is necessary are stored only sealed; the row answered keeps the words
    override fun insert(row: AgendaItem): AgendaItem = aggregates.insert(
        row.copy(
            text = null, textSealed = cipher.seal(row.entranceId, AGENDA_TEXT, row.words),
            necessaryReason = null, necessaryReasonSealed = row.necessaryReason?.let { cipher.seal(row.entranceId, NECESSARY_REASON, it) },
        ),
    ).copy(text = row.text)

    // Rule: PM-SEC-010
    override fun insert(row: ProtocolArchive): ProtocolArchive {
        jdbc.update(
            """INSERT INTO assembly.protocol_archive (id, entrance_id, assembly_id, location, custodian_sealed, recorded_by, login_issuer,
                 login_subject, recorded_at, request_key_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            row.id, row.entranceId, row.assemblyId, row.location, cipher.seal(row.entranceId, ARCHIVE_CUSTODIAN, checkNotNull(row.custodian)),
            row.recordedBy, row.loginIssuer, row.loginSubject, Timestamp.from(row.recordedAt), row.requestKeyId,
        )
        return row
    }

    // Rule: PM-SEC-010
    override fun insert(row: Vote): Vote {
        jdbc.update(
            """INSERT INTO assembly.vote (id, entrance_id, assembly_id, agenda_item_id, session_no, party_id, unit_id, weight, choice,
                 channel, cast_at, reverses, correction_sealed, recorded_by, login_issuer, login_subject, request_key_id)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            row.id, row.entranceId, row.assemblyId, row.agendaItemId, row.sessionNo, row.partyId, row.unitId, row.weight, row.choice,
            row.channel, Timestamp.from(row.castAt), row.reverses, row.correction?.let { cipher.seal(row.entranceId, VOTE_CORRECTION, it) },
            row.recordedBy, row.loginIssuer, row.loginSubject, row.requestKeyId,
        )
        return row
    }

    // Rule: PM-SEC-010
    override fun insert(row: Proxy): Proxy {
        jdbc.update(
            """INSERT INTO assembly.proxy (id, entrance_id, assembly_id, principal_party_id, agent_party_id, agent_kind, scope, scope_items,
                 form, registered_at, login_issuer, login_subject, recorded_by, authorisation_hash, request_key_id, bar_registration_sealed)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
            row.id, row.entranceId, row.assemblyId, row.principalPartyId, row.agentPartyId, row.agentKind, row.scope, row.scopeItems,
            row.form, Timestamp.from(row.registeredAt), row.loginIssuer, row.loginSubject, row.recordedBy, row.authorisationHash,
            row.requestKeyId, row.barRegistration?.let { cipher.seal(row.entranceId, BAR_REGISTRATION, it) },
        )
        return row
    }

    // Rule: PM-SEC-010 — the agenda a posted notice stated is stored only sealed, its index beside it; the row answered keeps the words
    override fun insert(row: NoticePosting, asRelease: ByteArray?): NoticePosting {
        val agenda = checkNotNull(row.statedAgenda)
        val sealed = cipher.seal(row.entranceId, POSTED_AGENDA, agenda)
        val index = cipher.indexAs(row.entranceId, AGENDA_INDEX, agenda, asRelease ?: sealed)
        return aggregates.insert(row.copy(statedAgenda = null, statedAgendaSealed = sealed, statedAgendaHash = index)).copy(statedAgenda = agenda)
    }

    // Rule: PM-SEC-010 — the released text and its agenda are stored only sealed; the two hashes of the text, which a guessed
    // text would confirm after the key is destroyed, are kept keyed under the key version that sealed it (#1406)
    // Rule: PM-AI-002 — the hash is still of the exact content approved: equal to the proposed one only when unedited
    override fun insert(row: NoticeRelease): NoticeRelease {
        val content = checkNotNull(row.content)
        val agenda = checkNotNull(row.statedAgenda)
        val sealed = cipher.seal(row.entranceId, RELEASED_AGENDA, agenda)
        val contentSealed = cipher.seal(row.entranceId, RELEASED_CONTENT, content)
        return aggregates.insert(
            row.copy(
                content = null, contentSealed = contentSealed,
                proposedHash = keyed(row.entranceId, row.proposedHash, contentSealed),
                contentHash = keyed(row.entranceId, row.contentHash, contentSealed), hashKeyed = true,
                statedAgenda = null, statedAgendaSealed = sealed, statedAgendaHash = cipher.indexAs(row.entranceId, AGENDA_INDEX, agenda, sealed),
            ),
        ).copy(content = content, statedAgenda = agenda)
    }

    // Rule: PM-AI-002
    // Rule: PM-SEC-010
    override fun holdsItsContent(row: NoticeRelease): Boolean {
        val sha = sha256Hex(checkNotNull(open(row.entranceId, RELEASED_CONTENT, row.contentSealed, row.content)))
        return row.contentHash == if (row.hashKeyed) keyed(row.entranceId, sha, checkNotNull(row.contentSealed)) else sha
    }

    /** Keyed over the text's SHA-256, not the text: the blind index trims its value, and the hash is of the exact content. */
    // Rule: PM-SEC-010
    private fun keyed(entranceId: UUID, sha: String, contentSealed: ByteArray): String =
        cipher.indexAs(entranceId, RELEASED_CONTENT, sha, contentSealed).joinToString("") { "%02x".format(it) }
}

/** The agenda items taken off; why one was may name a person, so it is stored only sealed. */
@Repository
class AgendaRemovalStore(private val jdbc: JdbcClient, private val cipher: FieldCipher) {

    // Rule: PM-SEC-010 — why it was taken off is stored only sealed
    fun add(entranceId: UUID, removed: RemovedAgendaItem, by: Actor) {
        jdbc.sql(
            """INSERT INTO assembly.agenda_removal
               (agenda_item_id, entrance_id, assembly_id, ordinal, text, template_ref, reason_sealed, removed_by, login_issuer, login_subject, removed_at)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
        ).params(
            removed.agendaItemId, entranceId, removed.assemblyId, removed.ordinal, removed.text, removed.templateRef, cipher.seal(entranceId, REMOVAL_REASON, removed.reason),
            removed.removedBy, by.loginIssuer, by.loginSubject, Timestamp.from(removed.removedAt),
        ).update()
    }

    fun of(assemblyId: UUID): List<RemovedAgendaItem> =
        jdbc.sql("SELECT * FROM assembly.agenda_removal WHERE assembly_id = ? ORDER BY removed_at, agenda_item_id").param(assemblyId)
            .query { rs, _ ->
                RemovedAgendaItem(
                    rs.getObject("agenda_item_id", UUID::class.java), rs.getObject("assembly_id", UUID::class.java), rs.getInt("ordinal"),
                    rs.getString("text"), rs.getString("template_ref"),
                    // Rule: PM-SEC-010 — opened under the row's own entrance; a row not yet sealed is read as it stands
                    rs.getBytes("reason_sealed")?.let { cipher.open(rs.getObject("entrance_id", UUID::class.java), REMOVAL_REASON, it) } ?: rs.getString("reason"),
                    rs.getObject("removed_by", UUID::class.java),
                    rs.getTimestamp("removed_at").toInstant(),
                )
            }.list()
}

/**
 * Keeps the pending items, added to and never changed — the database sees to that; an agenda item says which one it
 * carries. Their words repeat what another module wrote and may name a person, so they are stored only sealed.
 */
@Repository
class PendingAgendaStore(private val jdbc: JdbcClient, private val cipher: FieldCipher) {

    // Rule: PM-SEC-010
    fun add(entranceId: UUID, item: PendingAgendaItem) {
        jdbc.sql("INSERT INTO assembly.pending_agenda_item (id, entrance_id, source_ref, text_sealed, rule_id, recorded_at) VALUES (?, ?, ?, ?, ?, ?)")
            .params(item.pendingItemId, entranceId, item.sourceRef, cipher.seal(entranceId, PENDING_TEXT, item.text), item.rule, Timestamp.from(item.proposedAt)).update()
    }

    private val select = """
        SELECT p.id, p.source_ref, p.text, p.text_sealed, p.rule_id, p.recorded_at, a.assembly_id, a.id AS agenda_item_id
          FROM assembly.pending_agenda_item p LEFT JOIN assembly.agenda_item a ON a.pending_item_id = p.id
         WHERE p.entrance_id = ?"""

    fun all(entranceId: UUID): List<PendingAgendaItem> =
        jdbc.sql("$select ORDER BY p.recorded_at, p.id").param(entranceId).query { rs, _ ->
            PendingAgendaItem(
                rs.getObject("id", UUID::class.java), rs.getString("source_ref"),
                // Rule: PM-SEC-010 — opened under the entrance's key; a row not yet sealed is read as it stands
                rs.getBytes("text_sealed")?.let { cipher.open(entranceId, PENDING_TEXT, it) } ?: rs.getString("text"), rs.getString("rule_id"),
                rs.getTimestamp("recorded_at").toInstant(), rs.getObject("assembly_id", UUID::class.java), rs.getObject("agenda_item_id", UUID::class.java),
            )
        }.list()
}

/**
 * Assembly's personal values written in plaintext before the field cipher (PM-SEC-010, ADR-017 §2.3), sealed in place by
 * the one-off `DOMUVAI_SEAL_EXISTING=1` command — once each. A second run finds none. A paper decision's basis recorded
 * before this repeats its text (and, older, the custodian's name) in plaintext: basis_hash covers those bytes and the row
 * is append-only (PM-SEC-004), so it is left as it is and its id is entered in assembly.plaintext_kept_log. So is the id
 * of a notice release whose hashes of the released text are not keyed.
 */
@Component
class AssemblyFieldsToSeal(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : PlaintextToSeal {
    override val what = "assembly (paper_decision.custodian, .decision_text, .correction_reason, protocol_archive.custodian, proxy.bar_registration, " +
        "vote.correction, agenda_removal.reason, agenda_item.necessary_reason, assembly.urgency_reason, agenda_item.text, pending_agenda_item.text, " +
        "notice_posting.stated_agenda, notice_release.content, .stated_agenda)"

    private class Plain(val id: UUID, val entranceId: UUID, val value: String)

    // Rule: PM-SEC-010
    @Transactional
    override fun sealExisting(): Int {
        val run = UUID.randomUUID()
        return each("assembly.paper_decision", "id", "custodian") {
            jdbc.update(
                "UPDATE assembly.paper_decision SET custodian = NULL, custodian_sealed = ? WHERE id = ? AND custodian_sealed IS NULL",
                sealedAndOpened(it, PAPER_DECISION_CUSTODIAN), it.id,
            )
        } + each("assembly.protocol_archive", "id", "custodian") {
            jdbc.update(
                "UPDATE assembly.protocol_archive SET custodian = NULL, custodian_sealed = ? WHERE id = ? AND custodian_sealed IS NULL",
                sealedAndOpened(it, ARCHIVE_CUSTODIAN), it.id,
            )
        } + each("assembly.proxy", "id", "bar_registration") {
            jdbc.update(
                "UPDATE assembly.proxy SET bar_registration = NULL, bar_registration_sealed = ? WHERE id = ? AND bar_registration_sealed IS NULL",
                sealedAndOpened(it, BAR_REGISTRATION), it.id,
            )
        } + each("assembly.vote", "id", "correction") {
            jdbc.update(
                "UPDATE assembly.vote SET correction = NULL, correction_sealed = ? WHERE id = ? AND correction_sealed IS NULL",
                sealedAndOpened(it, VOTE_CORRECTION), it.id,
            )
        } + each("assembly.agenda_removal", "agenda_item_id", "reason") {
            jdbc.update(
                "UPDATE assembly.agenda_removal SET reason = NULL, reason_sealed = ? WHERE agenda_item_id = ? AND reason_sealed IS NULL",
                sealedAndOpened(it, REMOVAL_REASON), it.id,
            )
        } + each("assembly.paper_decision", "id", "decision_text") {
            // Rule: PM-SEC-004 — this row's basis repeats the text and is hashed: it stays, and the row is named
            jdbc.update(
                "INSERT INTO assembly.plaintext_kept_log (id, run_id, run_at, entrance_id, what, row_id) VALUES (?, ?, now(), ?, 'assembly.paper_decision.basis', ?)",
                UUID.randomUUID(), run, it.entranceId, it.id,
            )
            jdbc.update(
                "UPDATE assembly.paper_decision SET decision_text = NULL, decision_text_sealed = ? WHERE id = ? AND decision_text_sealed IS NULL",
                sealedAndOpened(it, DECISION_TEXT), it.id,
            )
        } + each("assembly.paper_decision", "id", "correction_reason") {
            jdbc.update(
                "UPDATE assembly.paper_decision SET correction_reason = NULL, correction_reason_sealed = ? WHERE id = ? AND correction_reason_sealed IS NULL",
                sealedAndOpened(it, CORRECTION_REASON), it.id,
            )
        } + each("assembly.agenda_item", "id", "necessary_reason") {
            jdbc.update(
                "UPDATE assembly.agenda_item SET necessary_reason = NULL, necessary_reason_sealed = ? WHERE id = ? AND necessary_reason_sealed IS NULL",
                sealedAndOpened(it, NECESSARY_REASON), it.id,
            )
        } + each("assembly.assembly", "id", "urgency_reason") {
            jdbc.update(
                "UPDATE assembly.assembly SET urgency_reason = NULL, urgency_reason_sealed = ? WHERE id = ? AND urgency_reason_sealed IS NULL",
                sealedAndOpened(it, URGENCY_REASON), it.id,
            )
        } + each("assembly.agenda_item", "id", "text") {
            jdbc.update(
                "UPDATE assembly.agenda_item SET text = NULL, text_sealed = ? WHERE id = ? AND text_sealed IS NULL",
                sealedAndOpened(it, AGENDA_TEXT), it.id,
            )
        } + each("assembly.pending_agenda_item", "id", "text") {
            jdbc.update(
                "UPDATE assembly.pending_agenda_item SET text = NULL, text_sealed = ? WHERE id = ? AND text_sealed IS NULL",
                sealedAndOpened(it, PENDING_TEXT), it.id,
            )
        } + each("assembly.notice_posting", "id", "stated_agenda") {
            jdbc.update(
                "UPDATE assembly.notice_posting SET stated_agenda = NULL, stated_agenda_sealed = ?, stated_agenda_hash = ? WHERE id = ? AND stated_agenda_sealed IS NULL",
                sealedAndOpened(it, POSTED_AGENDA), cipher.index(it.entranceId, AGENDA_INDEX, it.value), it.id,
            )
        } + sealReleases().also { keepUnkeyedHashes(run) }
    }

    /** A release hashed before the hashes were keyed keeps them: the row is append-only (PM-AI-002), so it is named once. */
    // Rule: PM-SEC-010
    // Rule: PM-SEC-004
    private fun keepUnkeyedHashes(run: UUID) {
        jdbc.update(
            """INSERT INTO assembly.plaintext_kept_log (id, run_id, run_at, entrance_id, what, row_id)
               SELECT gen_random_uuid(), ?, now(), entrance_id, 'assembly.notice_release.content_hash', id
                 FROM assembly.notice_release WHERE NOT hash_keyed
               ON CONFLICT (what, row_id) DO NOTHING""",
            run,
        )
    }

    /** A release takes one update, so its text and its agenda are sealed together. */
    // Rule: PM-SEC-010
    private fun sealReleases(): Int {
        val plain = jdbc.query(
            "SELECT id, entrance_id, content, stated_agenda FROM assembly.notice_release WHERE content IS NOT NULL ORDER BY 1 FOR UPDATE",
            { rs, _ ->
                val id = rs.getObject(1, UUID::class.java)
                val entranceId = rs.getObject(2, UUID::class.java)
                Plain(id, entranceId, rs.getString(3)) to Plain(id, entranceId, rs.getString(4))
            },
        )
        plain.forEach { (content, agenda) ->
            val updated = jdbc.update(
                """UPDATE assembly.notice_release SET content = NULL, content_sealed = ?, stated_agenda = NULL, stated_agenda_sealed = ?,
                     stated_agenda_hash = ? WHERE id = ? AND content_sealed IS NULL""",
                sealedAndOpened(content, RELEASED_CONTENT), sealedAndOpened(agenda, RELEASED_AGENDA), cipher.index(agenda.entranceId, AGENDA_INDEX, agenda.value), content.id,
            )
            check(updated == 1) { "assembly.notice_release ${content.id} was not sealed: the table let no change through; nothing is sealed" }
        }
        return plain.size
    }

    private fun each(table: String, key: String, column: String, seal: (Plain) -> Int): Int {
        val plain = jdbc.query(
            "SELECT $key, entrance_id, $column FROM $table WHERE $column IS NOT NULL ORDER BY 1 FOR UPDATE",
            { rs, _ -> Plain(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getString(3)) },
        )
        // a row nothing was changed for stops the command, and the transaction rolls every row back
        plain.forEach { check(seal(it) == 1) { "$table ${it.id} was not sealed: the table let no change through; nothing is sealed" } }
        return plain.size
    }

    /** Sealed, and opened again before the plaintext is let go: a value that does not round-trip stops the command. */
    // Rule: PM-SEC-010
    private fun sealedAndOpened(row: Plain, field: PersonalField): ByteArray = cipher.seal(row.entranceId, field, row.value).also {
        check(cipher.open(row.entranceId, field, it) == row.value) { "a sealed ${field.qualified} of entrance ${row.entranceId} does not open to what was sealed; nothing is emptied" }
    }
}
