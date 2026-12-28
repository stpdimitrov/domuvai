package zues.app.assembly

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.repository.query.Query
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import java.time.Instant
import java.util.UUID

/**
 * A general assembly of one entrance. It starts in `DRAFT`; only a recorded posting act takes it
 * further. [convenedAs] is the office the convenor acts in (Rule: PM-GA-002); an urgent assembly
 * carries its justification (Rule: PM-GA-005).
 */
@Table("assembly")
data class Assembly(
    @Id val id: UUID,
    val entranceId: UUID,
    val convenedBy: UUID,
    val convenedAs: String,          // ConvenorOffice
    val scheduledAt: Instant,
    val place: String,
    val mode: String,                // MeetingMode
    val status: String,              // AssemblyStatus
    val urgent: Boolean,
    /** Plaintext only on a row not yet sealed (PM-SEC-010). */
    val urgencyReason: String?,
    val noticePostedAt: Instant? = null,
    val noticePostingId: UUID? = null,
    /** When the date, hour, place or agenda last changed; a notice posted before it stated something else (PM-GA-006). */
    val noticeContentChangedAt: Instant? = null,
    /** Convened by the owners on this petition (Rule: PM-GA-003); what unlocked it is its [PetitionUnlock]. */
    val petitionId: UUID? = null,
    /** The sign-in that convened, as tied to [convenedBy] at that moment (PM-SEC-001). */
    val convenedLoginIssuer: String? = null,
    val convenedLoginSubject: String? = null,
    /** The body that decides at it, a [DecidingBody] (Rule: PM-GOV-014): its protocol is that body's, never the other's. */
    val decidingBody: String = DecidingBody.GENERAL_ASSEMBLY.name,
    /** [urgencyReason] sealed under the entrance's key (PM-SEC-010). */
    val urgencyReasonSealed: ByteArray? = null,
)

/** Who may convene: the management board, the manager, the control board or controller. Rule: PM-GA-002 */
enum class ConvenorOffice { MB, BM, CTL }

enum class MeetingMode { IN_PERSON, VIDEO, HYBRID }

/** `NOTICED` is reached only by a recorded posting act (Rule: PM-GA-007); `OPEN` only by a sitting whose quorum was met (Rule: PM-GA-012). */
enum class AssemblyStatus { DRAFT, NOTICED, OPEN }

/** One item of the agenda, bound to the majority that decides it (Rule: PM-VOTE-004). */
@Table("agenda_item")
data class AgendaItem(
    @Id val id: UUID,
    val entranceId: UUID,
    val assemblyId: UUID,
    val ordinal: Int,
    /** May name a person, so stored only sealed (PM-SEC-010): read it through [AssemblyRows.itemText]. Plaintext on a row not yet sealed. */
    val text: String?,
    val itemType: String,
    val majorityRuleId: String,
    /** Accepts absent owners' ballots after its sitting (Rule: PM-GA-017): set as it is drafted, never by the platform. */
    val absenteeEligible: Boolean = false,
    /** The person an expulsion concerns, whose ideal parts leave both sides of its count (Rule: PM-VOTE-006); none on any other item. */
    val respondentPartyId: UUID? = null,
    /**
     * Why this works item is a necessary and urgent expense for the common parts, in the convenor's words (Rule: PM-VOTE-008):
     * set as it is put on the agenda, never after. An item that carries one cannot be closed rejected.
     */
    val necessaryReason: String? = null,
    /** The pending item it carries, put before the next assembly by another module (Rule: PM-MNT-003); none on any other. */
    val pendingItemId: UUID? = null,
    /** Put there by the agenda template (Rule: PM-GOV-007): it leaves the agenda only with a reason; none on any other item. */
    val templateRef: String? = null,
    /** The cashbox audit report the controller's report item cites, where one was filed when the assembly was convened. */
    val citedReportId: UUID? = null,
    /** [necessaryReason] sealed under the entrance's key (PM-SEC-010). */
    val necessaryReasonSealed: ByteArray? = null,
    /** [text] sealed under the entrance's key (PM-SEC-010). */
    val textSealed: ByteArray? = null,
)

/** The words of an item that [AssemblyRows.opened] answered. */
internal val AgendaItem.words: String get() = checkNotNull(text) { "agenda item $id is read before it is opened" }

/** The item types that are works on the common parts, the only ones that may be marked necessary and urgent (Rule: PM-VOTE-008). */
internal val NECESSARY_WORKS = setOf("MAJOR_REPAIR", "MAJOR_RENEWAL")

/** A tally that would refuse a necessary and urgent expense (Rule: PM-VOTE-008): unlawful, so no decision is recorded. */
class NecessaryNotRefusable(itemId: UUID) :
    IllegalStateException("a necessary and urgent expense cannot be refused (PM-VOTE-008): item $itemId stays open, and no decision is recorded")

/**
 * Refuses an outcome that would reject [item] where it is marked necessary and urgent: the GA may not refuse such an
 * expense, so the tally never becomes a decision. The majority is not changed — a necessary item passes as any other.
 */
// Rule: PM-VOTE-008
internal fun notRefusingNecessary(item: AgendaItem, passed: Boolean) {
    if ((item.necessaryReason != null || item.necessaryReasonSealed != null) && !passed) throw NecessaryNotRefusable(item.id)
}

interface AssemblyRepository : ListCrudRepository<Assembly, UUID> {
    /** The assembly, its row locked until the transaction ends — so two items never take one ordinal. */
    @Query("SELECT * FROM assembly.assembly WHERE id = :id AND entrance_id = :entranceId FOR UPDATE")
    fun lock(id: UUID, entranceId: UUID): Assembly?

    fun findByPetitionId(petitionId: UUID): Assembly?

    fun findByEntranceIdOrderByScheduledAtDescIdAsc(entranceId: UUID): List<Assembly>
}

interface AgendaItemRepository : ListCrudRepository<AgendaItem, UUID> {
    fun findByAssemblyIdOrderByOrdinal(assemblyId: UUID): List<AgendaItem>

    /** The highest ordinal taken off this agenda, so none is given twice: a proxy may name items by it. */
    @Query("SELECT max(ordinal) FROM assembly.agenda_removal WHERE assembly_id = :assemblyId")
    fun lastRemovedOrdinal(assemblyId: UUID): Int?
}
