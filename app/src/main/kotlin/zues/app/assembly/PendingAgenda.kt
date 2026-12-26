package zues.app.assembly

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * The assembly's published port for an item another module puts before the next general assembly (Rule: PM-MNT-003): it
 * waits as pending until an agenda carries it. Another module never writes this module's tables (ADR-003).
 */
interface PendingAgenda {
    /**
     * Puts [text] before the next general assembly of [entranceId], for [sourceRef] — what it is about, one item per
     * source, never two — under [rule]. It is carried at once onto the agenda of the next assembly still a draft, if one
     * is convened; else onto the next one convened. A posted notice is never voided by it: it waits for a draft.
     */
    fun propose(entranceId: UUID, sourceRef: String, text: String, rule: String): PendingAgendaItem

    /** The item put forward for [sourceRef] in [entranceId], with the agenda that carries it; none where none was. */
    fun of(entranceId: UUID, sourceRef: String): PendingAgendaItem?
}

/** An item put before the next general assembly, and — once one carries it — the assembly and agenda item it became. */
data class PendingAgendaItem(
    val pendingItemId: UUID, val sourceRef: String, val text: String, val rule: String, val proposedAt: Instant,
    val assemblyId: UUID? = null, val agendaItemId: UUID? = null,
)

/** The item type a pending item is decided under: the default majority, as the law holds it (PM-VOTE-002) — no rule sets another. */
internal const val PENDING_ITEM_TYPE = "GENERAL"

/** Keeps the pending items, added to and never changed — the database sees to that; an agenda item says which one it carries. */
@Repository
class PendingAgendaStore(private val jdbc: JdbcClient) {

    fun add(entranceId: UUID, item: PendingAgendaItem) {
        jdbc.sql("INSERT INTO assembly.pending_agenda_item (id, entrance_id, source_ref, text, rule_id, recorded_at) VALUES (?, ?, ?, ?, ?, ?)")
            .params(item.pendingItemId, entranceId, item.sourceRef, item.text, item.rule, Timestamp.from(item.proposedAt)).update()
    }

    private val select = """
        SELECT p.id, p.source_ref, p.text, p.rule_id, p.recorded_at, a.assembly_id, a.id AS agenda_item_id
          FROM assembly.pending_agenda_item p LEFT JOIN assembly.agenda_item a ON a.pending_item_id = p.id
         WHERE p.entrance_id = ?"""

    fun all(entranceId: UUID): List<PendingAgendaItem> =
        jdbc.sql("$select ORDER BY p.recorded_at, p.id").param(entranceId).query { rs, _ ->
            PendingAgendaItem(
                rs.getObject("id", UUID::class.java), rs.getString("source_ref"), rs.getString("text"), rs.getString("rule_id"),
                rs.getTimestamp("recorded_at").toInstant(), rs.getObject("assembly_id", UUID::class.java), rs.getObject("agenda_item_id", UUID::class.java),
            )
        }.list()
}

/**
 * Pending items, carried onto the agenda of the next assembly still a draft — the earliest one meeting after now. The
 * item is decided under the default majority (PM-VOTE-002); the notice then states it as any other item (PM-GA-026).
 */
@Component
class PendingAgendaAdapter(
    private val store: PendingAgendaStore,
    private val assemblies: AssemblyRepository,
    private val convening: AssemblyService,
    private val clock: Clock,
) : PendingAgenda {

    // Rule: PM-MNT-003
    @Transactional
    override fun propose(entranceId: UUID, sourceRef: String, text: String, rule: String): PendingAgendaItem {
        require(text.isNotBlank() && sourceRef.isNotBlank()) { "a pending agenda item says what it is and what it is about" }
        of(entranceId, sourceRef)?.let { return it }   // one item per source: a repeat is the same item
        store.add(entranceId, PendingAgendaItem(UUID.randomUUID(), sourceRef.trim(), text.trim(), rule, clock.instant().truncatedTo(ChronoUnit.MICROS)))
        carry(entranceId)
        return checkNotNull(of(entranceId, sourceRef))
    }

    @Transactional(readOnly = true)
    override fun of(entranceId: UUID, sourceRef: String): PendingAgendaItem? = store.all(entranceId).singleOrNull { it.sourceRef == sourceRef.trim() }

    /**
     * Every item not yet on an agenda, onto the next draft's — in the order they were put forward; true where any was
     * carried. Nothing where no draft is to meet.
     */
    // Rule: PM-MNT-003
    @Transactional
    fun carry(entranceId: UUID): Boolean {
        val waiting = store.all(entranceId).filter { it.agendaItemId == null }
        if (waiting.isEmpty()) return false
        val now = clock.instant()
        val next = assemblies.findByEntranceIdOrderByScheduledAtDescIdAsc(entranceId)
            .filter { it.status == AssemblyStatus.DRAFT.name && it.scheduledAt.isAfter(now) }.minByOrNull { it.scheduledAt } ?: return false
        waiting.forEach { convening.addAgendaItem(entranceId, next.id, it.text, PENDING_ITEM_TYPE, pendingItemId = it.pendingItemId) }
        return true
    }
}
