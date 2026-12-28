package zues.app.maintenance

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.FieldCipher
import zues.app.PersonalField
import zues.app.evidence.Documents
import zues.app.identity_org.AssociationReading
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION

/** Who runs the programme the entrance applies to (PM-MNT-012: "state or EU programmes"). */
enum class ProgrammeSource { STATE, EU }

/** The stages PM-MNT-012 names, in the order they are tracked. */
enum class ProgrammeStage { APPLICATION, AUDIT, WORKS, MONITORING }

data class OpenProgramme(
    val programmeName: String? = null, val programmeRef: String? = null, val source: ProgrammeSource? = null,
    val appliedOn: LocalDate? = null, val documentIds: List<UUID>? = null,
)
data class RecordProgrammeStage(
    val stage: ProgrammeStage? = null, val on: LocalDate? = null, val documentIds: List<UUID>? = null,
    val workOrderIds: List<UUID>? = null, val note: String? = null,
)

/** One stage reached: the day, its evidence (evidence's documents) and, for the works, the orders carrying them. */
data class ProgrammeStageEntry(val stage: ProgrammeStage, val on: LocalDate, val documentIds: List<UUID>, val workOrderIds: List<UUID>, val note: String?, val recordedAt: Instant)

/** The association the application stood on: identity_org's agreement and the BULSTAT that stood on the day it was filed. */
data class ProgrammeApplicant(val agreementId: UUID, val name: String, val bulstatCode: String)

data class EnergyProgramme(
    val programmeId: UUID, val programmeName: String, val programmeRef: String, val source: ProgrammeSource, val appliedOn: LocalDate,
    val applicant: ProgrammeApplicant, val basisHash: String, val lawVersion: String, val engineVersion: String, val recordedAt: Instant,
    val stages: List<ProgrammeStageEntry> = emptyList(), val stage: ProgrammeStage = ProgrammeStage.APPLICATION,
)

/** No owners' association registered on the day of the application: nothing is stored (Rule: PM-MNT-012) → 409. */
class NoAssociation(message: String) : RuntimeException(message) { val ruleId = "PM-MNT-012" }

/** The stage that may follow [current] — the next in order, or none after monitoring (Rule: PM-MNT-012). */
// Rule: PM-MNT-012
fun nextProgrammeStage(current: ProgrammeStage): ProgrammeStage? = ProgrammeStage.entries.getOrNull(current.ordinal + 1)

/** The programme's basis as canonical JSON — keys sorted, byte-stable — and its SHA-256. */
internal object ProgrammeBasis {
    private val mapper = ObjectMapper().configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
    fun of(entranceId: UUID, p: EnergyProgramme, registeredOn: LocalDate): String = mapper.writeValueAsString(
        sortedMapOf(
            "rule" to "PM-MNT-012", "entranceId" to entranceId.toString(), "programmeName" to p.programmeName, "programmeRef" to p.programmeRef,
            "source" to p.source.name, "appliedOn" to p.appliedOn.toString(), "associationAgreementId" to p.applicant.agreementId.toString(),
            "bulstatCode" to p.applicant.bulstatCode, "bulstatRegisteredOn" to registeredOn.toString(),
        ),
    )
    fun hash(basis: String): String = MessageDigest.getInstance("SHA-256").digest(basis.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}

// Rule: PM-SEC-010
internal val STAGE_NOTE = PersonalField("maintenance.energy_programme_stage.note")

/** The module's programme tables, added to and read; both append-only — the database sees to that. */
@Repository
class EnergyProgrammeStore(private val jdbc: JdbcClient, private val cipher: FieldCipher) {

    fun add(entranceId: UUID, p: EnergyProgramme, basis: String, actedBy: UUID?) {
        jdbc.sql(
            "INSERT INTO maintenance.energy_programme (id, entrance_id, programme_name, programme_ref, source, applied_on, association_agreement_id, association_name, bulstat_code, " +
                "basis, basis_hash, law_version, engine_version, recorded_at, acted_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ).params(
            p.programmeId, entranceId, p.programmeName, p.programmeRef, p.source.name, p.appliedOn, p.applicant.agreementId, p.applicant.name, p.applicant.bulstatCode,
            basis, p.basisHash, p.lawVersion, p.engineVersion, Timestamp.from(p.recordedAt), actedBy,
        ).update()
    }

    // Rule: PM-SEC-010
    fun stage(entranceId: UUID, programmeId: UUID, s: ProgrammeStageEntry, actedBy: UUID?) {
        jdbc.sql("INSERT INTO maintenance.energy_programme_stage (programme_id, entrance_id, stage, on_day, document_ids, work_order_ids, note_sealed, recorded_at, acted_by) VALUES (?, ?, ?, ?, ?::uuid[], ?::uuid[], ?, ?, ?)")
            .params(programmeId, entranceId, s.stage.name, s.on, s.documentIds.joinToString(",", "{", "}"), s.workOrderIds.joinToString(",", "{", "}"), s.note?.let { cipher.seal(entranceId, STAGE_NOTE, it) }, Timestamp.from(s.recordedAt), actedBy).update()
    }

    @Suppress("UNCHECKED_CAST")
    fun programmes(entranceId: UUID): List<EnergyProgramme> {
        val stages = jdbc.sql("SELECT programme_id, stage, on_day, document_ids, work_order_ids, note, note_sealed, recorded_at FROM maintenance.energy_programme_stage WHERE entrance_id = ?")
            .param(entranceId).query { rs, _ ->
                rs.getObject("programme_id", UUID::class.java) to ProgrammeStageEntry(
                    ProgrammeStage.valueOf(rs.getString("stage")), rs.getObject("on_day", LocalDate::class.java),
                    (rs.getArray("document_ids").array as Array<UUID>).toList(), (rs.getArray("work_order_ids").array as Array<UUID>).toList(),
                    rs.personal(cipher, entranceId, STAGE_NOTE), rs.getTimestamp("recorded_at").toInstant(),
                )
            }.list().groupBy({ it.first }, { it.second }).mapValues { (_, v) -> v.sortedBy { it.stage.ordinal } }
        return jdbc.sql(
            "SELECT id, programme_name, programme_ref, source, applied_on, association_agreement_id, association_name, bulstat_code, basis_hash, law_version, engine_version, recorded_at " +
                "FROM maintenance.energy_programme WHERE entrance_id = ? ORDER BY applied_on, recorded_at, id",
        ).param(entranceId).query { rs, _ ->
            val id = rs.getObject("id", UUID::class.java)
            val own = stages[id].orEmpty()
            EnergyProgramme(
                id, rs.getString("programme_name"), rs.getString("programme_ref"), ProgrammeSource.valueOf(rs.getString("source")), rs.getObject("applied_on", LocalDate::class.java),
                ProgrammeApplicant(rs.getObject("association_agreement_id", UUID::class.java), rs.getString("association_name"), rs.getString("bulstat_code")),
                rs.getString("basis_hash"), rs.getString("law_version"), rs.getString("engine_version"), rs.getTimestamp("recorded_at").toInstant(),
                own, own.lastOrNull()?.stage ?: ProgrammeStage.APPLICATION,
            )
        }.list()
    }
}

/**
 * An entrance's energy-efficiency renovation under a state or EU programme (MNT-09, Rule: PM-MNT-012, чл. 25 ЗУЕС, ЗЕЕ).
 * The application is refused unless an owners' association is registered on the day it is filed — identity_org's,
 * read through its published [AssociationReading] (ADR-003). Then the audit, the works and the monitoring are each
 * recorded once, in order, with their evidence documents and the day; the works may link the entrance's work orders
 * (MNT-01). No grant share, deadline or threshold: none is sourced. Recorded by the manager and the board, read by them
 * and the controller — the work orders' access, no line of its own. Serves BOTH modes.
 */
@Service
class EnergyProgrammes(
    private val store: EnergyProgrammeStore, private val orders: WorkOrderStore, private val associations: AssociationReading,
    private val documents: Documents, private val policy: Policy, private val clock: Clock,
) {

    // Rule: PM-MNT-012
    @Transactional
    fun open(by: Asking, entranceId: UUID, r: OpenProgramme): EnergyProgramme {
        val today = gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val name = clean(r.programmeName, "the programme's name", 300)   // not-legal: a column width
        val ref = clean(r.programmeRef, "the programme's reference", 200)   // not-legal: a column width
        val source = requireNotNull(r.source) { "the programme is a state or an EU one (PM-MNT-012)" }
        val on = requireNotNull(r.appliedOn) { "the day of the application is required (PM-MNT-012)" }
        require(!on.isAfter(today)) { "an application is recorded once filed: not after today" }
        val docs = evidence(entranceId, r.documentIds)
        val association = associations.registeredOn(entranceId, on)
            ?: throw NoAssociation("an energy-efficiency renovation programme requires an owners' association, agreed and registered with BULSTAT by $on (PM-MNT-012)")
        val draft = EnergyProgramme(
            UUID.randomUUID(), name, ref, source, on, ProgrammeApplicant(association.agreementId, association.name, association.bulstatCode),
            "", CATALOGUE_VERSION, ENGINE_VERSION, now(),
        )
        val basis = ProgrammeBasis.of(entranceId, draft, association.registeredOn)
        store.add(entranceId, draft.copy(basisHash = ProgrammeBasis.hash(basis)), basis, by.party)
        store.stage(entranceId, draft.programmeId, ProgrammeStageEntry(ProgrammeStage.APPLICATION, on, docs, emptyList(), null, draft.recordedAt), by.party)
        return read(entranceId, draft.programmeId)
    }

    // Rule: PM-MNT-012
    @Transactional
    fun advance(by: Asking, entranceId: UUID, programmeId: UUID, s: RecordProgrammeStage): EnergyProgramme {
        val today = gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val p = read(entranceId, programmeId)
        val to = requireNotNull(s.stage) { "the stage is required: audit, works or monitoring (PM-MNT-012)" }
        require(to == nextProgrammeStage(p.stage)) { "a programme at ${p.stage} moves on to ${nextProgrammeStage(p.stage) ?: "nothing"}, not $to: application, audit, works, monitoring (PM-MNT-012)" }
        val since = p.stages.last().on
        val on = requireNotNull(s.on) { "the day is required" }
        require(!on.isAfter(today) && !on.isBefore(since)) { "the day falls between $since and today" }
        val docs = evidence(entranceId, s.documentIds)
        val linked = s.workOrderIds.orEmpty().distinct()
        require(linked.isEmpty() || to == ProgrammeStage.WORKS) { "work orders are linked to the works stage (PM-MNT-012)" }
        if (linked.isNotEmpty()) {
            val own = orders.orders(entranceId).map { it.workOrderId }.toSet()
            linked.forEach { if (it !in own) throw NoSuchElementException("no work order $it in entrance $entranceId") }
        }
        store.stage(entranceId, programmeId, ProgrammeStageEntry(to, on, docs, linked, s.note?.let { clean(it, "the note", 1000) }, now()), by.party)   // not-legal: a column width
        return read(entranceId, programmeId)
    }

    // Rule: PM-MNT-012
    @Transactional(readOnly = true)
    fun programmes(by: Asking, entranceId: UUID): List<EnergyProgramme> {
        gate(by, Action.READ_WORK_ORDERS, entranceId)
        return store.programmes(entranceId)
    }

    /** Each stage carries its evidence: at least one of the entrance's documents (the application, audit report, contract, acceptance protocol, monitoring report). */
    private fun evidence(entranceId: UUID, ids: List<UUID>?): List<UUID> {
        val docs = ids.orEmpty().distinct()
        require(docs.isNotEmpty()) { "each stage carries its evidence: at least one document (PM-MNT-012)" }
        docs.forEach { documents.find(entranceId, it) ?: throw NoSuchElementException("no document $it in entrance $entranceId") }
        return docs
    }

    private fun read(entranceId: UUID, programmeId: UUID): EnergyProgramme =
        store.programmes(entranceId).firstOrNull { it.programmeId == programmeId } ?: throw NoSuchElementException("no programme $programmeId in entrance $entranceId")

    private fun clean(text: String?, what: String, max: Int): String =
        text.orEmpty().filterNot { it.isISOControl() }.trim().also { require(it.isNotEmpty() && it.length <= max) { "$what is stated, in at most $max characters" } }

    /** Today in Sofia when the policy allows; otherwise refused. */
    private fun gate(by: Asking, action: Action, entranceId: UUID): LocalDate {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        if (by.login == null || !policy.decide(by, action, Resource.OfEntrance(entranceId), today).allowed) throw WorkOrderForbidden(action.governedBy)
        return today
    }

    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}
