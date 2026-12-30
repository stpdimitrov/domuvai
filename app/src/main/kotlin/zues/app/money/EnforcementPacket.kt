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
 * A debtor (PM-DEBT-004): an owner the claimed debts are attributed to (PM-DEBT-012), by party and title share — frozen. [name] is not frozen:
 * it is served from the book at each reading, and each serving is entered in the book's access log (PM-BOOK-007).
 */
data class PacketDebtor(val partyId: UUID, val share: String, val name: String? = null)

/** One item of the claim (PM-DEBT-004): a debt still open on the issue day and past its due day. */
data class PacketClaimItem(val debtDate: String, val dueOn: String, val outstandingMinor: Long)

/**
 * The claim against one debtor (Rule: PM-DEBT-004, PM-DEBT-012): the owners of one owner period ([from] inclusive,
 * [until] exclusive, open-ended where absent) — co-owners of a period are jointly its debtor — the items attributed to
 * them, gross, the part of the unit's advance that fell on those items ([advanceMinor]) and the rest, their claim.
 * One application is filed against one group.
 */
data class PacketDebtorGroup(
    val from: String?, val until: String?, val debtors: List<PacketDebtor>, val items: List<PacketClaimItem>,
    val overdueMinor: Long, val advanceMinor: Long, val claimMinor: Long,
)

/** The charge run a claimed journal's attribution was read from, and the convention applied (Rule: PM-ORG-011). */
data class PacketAttributionSource(val journalId: UUID, val runId: UUID?, val saleSplit: String)

/**
 * What the debtors were attributed from (Rule: PM-DEBT-012), so the packet can be reproduced: the days the registry
 * records ownership changing hands, and each charge's run and convention — empty where the unit had one owner period.
 */
data class PacketDebtorSource(val ownershipChangedOn: List<String>, val charges: List<PacketAttributionSource>)

/**
 * What the packet holds, frozen at issue — the basis its hash pins. A packet issued before groups has none.
 * [debtorPartyId] is the debtor it was asked for, if any; [overdueMinor], [advanceMinor] and [claimMinor] are its
 * groups' sums, so `overdue − advance = claim`.
 */
data class PacketContents(
    val rule: String, val entranceId: UUID, val unitId: UUID, val issuedOn: String,
    val decision: PacketDecision, val tally: PacketTally?, val announcement: PacketAnnouncement, val debtors: List<PacketDebtor>,
    val items: List<PacketClaimItem>, val overdueMinor: Long, val advanceMinor: Long, val claimMinor: Long,
    val groups: List<PacketDebtorGroup> = emptyList(), val debtorSource: PacketDebtorSource? = null, val debtorPartyId: UUID? = null,
)

/** A packet as issued (Rule: PM-DEBT-003, PM-DEBT-004): its frozen contents, who issued it and what pins its basis. */
data class EnforcementPacketView(
    val packetId: UUID, val contents: PacketContents, val issuedBy: UUID?, val issuedAt: Instant?,
    val basisHash: String, val lawVersion: String, val engineVersion: String,
)

/**
 * чл. 410 ал. 1 т. 1 ГПК application packets (Rule: PM-DEBT-003, PM-DEBT-004), issued on today's legal date in Sofia
 * (PM-SYS-004): the decision with its tally and the act of its announcement (assembly's [GaDecisions] port) and the
 * itemised claim — the unit's debts open and past due that day — grouped by the debtor each debt is attributed to
 * ([OwnerAttribution]: the convention the charge's run recorded and the registry's dated ownership, never the issue
 * day's owners; PM-DEBT-012). Asked for one debtor, it holds only the groups that debtor is among — with their
 * co-owners, who are jointly the debtor of that period. Refused, and nothing stored,
 * where the announcement act is missing (a paper decision records none), the decision has not passed, a claimed debt
 * has no owner to name or nothing is claimed. Every issue and every read is logged (PM-SEC-004).
 */
@Service
class EnforcementPacketService(
    private val packets: EnforcementPacketRepository,
    private val arrears: ArrearsService,
    private val decisions: GaDecisions,
    private val postings: PostingRepository,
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
    // Rule: PM-DEBT-012
    @Transactional
    fun issue(
        entranceId: UUID, unitId: UUID, decisionId: String, idempotencyKey: String, who: Asking, ruleId: String, debtorPartyId: UUID? = null,
    ): EnforcementPacketView {
        require(idempotencyKey.isNotBlank()) { "an Idempotency-Key is required" }
        // The unit's payments take the same lock: the claim is the debt as it stands.
        jdbc.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?, 0))", Int::class.java, unitId.toString())

        packets.findByEntranceIdAndIdempotencyKey(entranceId, idempotencyKey)?.let { prior ->
            if (prior.unitId != unitId) throw IdempotencyKeyReused("Idempotency-Key $idempotencyKey was used for another unit's packet")
            if (contentsOf(prior).debtorPartyId != debtorPartyId) throw IdempotencyKeyReused("Idempotency-Key $idempotencyKey was used for another debtor's packet")
            return served(prior, PacketAct.READ, who, ruleId)   // served again: a read of it
        }

        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        if (units.forEntrance(entranceId, today).none { it.unitId == unitId }) throw NoSuchElementException("unit $unitId is not in entrance $entranceId")
        val announced = decisions.announcement(entranceId, decisionId)
            ?: throw PacketRefused("decision $decisionId is no decision this entrance's general assembly passed (PM-DEBT-003)")
        val posting = announced.posting
            ?: throw PacketRefused("decision $decisionId has no recorded act of its announcement; the packet is not issued without it (PM-DEBT-004)")
        val due = arrears.openDebts(unitId, today).filter { d -> d.dueOn?.let { it < today } == true }   // Rule: PM-DEBT-002 — only a debt fallen due is claimed
        val attributed = attribution.of(entranceId, unitId, postings.findByUnitIdAndAccount(unitId, Ledger.RECEIVABLE).filter { !it.valueDate.isAfter(today) }, today)
        val advance = arrears.forUnit(unitId, today).advanceMinor
        // Only a group with something claimed is in the packet: no one is named for nothing.
        val groups = DebtorGroups.of(attributed, due, advance)
            .filter { g -> g.claimMinor > 0 && (debtorPartyId == null || g.debtors.any { it.partyId == debtorPartyId }) }
        if (groups.any { it.debtors.isEmpty() }) throw PacketRefused("a debt of unit $unitId has no owner of record to name as debtor (PM-DEBT-004)")
        val items = groups.flatMap { it.items }.sortedBy { it.debtDate }
        val overdue = groups.sumOf { it.overdueMinor }
        val applied = groups.sumOf { it.advanceMinor }
        val claim = groups.sumOf { it.claimMinor }
        if (claim == 0L) {
            val whom = debtorPartyId?.let { "debtor $it of unit $unitId" } ?: "unit $unitId"
            throw PacketRefused("$whom owes nothing past its due day on $today, after its advance (PM-DEBT-003)")
        }
        val owners = groups.flatMap { it.debtors }.distinctBy { it.partyId }.sortedBy { it.partyId.toString() }
        val source = PacketDebtorSource(
            attributed.periods.mapNotNull { it.from?.toString() },
            attributed.sources.map { PacketAttributionSource(it.journalId, it.runId, it.saleSplit.name) },
        )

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
            owners, items, overdue, applied, claim, groups, source, debtorPartyId,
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
        val parties = contentsOf(row).let { c -> (c.debtors + c.groups.flatMap { it.debtors }).map { it.partyId }.distinct() }
        val named = names.named(row.entranceId, who, parties, NAMES_PURPOSE)
        if (act == PacketAct.ISSUE && (named == null || !named.keys.containsAll(parties))) {
            throw PacketRefused("the debtor's identification cannot be served to this sign-in; the packet is not issued without it (PM-DEBT-004)")
        }
        return view(row, named)
    }

    private fun view(row: EnforcementPacketRow, named: Map<UUID, String>?): EnforcementPacketView {
        val contents = contentsOf(row)
        fun List<PacketDebtor>.named() = map { it.copy(name = named?.get(it.partyId)) }
        val shown = if (named == null) contents else contents.copy(debtors = contents.debtors.named(), groups = contents.groups.map { it.copy(debtors = it.debtors.named()) })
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

/**
 * A unit's claimed debts grouped by the owner period each is attributed to (Rule: PM-DEBT-012, PM-DEBT-004), oldest
 * first, only groups with an item. A debt split by a sale is an item in each group, for that group's part. The unit's
 * advance is applied once, across all its claimed debts, in the order a payment is allocated ([PaymentAllocation],
 * Rule: PM-DEBT-008: the oldest debt first); within a debt a sale split, to the earlier owners' part first, as
 * [OwnerSplit.shares] credits it. Who paid the advance is not recorded — this order is our assumption, not counsel's.
 * One owner period gives one group, as before groups.
 */
object DebtorGroups {
    private class Part(val period: Int, val item: PacketClaimItem, val advanceMinor: Long)

    // Rule: PM-DEBT-012, PM-DEBT-008
    fun of(attributed: Attributed, due: List<OpenDebt>, advanceMinor: Long): List<PacketDebtorGroup> {
        val byDebt = attributed.shares.filter { it.outstandingMinor > 0 }.groupBy { it.debtDate }
        val covered = if (advanceMinor <= 0) emptyMap() else PaymentAllocation.allocate(
            due.map { PaymentAllocation.OutstandingDebt(it.debtDate, it.outstandingMinor) }, advanceMinor,
        ).entries.associate { it.debtDate to it.amountMinor }
        val parts = due.flatMap { d ->
            val shares = byDebt[d.debtDate].orEmpty().sortedBy { it.period }
            check(shares.sumOf { it.outstandingMinor } == d.outstandingMinor) {
                "the debt of ${d.debtDate} does not attribute in full (${shares.sumOf { it.outstandingMinor }} of ${d.outstandingMinor}); no packet is issued"
            }
            var left = covered[d.debtDate] ?: 0
            shares.map { share ->
                val applied = minOf(left, share.outstandingMinor).also { left -= it }
                Part(share.period, PacketClaimItem(d.debtDate.toString(), d.dueOn.toString(), share.outstandingMinor), applied)
            }
        }
        return parts.groupBy { it.period }.toSortedMap().map { (i, owed) ->
            val period = attributed.periods[i]
            val overdue = owed.sumOf { it.item.outstandingMinor }
            val applied = owed.sumOf { it.advanceMinor }
            PacketDebtorGroup(
                period.from?.toString(), period.until?.toString(),
                period.owners.sortedBy { it.partyId.toString() }.map { PacketDebtor(it.partyId, it.share) },
                owed.map { it.item }.sortedBy { it.debtDate }, overdue, applied, overdue - applied,
            )
        }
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
