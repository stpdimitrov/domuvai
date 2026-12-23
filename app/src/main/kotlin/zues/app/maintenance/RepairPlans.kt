package zues.app.maintenance

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.app.assembly.GaDecisions
import zues.app.money.BudgetLine
import zues.app.money.Budgets
import zues.app.money.FundAdequacies
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Policy
import zues.app.policy.Resource
import zues.kernel.toSofiaDate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.security.MessageDigest
import java.sql.SQLException
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

/** What the plan provides for a common part, in the words of чл. 11 ал. 1 т. 8 (Rule: PM-MNT-015). */
enum class PlanWorks { REPAIR, RECONSTRUCTION, CONVERSION }

/** One item of a repair plan as asked: which common part, repair, reconstruction or conversion, the works' class (PM-MNT-001), the year it is planned for, its estimate in EUR minor units. */
data class PlanItem(val commonPart: String? = null, val works: PlanWorks? = null, val worksClass: WorkClass? = null, val plannedYear: Int? = null, val estimateMinor: Long? = null)

/** A plan, or an amendment to the one before, as the general assembly adopted it: its passed decision, the day, the years it covers, its items. */
data class AdoptPlan(val decisionId: String? = null, val adoptedOn: LocalDate? = null, val fromYear: Int? = null, val toYear: Int? = null, val items: List<PlanItem>? = null)

data class RepairPlanItem(val seq: Int, val commonPart: String, val works: PlanWorks, val worksClass: WorkClass, val plannedYear: Int, val estimateMinor: Long)

/** One version of the plan: version 1 the plan, each later one an amendment adopted by its own decision. Never changed. */
data class RepairPlan(
    val planId: UUID, val version: Int, val decisionId: String, val adoptedOn: LocalDate, val fromYear: Int, val toYear: Int,
    val recordedAt: Instant, val basisHash: String, val lawVersion: String, val engineVersion: String, val items: List<RepairPlanItem>,
)

/** A year of the plan in force: its total beside the budget adopted for the year and the fund's projected contributions — none where there is none. */
data class PlanYear(val year: Int, val planMinor: Long, val budgetDecisionId: String?, val budgetLines: List<BudgetLine>?, val fundContributionsMinor: Long?)

/** The plan in force on [on] — its version, none before the first is adopted — its years, and every version adopted. */
data class RepairPlanStanding(val entranceId: UUID, val on: LocalDate, val inForce: Int?, val years: List<PlanYear>, val versions: List<RepairPlan>)

/** The version in force on the legal date [on] (Rule: PM-MNT-015): the latest adopted by then; an amendment replaces what it amends from its adoption. */
// Rule: PM-MNT-015
fun planInForce(versions: List<RepairPlan>, on: LocalDate): RepairPlan? = versions.filter { !it.adoptedOn.isAfter(on) }.maxByOrNull { it.version }

/** Each year of [plan] (Rule: PM-MNT-015): its items' total, the [budget] adopted for it, and the [fund]'s projected contributions to it. Pure. */
// Rule: PM-MNT-015
fun planYears(plan: RepairPlan, budget: (Int) -> Pair<String, List<BudgetLine>>?, fund: Map<Int, Long>): List<PlanYear> =
    (plan.fromYear..plan.toYear).map { year ->
        val adopted = budget(year)
        PlanYear(year, plan.items.filter { it.plannedYear == year }.sumOf { it.estimateMinor }, adopted?.first, adopted?.second, fund[year])
    }

/** The plan's basis as canonical JSON — keys sorted, byte-stable — and its SHA-256. */
internal object PlanBasis {
    private val mapper = ObjectMapper().configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
    fun of(entranceId: UUID, version: Int, decisionId: String, adoptedOn: LocalDate, fromYear: Int, toYear: Int, items: List<RepairPlanItem>): String =
        mapper.writeValueAsString(
            sortedMapOf(
                "entranceId" to entranceId.toString(), "version" to version, "decisionId" to decisionId, "adoptedOn" to adoptedOn.toString(),
                "fromYear" to fromYear, "toYear" to toYear, "currency" to "EUR",
                "items" to items.map { sortedMapOf("seq" to it.seq, "commonPart" to it.commonPart, "works" to it.works.name, "worksClass" to it.worksClass.name, "plannedYear" to it.plannedYear, "estimateMinor" to it.estimateMinor) },
            ),
        )
    fun hash(basis: String): String = MessageDigest.getInstance("SHA-256").digest(basis.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}

/** The module's plan tables, added to and read; both append-only — the database sees to that. */
@Repository
class RepairPlanStore(private val jdbc: JdbcClient) {

    fun add(entranceId: UUID, p: RepairPlan, basis: String, actedBy: UUID?) {
        jdbc.sql(
            "INSERT INTO maintenance.repair_plan (id, entrance_id, version, decision_id, adopted_on, from_year, to_year, recorded_at, acted_by, basis, basis_hash, law_version, engine_version) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        ).params(p.planId, entranceId, p.version, p.decisionId, p.adoptedOn, p.fromYear, p.toYear, Timestamp.from(p.recordedAt), actedBy, basis, p.basisHash, p.lawVersion, p.engineVersion).update()
        for (i in p.items) {
            jdbc.sql("INSERT INTO maintenance.repair_plan_item (plan_id, entrance_id, seq, common_part, works, works_class, planned_year, estimate_minor) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
                .params(p.planId, entranceId, i.seq, i.commonPart, i.works.name, i.worksClass.name, i.plannedYear, i.estimateMinor).update()
        }
    }

    fun versions(entranceId: UUID): List<RepairPlan> {
        val items = jdbc.sql("SELECT plan_id, seq, common_part, works, works_class, planned_year, estimate_minor FROM maintenance.repair_plan_item WHERE entrance_id = ? ORDER BY seq")
            .param(entranceId).query { rs, _ ->
                rs.getObject("plan_id", UUID::class.java) to RepairPlanItem(
                    rs.getInt("seq"), rs.getString("common_part"), PlanWorks.valueOf(rs.getString("works")), WorkClass.valueOf(rs.getString("works_class")), rs.getInt("planned_year"), rs.getLong("estimate_minor"),
                )
            }.list().groupBy({ it.first }, { it.second })
        return jdbc.sql("SELECT id, version, decision_id, adopted_on, from_year, to_year, recorded_at, basis_hash, law_version, engine_version FROM maintenance.repair_plan WHERE entrance_id = ? ORDER BY version")
            .param(entranceId).query { rs, _ ->
                val id = rs.getObject("id", UUID::class.java)
                RepairPlan(
                    id, rs.getInt("version"), rs.getString("decision_id"), rs.getObject("adopted_on", LocalDate::class.java), rs.getInt("from_year"), rs.getInt("to_year"),
                    rs.getTimestamp("recorded_at").toInstant(), rs.getString("basis_hash"), rs.getString("law_version"), rs.getString("engine_version"), items[id].orEmpty(),
                )
            }.list()
    }
}

/**
 * An entrance's plan for repairs, reconstruction and conversion of the common parts, and its amendments (MNT-05,
 * Rule: PM-MNT-015). Recorded by the manager and the board, read by them and the controller — the work orders' access,
 * no line of its own. The assembly's decision is read through its published port; the budget and the fund through
 * money's (ADR-003) — nothing is posted. Serves BOTH modes.
 */
@Service
class RepairPlans(
    private val store: RepairPlanStore, private val policy: Policy, private val decisions: GaDecisions,
    private val budgets: Budgets, private val fund: FundAdequacies, private val clock: Clock,
) {

    // Rule: PM-MNT-015, PM-MNT-001
    @Transactional
    fun adopt(by: Asking, entranceId: UUID, plan: AdoptPlan): RepairPlan {
        val today = gate(by, Action.RECORD_WORK_ORDER, entranceId)
        val decisionId = plan.decisionId?.trim().orEmpty()
        require(decisionId.isNotEmpty() && decisionId.length <= 100) { "the general assembly's decision that adopted the plan is named by its id (PM-MNT-015)" }   // not-legal: a column width
        val adoptedOn = requireNotNull(plan.adoptedOn) { "the day the general assembly adopted the plan is required (PM-MNT-015)" }
        require(!adoptedOn.isAfter(today)) { "a plan is recorded once adopted: not after today (PM-MNT-015)" }
        val from = requireNotNull(plan.fromYear) { "the first year the plan covers is required (PM-MNT-015)" }
        val to = requireNotNull(plan.toYear) { "the last year the plan covers is required (PM-MNT-015)" }
        require(from in 1..9999 && to in from..minOf(9999, from + 99)) { "a plan covers calendar years, the last not before the first, at most 100 of them (PM-MNT-015)" }   // not-legal: a request bound
        val asked = plan.items.orEmpty()
        require(asked.isNotEmpty() && asked.size <= 500) { "a plan names its works: between 1 and 500 items (PM-MNT-015)" }   // not-legal: a request bound
        val items = asked.mapIndexed { i, it ->
            val part = it.commonPart.orEmpty().filterNot { c -> c.isISOControl() }.trim()
            require(part.isNotEmpty() && part.length <= 500) { "item ${i + 1}: the common part is named, in at most 500 characters (PM-MNT-015)" }   // not-legal: a column width
            val works = requireNotNull(it.works) { "item ${i + 1}: repair, reconstruction or conversion is required (PM-MNT-015)" }
            val worksClass = requireNotNull(it.worksClass) { "item ${i + 1}: the works' class is required (PM-MNT-001)" }
            val year = requireNotNull(it.plannedYear) { "item ${i + 1}: the year it is planned for is required (PM-MNT-015)" }
            require(year in from..to) { "item ${i + 1}: planned for $year, outside the plan's years $from–$to (PM-MNT-015)" }
            val estimate = requireNotNull(it.estimateMinor) { "item ${i + 1}: its estimate, in EUR minor units, is required (PM-MNT-015)" }
            require(estimate > 0) { "item ${i + 1}: an estimate is above zero EUR minor units (PM-MNT-015)" }
            RepairPlanItem(i + 1, part, works, worksClass, year, estimate)
        }
        check(decisions.passed(entranceId, decisionId)) { "the general assembly adopts the plan and its amendments: $decisionId is no passed decision of it (PM-MNT-015)" }
        val before = store.versions(entranceId)
        check(before.none { it.decisionId == decisionId }) { "the decision $decisionId already adopted version ${before.first { it.decisionId == decisionId }.version} of the plan (PM-MNT-015)" }
        before.lastOrNull()?.let { check(!adoptedOn.isBefore(it.adoptedOn)) { "an amendment is adopted on or after the version it amends, ${it.adoptedOn} (PM-MNT-015)" } }
        val version = (before.lastOrNull()?.version ?: 0) + 1
        val basis = PlanBasis.of(entranceId, version, decisionId, adoptedOn, from, to, items)
        val adopted = RepairPlan(UUID.randomUUID(), version, decisionId, adoptedOn, from, to, now(), PlanBasis.hash(basis), CATALOGUE_VERSION, ENGINE_VERSION, items)
        try {
            store.add(entranceId, adopted, basis, by.party)
        } catch (e: DataIntegrityViolationException) {
            when ((e.rootCause as? SQLException)?.sqlState) {
                "23503" -> throw NoSuchElementException("no entrance $entranceId")
                "23505" -> throw IllegalStateException("another version of the plan was adopted meanwhile: read it and amend that (PM-MNT-015)")
                else -> throw e
            }
        }
        return adopted
    }

    /** The plan in force today in Sofia, each year beside the budget and the fund's projection; reads only, posts nothing. */
    // Rule: PM-MNT-015
    fun standing(by: Asking, entranceId: UUID): RepairPlanStanding {
        val today = gate(by, Action.READ_WORK_ORDERS, entranceId)
        val versions = store.versions(entranceId)
        val current = planInForce(versions, today) ?: return RepairPlanStanding(entranceId, today, null, emptyList(), versions)
        val contributions = try {
            fund.projectThrough(entranceId, current.toYear).years.associate { it.year to it.inflowMinor }
        } catch (_: NoSuchElementException) {
            emptyMap()                                                                    // no fund account: no projection
        }
        val years = planYears(current, { y -> budgets.adopted(entranceId, y)?.let { it.decisionId to it.lines } }, contributions)
        return RepairPlanStanding(entranceId, today, current.version, years, versions)
    }

    /** Today in Sofia when the policy allows; otherwise refused. */
    private fun gate(by: Asking, action: Action, entranceId: UUID): LocalDate {
        val today = LocalDate.parse(toSofiaDate(clock.instant()))
        if (by.login == null || !policy.decide(by, action, Resource.OfEntrance(entranceId), today).allowed) throw WorkOrderForbidden(action.governedBy)
        return today
    }

    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
}
