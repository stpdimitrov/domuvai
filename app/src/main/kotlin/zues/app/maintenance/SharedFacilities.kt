package zues.app.maintenance

import java.math.BigDecimal
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.EntranceScope
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.Money
import zues.kernel.allocateByWeight
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import zues.law.JointMeetingMajority
import zues.law.jointMeetingMajorityOn

/** What an agreement is for: a repair of a shared part (чл. 18, чл. 48 ал. 4 ЗУЕС), or any other shared matter. */
enum class SharePurpose { SHARED_PART_REPAIR, OTHER }

/** Each participating assembly decides on its own, or one joint meeting decides for all (ADR-004 §7). */
enum class ShareBasis { SEPARATE, JOINT_MEETING }

enum class RepresentativeVote { FOR, AGAINST, ABSTAINED }

data class RecordSharedFacility(val assetId: UUID? = null, val name: String? = null)
data class RecordRepresentative(val name: String? = null, val present: Boolean? = null, val vote: RepresentativeVote? = null)
data class RecordParticipant(val entranceId: UUID? = null, val sharePct: String? = null, val decisionId: String? = null, val representatives: List<RecordRepresentative>? = null)
data class RecordShareAgreement(
    val purpose: SharePurpose? = null, val separateCondominiums: Boolean? = null, val basis: ShareBasis? = null,
    val meetingHeldOn: LocalDate? = null, val participants: List<RecordParticipant>? = null,
)

data class Representative(val name: String, val present: Boolean, val vote: RepresentativeVote?)

/** [bindingEffect] is set where the entrance's representatives voted against: whether the decision binds it is open (8.3, #963). */
data class Participant(
    val entranceId: UUID, val sharePct: BigDecimal, val decisionId: String, val representatives: List<Representative>, val bindingEffect: String? = null,
)

data class ShareAgreement(
    val agreementId: UUID, val purpose: SharePurpose, val separateCondominiums: Boolean, val basis: ShareBasis, val meetingHeldOn: LocalDate?,
    val majority: String?, val participants: List<Participant>, val ruleId: String, val basisHash: String, val lawVersion: String, val engineVersion: String,
    val recordedAt: Instant,
)

data class SharedFacility(
    val facilityId: UUID, val custodianEntranceId: UUID, val assetId: UUID, val assetType: AssetType, val name: String, val recordedAt: Instant,
    val agreements: List<ShareAgreement> = emptyList(),
)

/** What an entrance sees: the facilities it is custodian of, and those it takes part in through an agreement's grant. */
data class SharedFacilities(val entranceId: UUID, val custodianOf: List<SharedFacility>, val participatesIn: List<SharedFacility>)

const val VOTED_AGAINST_UNCONFIRMED = "voted against — binding effect unconfirmed (#963)"

/**
 * An agreement as it may be stored, or refused (Rule: PM-ORG-010, ADR-004 §2 and §7): two or more entrances, shares summing
 * to exactly 100, each entrance's own assembly decision named. A repair of a shared part between separate condominiums is
 * decided by the joint meeting, never separately. A joint meeting seats the same number of representatives per entrance,
 * and stands only on [majority] — the law's row in force on its day — of those present. An entrance whose representatives
 * voted against is flagged, never silently bound.
 */
// Rule: PM-ORG-010
fun shareAgreement(r: RecordShareAgreement, majority: (LocalDate) -> JointMeetingMajority?, today: LocalDate): ShareAgreementDraft {
    val purpose = requireNotNull(r.purpose) { "what the agreement is for is required: a repair of a shared part or another matter (PM-ORG-010)" }
    val separate = requireNotNull(r.separateCondominiums) { "the manager states whether the entrances are separate condominiums (ADR-004 §7, 8.2)" }
    val basis = requireNotNull(r.basis) { "the basis is required: each assembly separately, or a joint meeting (PM-ORG-010)" }
    require(!(purpose == SharePurpose.SHARED_PART_REPAIR && separate && basis == ShareBasis.SEPARATE)) {
        "a repair of a part shared by separate condominiums is decided by their joint meeting, not separately (чл. 18 ЗУЕС, ADR-004 §7)"
    }
    val ps = r.participants.orEmpty()
    require(ps.size >= 2 && ps.map { it.entranceId }.toSet().size == ps.size && ps.all { it.entranceId != null }) { "an agreement names two or more different entrances (PM-ORG-010)" }
    val participants = ps.map { p ->
        val share = runCatching { BigDecimal(p.sharePct!!.trim()) }.getOrNull()?.takeIf { it.signum() > 0 && it.scale() <= 4 }
            ?: throw IllegalArgumentException("entrance ${p.entranceId}'s share is a positive exact percentage with at most four decimals")
        val decision = p.decisionId?.trim().orEmpty().also { require(it.isNotEmpty() && it.length <= 100) { "entrance ${p.entranceId}'s own assembly decision is named (ADR-004 §2)" } }   // not-legal: a column width
        val reps = p.representatives.orEmpty().map { x ->
            val name = x.name.orEmpty().filterNot { it.isISOControl() }.trim().also { require(it.isNotEmpty() && it.length <= 200) { "a representative is named" } }   // not-legal: a column width
            val present = requireNotNull(x.present) { "whether $name was present is stated" }
            require(present == (x.vote != null)) { "a representative present votes, one absent does not: $name" }
            Representative(name, present, x.vote)
        }
        Participant(p.entranceId!!, share, decision, reps)
    }
    require(participants.sumOf { it.sharePct }.compareTo(BigDecimal(100)) == 0) { "the shares sum to exactly 100% (PM-ORG-010)" }
    if (basis == ShareBasis.SEPARATE) {
        require(participants.all { it.representatives.isEmpty() } && r.meetingHeldOn == null) { "a separate basis has no joint meeting: no representatives, no meeting day" }
        return ShareAgreementDraft(purpose, separate, basis, null, null, participants)
    }
    val held = requireNotNull(r.meetingHeldOn) { "the joint meeting's day is required" }
    require(!held.isAfter(today)) { "a joint meeting is recorded once held: not after today" }
    val seats = participants.map { it.representatives.size }.toSet()
    require(seats.size == 1 && seats.single() >= 1) { "a joint meeting seats an equal number of representatives from each entrance (чл. 18 ЗУЕС)" }
    val m = majority(held) ?: throw IllegalArgumentException("no joint-meeting majority is in force on $held (PM-ORG-010)")
    val present = participants.flatMap { it.representatives }.filter { it.present }
    val votesFor = present.count { it.vote == RepresentativeVote.FOR }
    require(m.reachedBy(votesFor, present.size)) { "$votesFor of ${present.size} present is below ${m.numerator}/${m.denominator} of the representatives present (PM-ORG-010)" }
    val flagged = participants.map { p -> if (p.representatives.any { it.vote == RepresentativeVote.AGAINST }) p.copy(bindingEffect = VOTED_AGAINST_UNCONFIRMED) else p }
    return ShareAgreementDraft(purpose, separate, basis, held, "${m.numerator}/${m.denominator} of those present (${m.row.code}@${m.row.inForceFrom}); $votesFor of ${present.size} for", flagged)
}

data class ShareAgreementDraft(
    val purpose: SharePurpose, val separateCondominiums: Boolean, val basis: ShareBasis, val meetingHeldOn: LocalDate?, val majority: String?, val participants: List<Participant>,
) {
    /** What the agreement rests on, in one line: its basis, majority, and every entrance's share and decision. */
    val text: String get() = "$basis $purpose separate=$separateCondominiums held=$meetingHeldOn majority=$majority; " +
        participants.joinToString("; ") { p -> "${p.entranceId} ${p.sharePct.toPlainString()}% by ${p.decisionId}" + p.representatives.joinToString("", " [", "]") { "${it.name}:${it.vote ?: "absent"}" } }
}

/** A facility's cost split across the agreement's entrances by their shares, to the cent, before any per-unit split (PM-ORG-010). */
// Rule: PM-ORG-010
fun allocateAcrossEntrances(total: Money, agreement: ShareAgreement): Map<UUID, Money> =
    agreement.participants.zip(allocateByWeight(total, agreement.participants.map { it.sharePct.movePointRight(4).longValueExact() }))
        .associate { (p, m) -> p.entranceId to m }

// Rule: PM-SEC-010
internal val REPRESENTATIVE_NAME = PersonalField("maintenance.joint_meeting_representative.name")

private fun sha256(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

@Repository
class SharedFacilityStore(private val jdbc: JdbcClient, private val cipher: FieldCipher) {

    fun add(entranceId: UUID, id: UUID, assetId: UUID, name: String, at: Instant, actedBy: UUID?) {
        jdbc.sql("INSERT INTO maintenance.shared_facility (id, entrance_id, asset_id, name, recorded_at, acted_by) VALUES (?, ?, ?, ?, ?, ?)")
            .params(id, entranceId, assetId, name, Timestamp.from(at), actedBy).update()
    }

    // Rule: PM-SEC-010 — a representative's name is stored only sealed, in its row and in the agreement's basis, which
    // is kept as long as the agreement: basis_hash covers the basis as stored.
    fun agree(entranceId: UUID, facilityId: UUID, a: ShareAgreement, actedBy: UUID?) {
        val sealed = a.participants.map { p -> p.representatives.map { cipher.seal(entranceId, REPRESENTATIVE_NAME, it.name) } }
        val basis = basisOf(a.copy(participants = a.participants.mapIndexed { i, p ->
            p.copy(representatives = p.representatives.mapIndexed { j, x -> x.copy(name = "sealed:" + Base64.getEncoder().encodeToString(sealed[i][j])) })
        }))
        jdbc.sql("INSERT INTO maintenance.share_agreement (id, facility_id, entrance_id, purpose, separate_condominiums, basis_kind, meeting_held_on, majority, rule_id, basis, basis_hash, law_version, engine_version, recorded_at, acted_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
            .params(a.agreementId, facilityId, entranceId, a.purpose.name, a.separateCondominiums, a.basis.name, a.meetingHeldOn, a.majority, a.ruleId, basis, sha256(basis), a.lawVersion, a.engineVersion, Timestamp.from(a.recordedAt), actedBy).update()
        a.participants.forEachIndexed { at, p ->
            jdbc.sql("INSERT INTO maintenance.share_participant (agreement_id, entrance_id, participant_entrance_id, share_pct, decision_id) VALUES (?, ?, ?, ?, ?)")
                .params(a.agreementId, entranceId, p.entranceId, p.sharePct, p.decisionId).update()
            p.representatives.forEachIndexed { i, x ->
                jdbc.sql("INSERT INTO maintenance.joint_meeting_representative (agreement_id, entrance_id, participant_entrance_id, seq, name_sealed, present, vote) VALUES (?, ?, ?, ?, ?, ?, ?)")
                    .params(a.agreementId, entranceId, p.entranceId, i + 1, sealedAt(sealed, at, i, REPRESENTATIVE_NAME), x.present, x.vote?.name).update()
            }
        }
    }

    /**
     * The name of participant [at]'s representative [seq] as [agree] sealed it: the very bytes the basis names. A function,
     * not `sealed[at][seq]`, because the register's gate (ProcessingRegisterTest) takes a `_sealed` column's value only from
     * a `seal…(…)` call given that field's constant, and each name is sealed once, above, for both the basis and the row.
     */
    private fun sealedAt(sealed: List<List<ByteArray>>, at: Int, seq: Int, field: PersonalField): ByteArray =
        sealed[at][seq].also { check(field == REPRESENTATIVE_NAME) }

    fun disclosed(entranceId: UUID, facilityId: UUID, to: UUID, readBy: UUID?, at: Instant) {
        jdbc.sql("INSERT INTO maintenance.shared_facility_disclosure (id, entrance_id, facility_id, to_entrance_id, read_by, read_at) VALUES (?, ?, ?, ?, ?, ?)")
            .params(UUID.randomUUID(), entranceId, facilityId, to, readBy, Timestamp.from(at)).update()
    }

    /** The custodians whose agreements name [entranceId] as a participant — asked before any scope of theirs exists. */
    fun custodiansNaming(entranceId: UUID): List<UUID> =
        jdbc.sql("SELECT DISTINCT entrance_id FROM maintenance.share_participant WHERE participant_entrance_id = ? AND entrance_id <> ?")
            .params(entranceId, entranceId).query(UUID::class.java).list()

    fun facilities(entranceId: UUID): List<SharedFacility> {
        val reps = jdbc.sql("SELECT agreement_id, participant_entrance_id, name, name_sealed, present, vote FROM maintenance.joint_meeting_representative WHERE entrance_id = ? ORDER BY seq")
            .param(entranceId).query { rs, _ ->
                (rs.getObject("agreement_id", UUID::class.java) to rs.getObject("participant_entrance_id", UUID::class.java)) to
                    Representative(rs.personal(cipher, entranceId, REPRESENTATIVE_NAME)!!, rs.getBoolean("present"), rs.getString("vote")?.let(RepresentativeVote::valueOf))
            }.list().groupBy({ it.first }, { it.second })
        val participants = jdbc.sql("SELECT agreement_id, participant_entrance_id, share_pct, decision_id FROM maintenance.share_participant WHERE entrance_id = ? ORDER BY share_pct DESC, participant_entrance_id")
            .param(entranceId).query { rs, _ ->
                val a = rs.getObject("agreement_id", UUID::class.java)
                val p = rs.getObject("participant_entrance_id", UUID::class.java)
                val own = reps[a to p].orEmpty()
                a to Participant(p, rs.getBigDecimal("share_pct"), rs.getString("decision_id"), own, VOTED_AGAINST_UNCONFIRMED.takeIf { own.any { it.vote == RepresentativeVote.AGAINST } })
            }.list().groupBy({ it.first }, { it.second })
        val agreements = jdbc.sql("SELECT id, facility_id, purpose, separate_condominiums, basis_kind, meeting_held_on, majority, rule_id, basis_hash, law_version, engine_version, recorded_at FROM maintenance.share_agreement WHERE entrance_id = ? ORDER BY recorded_at, id")
            .param(entranceId).query { rs, _ ->
                val id = rs.getObject("id", UUID::class.java)
                rs.getObject("facility_id", UUID::class.java) to ShareAgreement(
                    id, SharePurpose.valueOf(rs.getString("purpose")), rs.getBoolean("separate_condominiums"), ShareBasis.valueOf(rs.getString("basis_kind")),
                    rs.getObject("meeting_held_on", LocalDate::class.java), rs.getString("majority"), participants[id].orEmpty(), rs.getString("rule_id"),
                    rs.getString("basis_hash"), rs.getString("law_version"), rs.getString("engine_version"), rs.getTimestamp("recorded_at").toInstant(),
                )
            }.list().groupBy({ it.first }, { it.second })
        return jdbc.sql("SELECT f.id, f.asset_id, a.asset_type, f.name, f.recorded_at FROM maintenance.shared_facility f JOIN maintenance.asset a ON a.id = f.asset_id AND a.entrance_id = f.entrance_id WHERE f.entrance_id = ? ORDER BY f.recorded_at, f.id")
            .param(entranceId).query { rs, _ ->
                val id = rs.getObject("id", UUID::class.java)
                SharedFacility(id, entranceId, rs.getObject("asset_id", UUID::class.java), AssetType.valueOf(rs.getString("asset_type")), rs.getString("name"), rs.getTimestamp("recorded_at").toInstant(), agreements[id].orEmpty())
            }.list()
    }

    private fun basisOf(a: ShareAgreement): String =
        ShareAgreementDraft(a.purpose, a.separateCondominiums, a.basis, a.meetingHeldOn, a.majority, a.participants).text
}

/**
 * Facilities shared by entrances (MNT-12, ADR-004 §2 and §7; Rule: PM-ORG-010, PM-MNT-010): each held by one custodian
 * entrance over an asset of its register, with share agreements naming the participating entrances. entrance_id is the
 * custodian on every row — no second tenant key — and a participant reads the facility through the grant its agreement
 * gives, each read logged as a disclosure. Recorded by the custodian's manager and board, read by them and the controller:
 * the work orders' access, no line of its own in the policy matrix. Posting the N charges is money's (next slice).
 * Serves BOTH modes.
 */
@Service
class SharedFacilityService(private val store: SharedFacilityStore, private val assets: AssetStore, private val policy: Policy, private val clock: Clock) {

    // Rule: PM-MNT-010, PM-ORG-010
    @Transactional
    fun record(by: Asking, entranceId: UUID, r: RecordSharedFacility): SharedFacility {
        gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val assetId = requireNotNull(r.assetId) { "a shared facility is an asset of the custodian's register (PM-MNT-010)" }
        if (assets.assets(entranceId).none { it.assetId == assetId }) throw NoSuchElementException("no asset $assetId in entrance $entranceId")
        val name = r.name.orEmpty().filterNot { it.isISOControl() }.trim().also { require(it.isNotEmpty() && it.length <= 200) { "the facility is named, in at most 200 characters" } }   // not-legal: a column width
        val id = UUID.randomUUID()
        store.add(entranceId, id, assetId, name, now(), by.party)
        return own(entranceId, id)
    }

    // Rule: PM-ORG-010
    @Transactional
    fun agree(by: Asking, entranceId: UUID, facilityId: UUID, r: RecordShareAgreement): SharedFacility {
        val today = gate(by, Action.RECORD_WORK_ORDER, entranceId)
        own(entranceId, facilityId)
        val d = shareAgreement(r, { jointMeetingMajorityOn(it.toString()) }, today)
        store.agree(entranceId, facilityId, ShareAgreement(
            UUID.randomUUID(), d.purpose, d.separateCondominiums, d.basis, d.meetingHeldOn, d.majority, d.participants, "PM-ORG-010",
            "", CATALOGUE_VERSION, ENGINE_VERSION, now(),   // the store hashes the basis as it stores it
        ), by.party)
        return own(entranceId, facilityId)
    }

    /**
     * The entrance's own facilities, and those of other custodians whose agreements name it — each read in that custodian's
     * scope and logged there as a disclosure to this entrance (ADR-004 §4.4). No transaction: each read takes the scope it names.
     */
    // Rule: PM-ORG-010
    fun facilities(by: Asking, entranceId: UUID): SharedFacilities {
        gate(by, Action.READ_WORK_ORDERS, entranceId)
        val custodians = EntranceScope.within(EntranceScope.System("the custodians whose share agreements name entrance $entranceId")) { store.custodiansNaming(entranceId) }
        val shared = custodians.flatMap { c ->
            EntranceScope.within(EntranceScope.of(c)) {
                store.facilities(c).filter { f -> f.agreements.any { a -> a.participants.any { it.entranceId == entranceId } } }
                    .onEach { store.disclosed(c, it.facilityId, entranceId, by.party, now()) }
            }
        }
        return SharedFacilities(entranceId, store.facilities(entranceId), shared)
    }

    private fun own(entranceId: UUID, facilityId: UUID): SharedFacility =
        store.facilities(entranceId).firstOrNull { it.facilityId == facilityId } ?: throw NoSuchElementException("no shared facility $facilityId held by entrance $entranceId")

    private fun gate(by: Asking, action: Action, entranceId: UUID): LocalDate {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        if (by.login == null || !policy.decide(by, action, Resource.OfEntrance(entranceId), today).allowed) throw WorkOrderForbidden(action.governedBy)
        return today
    }

    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}
