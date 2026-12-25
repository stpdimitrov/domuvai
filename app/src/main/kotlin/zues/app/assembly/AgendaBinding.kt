package zues.app.assembly

import org.springframework.data.annotation.Id
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import zues.law.CATALOGUE_VERSION
import zues.law.Constant
import zues.law.ENGINE_VERSION
import zues.law.LegalDate
import zues.law.MajorityRule
import zues.law.constantInForce
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * What one agenda item was bound to, on which legal date and why — added to, never changed (Rule: PM-SYS-002). The item
 * is bound as it is put on the agenda ([BindingCause.ADDED]) and again on every move of its assembly to another day
 * ([BindingCause.MOVED]); the item's own `majority_rule_id` is its newest binding, and every earlier one stays here.
 */
@Table("agenda_binding")
data class AgendaBinding(
    @Id val id: UUID,
    val entranceId: UUID,
    val assemblyId: UUID,
    val agendaItemId: UUID,
    val legalDate: LocalDate,
    val majorityRuleId: String,
    val cause: String,               // BindingCause
    val basis: String,
    val basisHash: String,
    val lawVersion: String,
    val engineVersion: String,
    val boundAt: Instant,
)

enum class BindingCause { ADDED, MOVED }

interface AgendaBindingRepository : ListCrudRepository<AgendaBinding, UUID> {
    fun findByAgendaItemIdOrderByBoundAtAscIdAsc(agendaItemId: UUID): List<AgendaBinding>
}

/** The quorum rows of each sitting, as the law has them on [on] — the rows the assembly will be weighed on (PM-GA-012). */
private val QUORUM_CODES = listOf("GA_QUORUM_PCT", "GA_REDUCED_QUORUM_PCT", "GA_LAST_SITTING_QUORUM_PCT")

/** The quorum rows in force on [on]; a day with none of a row in force cannot be met on, so it is refused, never guessed (PM-SYS-001). */
// Rule: PM-GA-012
// Rule: PM-SYS-002
// TODO(legal): PM-GA-012 — the quorum rows in zues.law are the recommended answer of 2026-12-24, not confirmed by counsel
internal fun quorumRowsOn(on: LegalDate): List<Constant> = QUORUM_CODES.map {
    constantInForce(it, on) ?: throw MajorityPending("no quorum row $it is in force on $on: the assembly cannot meet on that day (PM-GA-012) — stop and ask (PM-SYS-001)")
}

/** The binding of [item] to [majority] on [on], its basis stating the majority row and the quorum rows of that day, hashed. */
// Rule: PM-SYS-002
internal fun binding(item: AgendaItem, majority: MajorityRule, on: LegalDate, cause: BindingCause, at: Instant): AgendaBinding {
    val basis = (
        listOf(
            "item ${item.id} (${item.itemType}) of assembly ${item.assemblyId} bound on legal date $on, $cause",
            "majority ${majority.id}: ${majority.comparison} ${majority.thresholdPct}% of ${majority.denominator} (${majority.rule}, ${majority.source})",
        ) + quorumRowsOn(on).map { "quorum ${it.code}@${it.inForceFrom}: ${it.value}% (${it.rule}, ${it.source})" }
        ).joinToString("\n")
    val hash = MessageDigest.getInstance("SHA-256").digest(basis.toByteArray()).joinToString("") { "%02x".format(it) }
    return AgendaBinding(
        UUID.randomUUID(), item.entranceId, item.assemblyId, item.id, LocalDate.parse(on), majority.id, cause.name,
        basis, hash, CATALOGUE_VERSION, ENGINE_VERSION, at.truncatedTo(ChronoUnit.MICROS),
    )
}
