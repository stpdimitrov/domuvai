package zues.app.identity_org

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.addCalendarDays
import zues.kernel.toSofiaDate
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Which of an item's two moments a target is set for: its first answer, or its resolution (Rule: PM-PMC-012). */
enum class ServiceTarget { RESPONSE, RESOLUTION }

/** The unit the firm states a target in: hours from the item's opening, or Sofia calendar days from its day (PM-SYS-004). */
enum class TargetUnit { HOURS, DAYS }

/**
 * One service of a tier and its target, as the firm's contract states it (Rule: PM-PMC-012): contractual, never a
 * legal number — stored data. It covers items of [kind], of [itemClass] only where named, any class otherwise.
 */
data class ServiceLevel(val service: String, val kind: ServiceItemKind, val itemClass: String?, val target: ServiceTarget, val amount: Int, val unit: TargetUnit)

/** The tier of the firm's catalogue a firm's mandate names, in force from [inForceFrom] until a later one of the same mandate. */
data class ServiceTier(val mandateId: UUID, val inForceFrom: LocalDate, val tier: String, val levels: List<ServiceLevel>) {
    companion object {
        /** The tier [mandateId] names on [day]: the latest begun on or before it — none before the first. */
        // Rule: PM-PMC-012
        fun inForceOn(tiers: List<ServiceTier>, mandateId: UUID, day: LocalDate): ServiceTier? =
            tiers.filter { it.mandateId == mandateId && !it.inForceFrom.isAfter(day) }.maxByOrNull { it.inForceFrom }
    }
}

/** Where an item stands against a target not yet met: past it, or passing it within the next day. */
enum class BreachState { BREACHED, DUE_SOON }

data class ServiceBreach(
    val kind: ServiceItemKind, val itemId: UUID, val itemClass: String?, val service: String, val target: ServiceTarget, val dueAt: Instant?, val dueOn: LocalDate?, val state: BreachState,
)

/** The entrance's breach report: the firm's mandate and tier in force on [on], and every unmet target past or within a day. */
data class ServiceBreachReport(val on: LocalDate, val mandateId: UUID? = null, val tier: String? = null, val breaches: List<ServiceBreach> = emptyList())

/**
 * The open items of an entrance against a tier's targets (Rule: PM-PMC-012), at [now]: a resolved item is off the
 * report; a target already met is off it too. A target in hours is due that many hours after the item opened; one in
 * days at the end of the Sofia calendar day that many days after the day it opened (PM-SYS-004). Past due → BREACHED;
 * due within the next 24 hours (in days: due today) → DUE_SOON, so the breach is seen before the client raises it.
 */
// Rule: PM-PMC-012
// Rule: PM-SYS-004
object ServiceLevelBreaches {
    /** "Within the next day" of the contract (product, not statute): how far ahead a breach is reported. */
    private val AHEAD: Duration = Duration.ofHours(24)

    fun of(levels: List<ServiceLevel>, items: List<ServiceItem>, now: Instant): List<ServiceBreach> {
        val today = LocalDate.parse(toSofiaDate(now))
        return items.filter { it.resolvedAt == null }.flatMap { item ->
            levels.filter { it.kind == item.kind && (it.itemClass == null || it.itemClass == item.itemClass) }
                .filter { it.target == ServiceTarget.RESOLUTION || item.respondedAt == null }
                .mapNotNull { level ->
                    when (level.unit) {
                        TargetUnit.HOURS -> {
                            val due = item.openedAt.plus(Duration.ofHours(level.amount.toLong()))
                            val state = when {
                                !now.isBefore(due) -> BreachState.BREACHED
                                !now.plus(AHEAD).isBefore(due) -> BreachState.DUE_SOON
                                else -> null
                            }
                            state?.let { ServiceBreach(item.kind, item.itemId, item.itemClass, level.service, level.target, due, null, it) }
                        }
                        TargetUnit.DAYS -> {
                            val due = LocalDate.parse(addCalendarDays(toSofiaDate(item.openedAt), level.amount))
                            val state = when {
                                today.isAfter(due) -> BreachState.BREACHED
                                today == due -> BreachState.DUE_SOON
                                else -> null
                            }
                            state?.let { ServiceBreach(item.kind, item.itemId, item.itemClass, level.service, level.target, null, due, it) }
                        }
                    }
                }
        }.sortedWith(compareBy({ it.state }, { it.dueOn ?: LocalDate.parse(toSofiaDate(it.dueAt!!)) }, { it.itemId }))
    }
}

/** This module's table of tiers, one row per service. Added only: a change is a new tier from a later day (Rule: PM-SEC-004). */
@Repository
class ServiceTierStore(private val jdbc: JdbcClient, private val clock: Clock) {

    fun add(entranceId: UUID, t: ServiceTier, by: zues.app.policy.Login) {
        val at = Timestamp.from(clock.instant())
        t.levels.forEach { l ->
            jdbc.sql(
                "INSERT INTO identity_org.service_level (id, entrance_id, mandate_id, in_force_from, tier, service, item_kind, item_class, target, amount, unit, by_issuer, by_subject, recorded_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            ).params(UUID.randomUUID(), entranceId, t.mandateId, t.inForceFrom, t.tier, l.service, l.kind.name, l.itemClass, l.target.name, l.amount, l.unit.name, by.issuer, by.subject, at).update()
        }
    }

    fun ofEntrance(entranceId: UUID): List<ServiceTier> =
        jdbc.sql("SELECT mandate_id, in_force_from, tier, service, item_kind, item_class, target, amount, unit FROM identity_org.service_level WHERE entrance_id = ? ORDER BY in_force_from, mandate_id, service, id")
            .param(entranceId).query { rs, _ ->
                Triple(rs.getObject("mandate_id", UUID::class.java), rs.getObject("in_force_from", LocalDate::class.java), rs.getString("tier")) to ServiceLevel(
                    rs.getString("service"), ServiceItemKind.valueOf(rs.getString("item_kind")), rs.getString("item_class"),
                    ServiceTarget.valueOf(rs.getString("target")), rs.getInt("amount"), TargetUnit.valueOf(rs.getString("unit")),
                )
            }.list().groupBy({ it.first }, { it.second }).map { (k, levels) -> ServiceTier(k.first, k.second, k.third, levels) }
}

/** A tier to record as the firm's contract names it. Each field may be missing: what is missing is said only to whoever may record. */
data class RecordServiceTier(val inForceFrom: LocalDate? = null, val tier: String? = null, val levels: List<ServiceLevel?>? = null)

/**
 * The firm's service catalogue and its breach report (Rule: PM-PMC-012), a professional deployment only (PM-PMC-014).
 * The tier a firm's mandate names is recorded by whoever records the mandate (RECORD_MANDATE) and read by whoever reads
 * the mandates (READ_MANDATES); the breach report names work orders and defect reports, so it is read by whoever reads
 * the entrance's work orders (READ_WORK_ORDERS) — the board, the controller, and a firm's staff where delegated.
 */
@Service
class ServiceLevels(
    private val store: ServiceTierStore,
    private val mandates: MandateStore,
    private val items: ServiceItems,
    private val acts: MandateActLog,
    private val policy: Policy,
    private val clock: Clock,
    private val deployment: Deployment,
) {
    // Rule: PM-PMC-012
    // Rule: PM-PMC-014
    // Rule: PM-SEC-004
    @Transactional
    fun record(by: Asking, entranceId: UUID, mandateId: UUID, request: RecordServiceTier): MandateAnswer<ServiceTier> {
        val decision = policy.decide(by, Action.RECORD_MANDATE, Resource.OfEntrance(entranceId), today())
        val login = by.login?.takeIf { decision.allowed } ?: run {
            by.login?.let { acts.record(MandateAct("RECORD_REFUSED", entranceId, it, decision.ruleId, mandateId, body = StaffAssignment.FIRM_BODY)) }
            return MandateAnswer.Refused(decision.ruleId)
        }
        deployment.require(DeploymentFeature.PROFESSIONAL_MANAGER, "a firm's service levels")
        val from = requireNotNull(request.inForceFrom) { "the day the tier is in force from is required" }
        val tier = request.tier.orEmpty().filterNot { it.isISOControl() }.trim()
        require(tier.isNotEmpty() && tier.length <= 200) { "the tier's name is required, in at most 200 characters (PM-PMC-012)" }   // not-legal: a column width
        val levels = requireNotNull(request.levels) { "the tier's services are required" }.map { requireNotNull(it) { "every service is stated" } }
            .map { it.copy(service = it.service.filterNot(Char::isISOControl).trim(), itemClass = it.itemClass?.trim()?.takeIf(String::isNotEmpty)) }
        require(levels.isNotEmpty()) { "a tier names at least one service with its target (PM-PMC-012)" }
        levels.forEach {
            require(it.service.isNotEmpty() && it.service.length <= 200) { "every service is named, in at most 200 characters" }   // not-legal: a column width
            require(it.amount > 0) { "a target is a positive number of ${it.unit.name.lowercase()}" }
            require(it.itemClass == null || it.itemClass in items.classesOf(it.kind)) { "${it.itemClass} is no class of ${it.kind}: one of ${items.classesOf(it.kind)}, or none for every class" }
        }
        require(levels.map { listOf(it.kind, it.itemClass, it.target) }.toSet().size == levels.size) { "one target per kind, class and target in a tier" }
        val firm = mandates.ofEntrance(entranceId).firstOrNull { it.id == mandateId && it.body == StaffAssignment.FIRM_BODY }
            ?: throw NoSuchElementException("the entrance has no firm's mandate $mandateId")
        require(!from.isBefore(firm.validFrom)) { "a tier is in force no earlier than the firm's mandate" }
        if (store.ofEntrance(entranceId).any { it.mandateId == mandateId && !it.inForceFrom.isBefore(from) }) {
            throw MandateOutOfOrder("the mandate has a tier from $from or later: a change is a new tier from a later day")
        }
        val recorded = ServiceTier(mandateId, from, tier, levels)
        store.add(entranceId, recorded, login)
        return MandateAnswer.Done(recorded)
    }

    /** Every tier the entrance's firm's mandates named, earliest first. */
    // Rule: PM-PMC-012
    @Transactional(readOnly = true)
    fun tiers(by: Asking, entranceId: UUID): MandateAnswer<List<ServiceTier>> {
        val decision = policy.decide(by, Action.READ_MANDATES, Resource.OfEntrance(entranceId), today())
        return if (decision.allowed) MandateAnswer.Done(store.ofEntrance(entranceId)) else MandateAnswer.Refused(decision.ruleId)
    }

    /** The breach report as at now: the firm's mandate in force today and the tier it names today; none → an empty report. */
    // Rule: PM-PMC-012
    // Rule: PM-PMC-014
    @Transactional(readOnly = true)
    fun breaches(by: Asking, entranceId: UUID): MandateAnswer<ServiceBreachReport> {
        val now = clock.instant()
        val today = LocalDate.parse(toSofiaDate(now))
        val decision = policy.decide(by, Action.READ_WORK_ORDERS, Resource.OfEntrance(entranceId), today)
        if (!decision.allowed) return MandateAnswer.Refused(decision.ruleId)
        if (!deployment.has(DeploymentFeature.PROFESSIONAL_MANAGER)) return MandateAnswer.Done(ServiceBreachReport(today))
        val all = mandates.ofEntrance(entranceId)
        val firm = all.filter { it.body == StaffAssignment.FIRM_BODY && it.inForceOn(today, all) }.maxByOrNull { it.validFrom }
            ?: return MandateAnswer.Done(ServiceBreachReport(today))
        val tier = ServiceTier.inForceOn(store.ofEntrance(entranceId), firm.id, today) ?: return MandateAnswer.Done(ServiceBreachReport(today, firm.id))
        return MandateAnswer.Done(ServiceBreachReport(today, firm.id, tier.tier, ServiceLevelBreaches.of(tier.levels, items.of(entranceId), now)))
    }

    private fun today() = LocalDate.parse(toSofiaDate(clock.instant()))
}
