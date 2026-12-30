package zues.app.money

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.MapperFeature
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.databind.json.JsonMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.module.kotlin.kotlinModule
import org.springframework.data.annotation.Id
import org.springframework.data.annotation.ReadOnlyProperty
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.PlaintextToSeal
import zues.app.assembly.GaDecisions
import zues.app.identity_org.PartyNames
import zues.app.policy.Asking
import zues.app.registry.Units
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.Base64
import java.util.UUID

/**
 * An issued чл. 410 ГПК application packet (Rule: PM-DEBT-003, PM-DEBT-004) — immutable; its contents are its basis,
 * frozen at issue, with the decision's text sealed in it (PM-SEC-010).
 */
@Table("enforcement_packet")
data class EnforcementPacketRow(
    @Id val id: UUID,
    val entranceId: UUID,
    val unitId: UUID,
    val decisionId: String,
    val issuedOn: LocalDate,
    val claimMinor: Long,
    val basis: JsonbValue,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val idempotencyKey: String,
    val issuedBy: UUID?,
    @ReadOnlyProperty val issuedAt: Instant? = null,
)

interface EnforcementPacketRepository : ListCrudRepository<EnforcementPacketRow, UUID> {
    fun findByEntranceIdAndIdempotencyKey(entranceId: UUID, idempotencyKey: String): EnforcementPacketRow?
    fun findByUnitId(unitId: UUID): List<EnforcementPacketRow>
}

/** One entry of the packets' log (Rule: PM-DEBT-003, PM-SEC-004): an issue or a read, by whom, allowed by which rule. Insert-only. */
@Table("enforcement_packet_log")
data class EnforcementPacketLogRow(
    @Id val id: UUID,
    val entranceId: UUID,
    val unitId: UUID,
    val packetId: UUID?,
    val act: String,
    val actor: UUID?,
    val loginIssuer: String?,
    val loginSubject: String?,
    val ruleId: String,
    @ReadOnlyProperty val at: Instant? = null,
)

/** A packet refused (Rule: PM-DEBT-004): what it would lack — the announcement act, a passed decision, a debtor, a claim. */
class PacketRefused(message: String) : RuntimeException(message)

/** The decision the debtor failed to comply with (PM-DEBT-004): its canonical id, text, the day it was taken. */
data class PacketDecision(val decisionId: String, val text: String, val takenOn: String, val protocolRef: String?)

/** The decision's tally as recorded (PM-DEBT-003): exact decimals as text, never floats (ADR-006). */
data class PacketTally(
    val majorityRuleId: String, val denominator: String, val comparison: String, val thresholdPct: String, val represented: String,
    val forParts: String, val againstParts: String, val abstainParts: String, val merged: Boolean, val basisHash: String,
)

/** The evidence of the decision's announcement (PM-DEBT-004): the recorded act of posting its protocol. */
data class PacketAnnouncement(val postedOn: String, val place: String?, val recordedBy: UUID, val recordedAt: String)

/**
 * A debtor (PM-DEBT-004): an owner who owes a claimed item (PM-DEBT-012), by party and title share — frozen. [name] is not frozen:
 * it is served from the book at each reading, and each serving is entered in the book's access log (PM-BOOK-007).
 */
data class PacketDebtor(val partyId: UUID, val share: String, val name: String? = null)

/**
 * One item of the claim (PM-DEBT-004): a debt still open on the issue day and past its due day, or the part of it
 * [debtorPartyIds] owe (PM-DEBT-012) — empty on a packet stored before items named them.
 */
data class PacketClaimItem(val debtDate: String, val dueOn: String, val outstandingMinor: Long, val debtorPartyIds: List<UUID> = emptyList())

/** What the packet holds, frozen at issue — the basis its hash pins. */
data class PacketContents(
    val rule: String, val entranceId: UUID, val unitId: UUID, val issuedOn: String,
    val decision: PacketDecision, val tally: PacketTally?, val announcement: PacketAnnouncement, val debtors: List<PacketDebtor>,
    val items: List<PacketClaimItem>, val overdueMinor: Long, val advanceMinor: Long, val claimMinor: Long,
)

/** A packet as issued (Rule: PM-DEBT-003, PM-DEBT-004): its frozen contents, who issued it and what pins its basis. */
data class EnforcementPacketView(
    val packetId: UUID, val contents: PacketContents, val issuedBy: UUID?, val issuedAt: Instant?,
    val basisHash: String, val lawVersion: String, val engineVersion: String,
)

/**
 * чл. 410 ал. 1 т. 1 ГПК application packets (Rule: PM-DEBT-003, PM-DEBT-004), issued on today's legal date in Sofia
 * (PM-SYS-004): the decision with its tally and the act of its announcement (assembly's [GaDecisions] port), the itemised
 * claim — the unit's debts open and past due that day — and the owners who owe each item ([OwnerAttribution]: a sale
 * does not pass the seller's debt to the buyer, PM-DEBT-012).
 * Refused, and nothing stored, where the announcement act is missing (a paper decision records none), the decision has
 * not passed, the unit has no owner or nothing is claimed. Every issue and every read is logged (PM-SEC-004).
 */
@Service
class EnforcementPacketService(
    private val packets: EnforcementPacketRepository,
    private val arrears: ArrearsService,
    private val postings: PostingRepository,
    private val decisions: GaDecisions,
    private val attribution: OwnerAttribution,
    private val names: PartyNames,
    private val units: Units,
    private val aggregates: JdbcAggregateTemplate,
    private val jdbc: JdbcTemplate,
    private val clock: Clock,
    private val written: EnforcementPacketWriter,
) {
    // Rule: PM-DEBT-003
    // Rule: PM-DEBT-004
    @Transactional
    fun issue(entranceId: UUID, unitId: UUID, decisionId: String, idempotencyKey: String, who: Asking, ruleId: String): EnforcementPacketView {
        require(idempotencyKey.isNotBlank()) { "an Idempotency-Key is required" }
        // The unit's payments take the same lock: the claim is the debt as it stands.
        jdbc.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?, 0))", Int::class.java, unitId.toString())

        packets.findByEntranceIdAndIdempotencyKey(entranceId, idempotencyKey)?.let { prior ->
            if (prior.unitId != unitId) throw IdempotencyKeyReused("Idempotency-Key $idempotencyKey was used for another unit's packet")
            return served(prior, PacketAct.READ, who, ruleId)   // served again: a read of it
        }

        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        if (units.forEntrance(entranceId, today).none { it.unitId == unitId }) throw NoSuchElementException("unit $unitId is not in entrance $entranceId")
        val announced = decisions.announcement(entranceId, decisionId)
            ?: throw PacketRefused("decision $decisionId is no decision this entrance's general assembly passed (PM-DEBT-003)")
        val posting = announced.posting
            ?: throw PacketRefused("decision $decisionId has no recorded act of its announcement; the packet is not issued without it (PM-DEBT-004)")
        // Rule: PM-DEBT-002 — only a debt fallen due is claimed
        val due = arrears.openDebts(unitId, today).filter { d -> d.dueOn != null && d.dueOn < today }.associate { it.debtDate to it.dueOn!! }
        // Rule: PM-DEBT-012 — each item is claimed from the owners liable for it, not from whoever owns the unit today
        val rows = postings.findByUnitIdAndAccount(unitId, Ledger.RECEIVABLE).filter { it.amountMinor < 0 || !it.valueDate.isAfter(today) }
        val attributed = attribution.of(entranceId, unitId, rows, today)
        val claimed = attributed.shares.filter { it.debtDate in due && it.outstandingMinor > 0 }.sortedWith(compareBy({ it.debtDate }, { it.period }))
        val liable = claimed.map { it.period }.distinct().sorted().map { attributed.periods[it].owners }
        if (liable.any { it.isEmpty() }) throw PacketRefused("unit $unitId has no owner to name as debtor for a claimed debt (PM-DEBT-004)")
        val debtors = liable.flatten().associateBy { it.partyId }.values.sortedBy { it.partyId.toString() }.map { PacketDebtor(it.partyId, it.share) }
        val items = claimed.map { share ->
            PacketClaimItem(
                share.debtDate.toString(), due.getValue(share.debtDate).toString(), share.outstandingMinor,
                attributed.periods[share.period].owners.map { it.partyId }.sortedBy { it.toString() },
            )
        }
        val overdue = items.sumOf { it.outstandingMinor }
        val advance = arrears.forUnit(unitId, today).advanceMinor
        val claim = maxOf(0, overdue - advance)
        if (claim == 0L) throw PacketRefused("unit $unitId owes nothing past its due day on $today, after its advance (PM-DEBT-003)")

        val contents = PacketContents(
            "PM-DEBT-003", entranceId, unitId, today.toString(),
            PacketDecision(announced.decisionId, announced.text, announced.takenOn.toString(), announced.protocolRef),
            announced.tally?.let {
                PacketTally(
                    it.majorityRuleId, it.denominator, it.comparison, it.thresholdPct.toPlainString(), it.represented.toPlainString(),
                    it.forParts.toPlainString(), it.againstParts.toPlainString(), it.abstainParts.toPlainString(), it.merged, it.basisHash,
                )
            },
            PacketAnnouncement(posting.postedOn.toString(), posting.place, posting.recordedBy, posting.recordedAt.toString()),
            debtors, items, overdue, advance, claim,
        )
        val row = written.insert(UUID.randomUUID(), contents, announced.decisionId, today, idempotencyKey, who.party)
        return served(packets.findById(row.id).orElse(row), PacketAct.ISSUE, who, ruleId)   // with the database's timestamp
    }

    /** A unit's packets, the latest first (Rule: PM-DEBT-003) — the read is logged (PM-SEC-004). */
    // Rule: PM-DEBT-003
    @Transactional
    fun list(entranceId: UUID, unitId: UUID, who: Asking, ruleId: String): List<EnforcementPacketView> {
        logged(PacketAct.READ, entranceId, unitId, null, who, ruleId)
        return packets.findByUnitId(unitId).filter { it.entranceId == entranceId }
            .sortedWith(compareByDescending<EnforcementPacketRow> { it.issuedOn }.thenByDescending { it.issuedAt })
            .map { view(it, null) }
    }

    /** One packet as issued, with its debtors named (Rule: PM-DEBT-004) — the read is logged (PM-SEC-004). */
    // Rule: PM-DEBT-004
    @Transactional
    fun read(entranceId: UUID, unitId: UUID, packetId: UUID, who: Asking, ruleId: String): EnforcementPacketView {
        val row = packets.findById(packetId).orElse(null)?.takeIf { it.entranceId == entranceId && it.unitId == unitId }
            ?: throw NoSuchElementException("no packet $packetId was issued for unit $unitId")
        return served(row, PacketAct.READ, who, ruleId)
    }

    // Rule: PM-DEBT-004 — the debtor's identification: the frozen parties, named from the book at this serving.
    private fun served(row: EnforcementPacketRow, act: PacketAct, who: Asking, ruleId: String): EnforcementPacketView {
        logged(act, row.entranceId, row.unitId, row.id, who, ruleId)
        val parties = contentsOf(row).debtors.map { it.partyId }
        val named = names.named(row.entranceId, who, parties, NAMES_PURPOSE)
        if (act == PacketAct.ISSUE && (named == null || !named.keys.containsAll(parties))) {
            throw PacketRefused("the debtor's identification cannot be served to this sign-in; the packet is not issued without it (PM-DEBT-004)")
        }
        return view(row, named)
    }

    private fun view(row: EnforcementPacketRow, named: Map<UUID, String>?): EnforcementPacketView {
        val contents = contentsOf(row)
        val shown = if (named == null) contents else contents.copy(debtors = contents.debtors.map { it.copy(name = named[it.partyId]) })
        return EnforcementPacketView(row.id, shown, row.issuedBy, row.issuedAt, row.basisHash, row.lawVersion, row.engineVersion)
    }

    private fun contentsOf(row: EnforcementPacketRow): PacketContents = written.contentsOf(row)

    // Rule: PM-SEC-004 — every issue and every read of a unit's packets is entered.
    private fun logged(act: PacketAct, entranceId: UUID, unitId: UUID, packetId: UUID?, who: Asking, ruleId: String) {
        aggregates.insert(
            EnforcementPacketLogRow(UUID.randomUUID(), entranceId, unitId, packetId, act.name, who.party, who.login?.issuer, who.login?.subject, ruleId),
        )
    }

    private enum class PacketAct { ISSUE, READ }

    private companion object {
        const val NAMES_PURPOSE = "чл. 410 ГПК enforcement packet"
    }
}

/** The decision's text a packet's basis copies: an agenda item's words, which may name a person (PM-SEC-005, PM-SEC-010; ADR-017 §2.3). */
internal val PACKET_TEXT = PersonalField("money.enforcement_packet.decision_text")

/** Sorted properties: the same contents always serialise to the same bytes, so to the same hash (ADR-001). */
private val CANONICAL: JsonMapper = JsonMapper.builder().addModule(kotlinModule())
    .configure(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY, true)
    .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
    .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
    .build()

/** A basis's tree with the decision's `text` sealed: `decision.textSealed`, which sorts last, as `text` did. */
// Rule: PM-SEC-010
private fun sealedForm(basis: ObjectNode, sealed: ByteArray): String {
    val decision = basis.get("decision") as ObjectNode
    decision.remove("text")
    decision.put("textSealed", Base64.getEncoder().encodeToString(sealed))
    return CANONICAL.writeValueAsString(basis)
}

/** A stored basis's tree with `textSealed` opened and put back under `text`: the basis as it was before sealing. */
// Rule: PM-SEC-010
private fun openedForm(cipher: FieldCipher, entranceId: UUID, basis: String): ObjectNode {
    val tree = CANONICAL.readTree(basis) as ObjectNode
    val decision = tree.get("decision") as ObjectNode
    val sealed = decision.remove("textSealed") ?: return tree   // a packet issued before the cipher: as written
    decision.put("text", cipher.open(entranceId, PACKET_TEXT, Base64.getDecoder().decode(sealed.asText())))
    return tree
}

/**
 * A packet's one write and the reading of its basis (PM-DEBT-003, PM-SEC-010): the decision's text is stored only
 * sealed under the entrance's key, in the hashed basis and in its column, and opened for a read.
 */
@Component
class EnforcementPacketWriter(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) {
    // Rule: PM-DEBT-003
    // Rule: PM-SEC-010
    fun insert(id: UUID, contents: PacketContents, decisionId: String, issuedOn: LocalDate, idempotencyKey: String, issuedBy: UUID?): EnforcementPacketRow {
        val sealed = cipher.seal(contents.entranceId, PACKET_TEXT, contents.decision.text)
        val basis = sealedForm(CANONICAL.valueToTree(contents), sealed)
        val row = EnforcementPacketRow(
            id, contents.entranceId, contents.unitId, decisionId, issuedOn, contents.claimMinor,
            JsonbValue(basis), BasisJson.hash(basis), CATALOGUE_VERSION, ENGINE_VERSION, idempotencyKey, issuedBy,
        )
        jdbc.update(
            "INSERT INTO money.enforcement_packet (id, entrance_id, unit_id, decision_id, issued_on, claim_minor, basis, basis_hash, " +
                "law_version, engine_version, idempotency_key, issued_by, decision_text_sealed) VALUES (?, ?, ?, ?, ?, ?, CAST(? AS json), ?, ?, ?, ?, ?, ?)",
            row.id, row.entranceId, row.unitId, row.decisionId, row.issuedOn, row.claimMinor, basis, row.basisHash,
            row.lawVersion, row.engineVersion, row.idempotencyKey, row.issuedBy, sealed,
        )
        return row
    }

    // Rule: PM-SEC-010
    fun contentsOf(row: EnforcementPacketRow): PacketContents = CANONICAL.treeToValue(openedForm(cipher, row.entranceId, row.basis.json), PacketContents::class.java)
}

/**
 * The decision texts copied into packets' bases before the field cipher (PM-SEC-010, ADR-017 §2.3), sealed by the
 * one-off `DOMUVAI_SEAL_EXISTING=1` command. A basis is re-stored only where its `basis_hash` can still be verified —
 * opening the value and putting it back under `text` gives the very text that was hashed; `basis_hash` is not rewritten.
 * Any other is left as written and recorded in the append-only `money.plaintext_left_log`. A second run finds nothing.
 */
@Component
class EnforcementPacketTextsToSeal(private val jdbc: JdbcTemplate, private val cipher: FieldCipher) : PlaintextToSeal {
    override val what = "money.enforcement_packet"

    private class Plain(val id: UUID, val entranceId: UUID, val basis: String, val basisHash: String)

    // Rule: PM-SEC-010
    @Transactional
    override fun sealExisting(): Int {
        val plain = jdbc.query(
            "SELECT id, entrance_id, basis::text, basis_hash FROM money.enforcement_packet p WHERE decision_text_sealed IS NULL " +
                "AND NOT EXISTS (SELECT 1 FROM money.plaintext_left_log l WHERE l.what = 'money.enforcement_packet.basis' AND l.row_id = p.id) ORDER BY id",
            RowMapper { rs, _ -> Plain(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getString(3), rs.getString(4)) },
        )
        return plain.count(::seal)
    }

    /** True where [row] was sealed; false where it was left as written and logged. */
    // Rule: PM-SEC-010
    private fun seal(row: Plain): Boolean {
        if (BasisJson.hash(row.basis) != row.basisHash) return left(row)
        val tree = CANONICAL.readTree(row.basis) as ObjectNode
        val text = tree.get("decision").get("text").asText()
        val sealed = cipher.seal(row.entranceId, PACKET_TEXT, text)
        check(cipher.open(row.entranceId, PACKET_TEXT, sealed) == text) {
            "the sealed ${PACKET_TEXT.qualified} of row ${row.id} does not open to what was sealed; nothing is sealed"
        }
        val basis = sealedForm(tree, sealed)
        if (CANONICAL.writeValueAsString(openedForm(cipher, row.entranceId, basis)) != row.basis) return left(row)
        val updated = jdbc.update(
            "UPDATE money.enforcement_packet SET basis = CAST(? AS json), decision_text_sealed = ? WHERE id = ? AND entrance_id = ? AND decision_text_sealed IS NULL",
            basis, sealed, row.id, row.entranceId,
        )
        // a row nothing was changed for stops the command, and the transaction rolls every row back
        check(updated == 1) { "the ${PACKET_TEXT.qualified} of row ${row.id} was not sealed: the table let no change through; nothing is sealed" }
        return true
    }

    // Rule: PM-SEC-010
    private fun left(row: Plain): Boolean {
        jdbc.update(
            "INSERT INTO money.plaintext_left_log (id, billed_entrance_id, what, row_id) VALUES (?, ?, 'money.enforcement_packet.basis', ?)",
            UUID.randomUUID(), row.entranceId, row.id,
        )
        return false
    }
}
