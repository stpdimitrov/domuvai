package zues.app.assembly

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.kernel.KeyDecision
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Where the paper original of a sitting's protocol is kept, and who keeps it (Rule: PM-GA-022, PM-DOC-007) — whether or
 * not a scan is held: no scan is the original. One record per move; the latest stands, the earlier ones are its history.
 */
@Table("protocol_archive")
data class ProtocolArchive(
    @Id val id: UUID,
    val entranceId: UUID,
    val assemblyId: UUID,
    val location: String,
    /** Plaintext only on a record not yet sealed (PM-SEC-010). */
    val custodian: String?,
    val recordedBy: UUID,
    val loginIssuer: String,
    val loginSubject: String,
    val recordedAt: Instant,
    val requestKeyId: UUID,
    /** The custodian's name sealed under the entrance's key (PM-SEC-010). */
    val custodianSealed: ByteArray? = null,
)

/** One read that served a custodian, a person's name (Rule: PM-SEC-004). Insert-only. */
@Table("protocol_archive_read")
data class ProtocolArchiveRead(
    @Id val id: UUID,
    val entranceId: UUID,
    val assemblyId: UUID,
    val actor: UUID?,
    val loginIssuer: String?,
    val loginSubject: String?,
    val at: Instant,
    val outcome: String,            // PaperDecisionReadOutcome: SERVED or OPEN
    val ruleId: String?,
)

interface ProtocolArchiveRepository : ListCrudRepository<ProtocolArchive, UUID> {
    fun findByAssemblyIdOrderByRecordedAtAscIdAsc(assemblyId: UUID): List<ProtocolArchive>
    fun findByRequestKeyId(requestKeyId: UUID): ProtocolArchive?
    fun existsByAssemblyId(assemblyId: UUID): Boolean
}

/** A record naming no location, or no custodian: a 400 naming PM-DOC-007. */
class ArchiveNotNamed(message: String) : IllegalArgumentException(message)

/** [value] trimmed; none, or only blanks, is an [ArchiveNotNamed]. */
// Rule: PM-GA-022
// Rule: PM-DOC-007
fun archiveLine(value: String?, what: String): String =
    value?.trim()?.takeIf { it.isNotEmpty() } ?: throw ArchiveNotNamed("the protocol's paper original is kept somewhere, by somebody: name $what (PM-DOC-007)")

/** A record as served: the custodian is left out for a reader who does not read the offices (PM-SEC-002). */
data class ProtocolArchiveEntry(val id: UUID, val location: String, val custodian: String?, val recordedAt: Instant)

/** [missing] flags a protocol whose original has no location on record; [current] is the latest of [history]. */
data class ProtocolArchiveView(val assemblyId: UUID, val missing: Boolean, val current: ProtocolArchiveEntry?, val history: List<ProtocolArchiveEntry>)

/**
 * Recorded by the management board or the manager, who preserve the originals (PM-GA-022), for an assembly that met —
 * one with no opened sitting has no protocol. Under an `Idempotency-Key` (PM-SYS-014). Read as an assembly is.
 */
@Service
class ProtocolArchiveService(
    private val reads: AssemblyReads,
    private val acting: Acting,
    private val assemblies: AssemblyRepository,
    private val sittings: SittingRepository,
    private val records: ProtocolArchiveRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val keys: VoteRequestKeys,
    private val clock: Clock,
    private val sealedRows: AssemblyRows,
) {
    // Rule: PM-GA-022
    // Rule: PM-DOC-007
    // Rule: PM-SEC-001
    // Rule: PM-SEC-004
    // Rule: PM-SYS-014
    @Transactional
    fun record(who: Asking, entranceId: UUID, assemblyId: UUID, key: String, location: String?, custodian: String?): ProtocolArchiveEntry {
        val by = acting.actor(who, Action.RECORD_PROTOCOL_ARCHIVE, entranceId)
        val idempotencyKey = VoteRequestKeys.keyOf(key)
        val where = archiveLine(location, "where it is kept")
        val keeper = archiveLine(custodian, "who keeps it")
        assemblies.lock(assemblyId, entranceId) ?: throw NoSuchElementException("no assembly $assemblyId in entrance $entranceId")
        val asked = VoteRequestKeys.hash(assemblyId, by.party, where, keeper)
        when (val decided = keys.decide(entranceId, idempotencyKey, VoteRequestKeys.RECORD_PROTOCOL_ARCHIVE, asked)) {
            is KeyDecision.Replay -> return entry(checkNotNull(records.findByRequestKeyId(UUID.fromString(decided.resultId))) { "the key's record is kept" }, true)
            KeyDecision.Reused -> throw IdempotencyKeyReused("Idempotency-Key $key was used for another request (PM-SYS-014)")
            KeyDecision.Apply -> Unit
        }
        check(sittings.findByAssemblyIdOrderBySessionNo(assemblyId).any { it.quorumMet }) { "no sitting of this assembly opened: it has no protocol to keep" }
        val made = keys.keep(entranceId, idempotencyKey, VoteRequestKeys.RECORD_PROTOCOL_ARCHIVE, asked)
        val now = clock.instant().truncatedTo(ChronoUnit.MICROS)
        return entry(sealedRows.insert(ProtocolArchive(UUID.randomUUID(), entranceId, assemblyId, where, keeper, by.party, by.loginIssuer, by.loginSubject, now, made)), true)
    }

    /**
     * The history, oldest first, and whether there is none. The custodian is a person's name: served to a reader of the
     * offices, as a paper decision's is, and every read that serves it is entered — no entry, no names.
     */
    // Rule: PM-GA-022
    // Rule: PM-DOC-007
    // Rule: PM-SEC-002
    // Rule: PM-SEC-004
    @Transactional
    fun read(who: Asking, entranceId: UUID, assemblyId: UUID): ProtocolArchiveView {
        reads.require(entranceId, who)
        assemblies.findById(assemblyId).filter { it.entranceId == entranceId }
            .orElseThrow { NoSuchElementException("no assembly $assemblyId in entrance $entranceId") }
        if (sittings.findByAssemblyIdOrderBySessionNo(assemblyId).none { it.quorumMet }) {
            throw NoSuchElementException("no sitting of assembly $assemblyId opened: there is no protocol")
        }
        val rows = records.findByAssemblyIdOrderByRecordedAtAscIdAsc(assemblyId)
        val mandates = reads.decided(entranceId, who, Action.READ_MANDATES)
        val named = mandates?.allowed != false
        if (named && rows.isNotEmpty()) aggregates.insert(
            ProtocolArchiveRead(
                UUID.randomUUID(), entranceId, assemblyId, who.party, who.login?.issuer, who.login?.subject, clock.instant().truncatedTo(ChronoUnit.MICROS),
                if (mandates == null) PaperDecisionReadOutcome.OPEN.name else PaperDecisionReadOutcome.SERVED.name, mandates?.ruleId,
            ),
        )
        val history = rows.map { entry(it, named) }
        return ProtocolArchiveView(assemblyId, rows.isEmpty(), history.lastOrNull(), history)
    }

    // Rule: PM-SEC-010 — opened only for a reader who is served the name
    private fun entry(row: ProtocolArchive, named: Boolean) = ProtocolArchiveEntry(
        row.id, row.location, if (named) sealedRows.open(row.entranceId, ARCHIVE_CUSTODIAN, row.custodianSealed, row.custodian) else null, row.recordedAt,
    )
}
