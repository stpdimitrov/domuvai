package zues.app.maintenance

import zues.law.Comparison
import zues.law.Denominator
import zues.law.MajorityNotInForce
import zues.law.WARRANTY_MIN_YEARS_CONSTRUCTION_FINISHING
import zues.law.WARRANTY_MIN_YEARS_LOAD_BEARING_NEW
import zues.law.WARRANTY_MIN_YEARS_LOAD_BEARING_RESTORED
import zues.law.WARRANTY_MIN_YEARS_WATERPROOFING
import zues.law.WARRANTY_MIN_YEARS_WATERPROOFING_AGGRESSIVE
import zues.law.constantInForce
import zues.law.majorityRuleOn
import zues.kernel.calendarDaysBetween
import java.time.LocalDate
import java.util.UUID

/** The four classes of works (Rule: PM-MNT-001) — mandatory on every work order: the class decides the route. */
enum class WorkClass { NECESSARY, URGENT, USEFUL, LUXURY }

/** How a class of works is approved. */
enum class Approval {
    /** the general assembly decides, but cannot refuse: a vote against escalates the order (PM-VOTE-008, PM-MNT-002) */
    ASSEMBLY_CANNOT_REFUSE,
    /** the manager decides under the assembly's standing authorisation, and the next assembly ratifies (PM-VOTE-009) */
    STANDING_AUTHORISATION,
    /** the general assembly decides by the majority the law sets for the class */
    ASSEMBLY_MAJORITY,
    /** a defect of completed works within the contract's warranty: the contractor remedies it, nothing from the fund (PM-MNT-016) */
    CONTRACTOR_WARRANTY,
}

/** The majority a class needs, as the law module states it on the legal date — its denominator always named (ADR-008). */
data class ClassMajority(
    val itemType: String, val thresholdPct: String, val comparison: Comparison, val denominator: Denominator,
    val inForceFrom: String, val rule: String,
)

/**
 * The route a class decides. [majority] is the law's, where it holds one in force; [pending] says what counsel is asked
 * where the law names none — then nothing the assembly decides can approve the order yet.
 */
data class WorkRoute(
    val workClass: WorkClass,
    val approval: Approval,
    val refusable: Boolean,
    val majority: ClassMajority?,
    val pending: String?,
    val rule: String,
    /** On a defect within warranty: the contractor it is routed to, and the last day of the contract's warranty (PM-MNT-016). */
    val contractor: String? = null,
    val warrantyEnds: LocalDate? = null,
)

/** The agenda item type whose majority a class of works needs — for the classes the assembly may refuse. */
internal val ITEM_TYPE: Map<WorkClass, String> = mapOf(WorkClass.USEFUL to "USEFUL_EXPENSE", WorkClass.LUXURY to "LUXURY_EXPENSE")

/**
 * The route of [workClass] on the legal date [on] (Rule: PM-MNT-001, PM-SYS-002). Necessary and urgent works cannot be
 * refused (PM-VOTE-008); urgent ones go the expedited way (PM-VOTE-009); useful ones need the law's majority (PM-VOTE-005);
 * luxury ones the majority counsel has yet to confirm — read from the law module, never typed here.
 */
// Rule: PM-MNT-001
// Rule: PM-VOTE-008
// Rule: PM-VOTE-005
fun routeOf(workClass: WorkClass, on: LocalDate): WorkRoute = when (workClass) {
    WorkClass.NECESSARY -> WorkRoute(workClass, Approval.ASSEMBLY_CANNOT_REFUSE, false, null, null, "PM-VOTE-008")
    WorkClass.URGENT -> WorkRoute(workClass, Approval.STANDING_AUTHORISATION, false, null, null, "PM-VOTE-009")
    WorkClass.USEFUL, WorkClass.LUXURY -> {
        val type = ITEM_TYPE.getValue(workClass)
        try {
            val m = majorityRuleOn(type, on.toString())
            WorkRoute(workClass, Approval.ASSEMBLY_MAJORITY, true, ClassMajority(type, m.thresholdPct, m.comparison, m.denominator, m.inForceFrom, m.rule), null, m.rule)
        } catch (e: MajorityNotInForce) {
            // TODO(legal): PM-MNT-001 — no majority for luxury works is confirmed; the law module holds the question.
            WorkRoute(workClass, Approval.ASSEMBLY_MAJORITY, true, null, e.pending?.todoLegal ?: e.message, e.pending?.rule ?: "PM-MNT-001")
        }
    }
}

/**
 * What becomes of an order: taken by the manager under a standing authorisation (urgent works, PM-MNT-003), approved by
 * the assembly's decision — for a taken order, its ratification — or, where the class cannot be refused, escalated.
 */
enum class WorkStatus {
    RAISED, TAKEN, APPROVED, ESCALATED,
    /** the works are done: by whom, on what day, under what warranty — kept with the order (PM-MNT-016) */
    COMPLETED,
    /** a defect within the warranty of the works it is a defect of: routed to their contractor (PM-MNT-016) */
    CONTRACTOR_WARRANTY,
}

/** Where urgent works taken under a standing authorisation are to be paid from (Rule: PM-MNT-003). Recorded, never posted: no money moves here. */
enum class Funding { REPAIR_FUND }

/** The manager may not take this order under a standing authorisation: a 409 naming the rule. */
class UrgentNotTaken(message: String, val ruleId: String = "PM-MNT-003") : IllegalStateException(message)

/**
 * The manager takes an order of [route], now [status], under a standing authorisation (Rule: PM-MNT-003, PM-VOTE-009):
 * only urgent works, only once, and only where [authorised] — a standing authorisation of the general assembly is in
 * force on the legal day. Taken, it is funded from the repair fund and waits for the next assembly's ratification.
 */
// Rule: PM-MNT-003
// Rule: PM-VOTE-009
fun take(route: WorkRoute, status: WorkStatus, authorised: Boolean): Pair<WorkStatus, Funding> {
    if (route.approval == Approval.CONTRACTOR_WARRANTY) throw UrgentNotTaken("a defect within warranty is its contractor's to remedy: nothing is taken from the fund for it", "PM-MNT-016")
    if (route.approval != Approval.STANDING_AUTHORISATION) {
        throw UrgentNotTaken("only urgent works are taken under a standing authorisation (PM-MNT-003); a ${route.workClass} order goes to the assembly")
    }
    if (status != WorkStatus.RAISED) throw UrgentNotTaken("the order is already ${status}; it is taken once (PM-MNT-003)")
    if (!authorised) {
        throw UrgentNotTaken("no standing authorisation of the general assembly is in force under this decision today: urgent works are taken only under one (PM-MNT-003, PM-VOTE-009)")
    }
    return WorkStatus.TAKEN to Funding.REPAIR_FUND
}

/** The assembly's decision on an order, as its published port answers it — with the agenda item it was taken on, where a sitting took it. */
data class AssemblyAnswer(val passed: Boolean, val itemType: String?, val agendaItemId: UUID? = null)

/** A decision that cannot be put on this order: a 409, naming why. */
class DecisionDoesNotApprove(message: String) : IllegalStateException(message)

/**
 * The next status of an order of [route] now [status], on the assembly's [answer] (Rule: PM-MNT-001, PM-MNT-002): a
 * passed decision approves it — under the class's own majority where the class needs one; a decision against a work the
 * assembly cannot refuse escalates it, never closes it. A decision against a refusable work is not taken as one here:
 * the port cannot tell a vote against from an id it does not know, so nothing is closed on it. An order [taken] under a
 * standing authorisation is decided only by the decision on its own ratification item [ratificationItem] (PM-MNT-003):
 * passed, it is ratified; against, it is escalated — any other decision, passed or not, is refused. A defect within
 * warranty is its contractor's: no decision of the assembly is put on it (PM-MNT-016).
 */
// Rule: PM-MNT-001
// Rule: PM-MNT-002
// Rule: PM-MNT-003
// Rule: PM-MNT-016
fun next(route: WorkRoute, status: WorkStatus, answer: AssemblyAnswer, taken: Boolean = false, ratificationItem: UUID? = null): Pair<WorkStatus, String> {
    if (status == WorkStatus.APPROVED) throw DecisionDoesNotApprove("the order is already approved")
    if (route.approval == Approval.CONTRACTOR_WARRANTY) throw DecisionDoesNotApprove("a defect within warranty is its contractor's to remedy (PM-MNT-016): the assembly decides nothing on it")
    if (taken) {
        if (ratificationItem == null || answer.agendaItemId != ratificationItem) {
            throw DecisionDoesNotApprove("a taken order is decided only by the assembly's decision on its own ratification item (PM-MNT-003)")
        }
        return if (answer.passed) WorkStatus.APPROVED to "PM-MNT-003" else WorkStatus.ESCALATED to "PM-VOTE-008"
    }
    if (!answer.passed) {
        if (route.refusable) throw DecisionDoesNotApprove("no decision of the assembly passed under this id; a ${route.workClass} order is not closed on it")
        return WorkStatus.ESCALATED to (if (route.workClass == WorkClass.NECESSARY) "PM-MNT-002" else "PM-VOTE-008")
    }
    if (route.refusable) {
        val majority = route.majority ?: throw DecisionDoesNotApprove("no majority is confirmed for ${route.workClass} works: ${route.pending}")
        if (answer.itemType != majority.itemType) {
            throw DecisionDoesNotApprove("the decision was taken as ${answer.itemType ?: "no item type"}; ${route.workClass} works need ${majority.itemType} (${majority.rule})")
        }
    }
    return WorkStatus.APPROVED to "PM-MNT-001"
}

/**
 * Completed works as the contract states them (Rule: PM-MNT-016): who did them, the day they were completed, and the
 * warranty the contract gives, in whole months — the contract's; with [worksCategory] and [commissionedOn], the least
 * the law sets is read beside it as [warrantyMinimum], a warning, never a refusal.
 */
data class Completion(
    val contractor: String, val completedOn: LocalDate, val warrantyMonths: Int,
    val worksCategory: WorksCategory? = null, val commissionedOn: LocalDate? = null,
) {
    init {
        require(warrantyMonths > 0) { "the contract's warranty is a whole number of months, more than none (PM-MNT-016)" }
        require(commissionedOn == null || !commissionedOn.isBefore(completedOn)) { "works are commissioned on or after their completion (PM-MNT-016)" }
    }

    /** The law's least warranty for the works' category beside the contract's, or none when no category is named. */
    val warrantyMinimum: WarrantyMinimum? get() = worksCategory?.let { warrantyMinimumOf(this, it) }

    /** The last day of the contractor's liability: the same day [warrantyMonths] months on (the month's last where shorter); a contract's term, never rolled. */
    val warrantyEnds: LocalDate get() = completedOn.plusMonths(warrantyMonths.toLong())

    /** Whether a defect found on [day] — a Sofia calendar day — is within the warranty: from completion through its last day. */
    fun covers(day: LocalDate): Boolean = calendarDaysBetween(completedOn, day) >= 0 && calendarDaysBetween(day, warrantyEnds) >= 0
}

/**
 * The route of a defect of [workClass], raised on [raisedOn], of the works [completed] (Rule: PM-MNT-016): within the
 * warranty, to the contractor — nothing from the fund; outside it, or of works not completed, the class's own route.
 */
// Rule: PM-MNT-016
fun defectRouteOf(workClass: WorkClass, raisedOn: LocalDate, completed: Completion?): WorkRoute =
    if (completed != null && completed.covers(raisedOn)) {
        WorkRoute(workClass, Approval.CONTRACTOR_WARRANTY, false, null, null, "PM-MNT-016", completed.contractor, completed.warrantyEnds)
    } else {
        routeOf(workClass, raisedOn)
    }

/** The categories of works the law sets a least warranty for (PM-MNT-016), each read from its own row of the law module. */
enum class WorksCategory(val law: String) {
    WATERPROOFING_INSULATION(WARRANTY_MIN_YEARS_WATERPROOFING),
    WATERPROOFING_INSULATION_AGGRESSIVE(WARRANTY_MIN_YEARS_WATERPROOFING_AGGRESSIVE),
    CONSTRUCTION_AND_FINISHING(WARRANTY_MIN_YEARS_CONSTRUCTION_FINISHING),
    LOAD_BEARING_RESTORED(WARRANTY_MIN_YEARS_LOAD_BEARING_RESTORED),
    LOAD_BEARING_NEW(WARRANTY_MIN_YEARS_LOAD_BEARING_NEW),
}

/**
 * The law's least warranty for a category of works beside the contract's (PM-MNT-016): [minimumYears] in force on the
 * commissioning day, running from it to [minimumEnds]; [short] when the contract's warranty ends before that — a warning.
 * Without a commissioning day none of the three is computed: the start for repairs with none is [open].
 */
data class WarrantyMinimum(val category: WorksCategory, val minimumYears: Int?, val minimumEnds: LocalDate?, val short: Boolean?, val open: String?)

/** Rule: PM-MNT-016 — the least warranty the law sets for [category], read on the commissioning day; warned of, never refused. */
// Rule: PM-MNT-016
// TODO(legal): PM-MNT-016 — the least warranties are the recommended answer of 2026-12-24 (11.6), not confirmed by counsel; the start for repairs with no commissioning is OPEN.
fun warrantyMinimumOf(c: Completion, category: WorksCategory): WarrantyMinimum {
    val commissioned = c.commissionedOn
        ?: return WarrantyMinimum(category, null, null, null, "no commissioning day: from when the least warranty runs for repairs with none is open (PM-MNT-016)")
    val years = constantInForce(category.law, commissioned.toString())?.value?.toInt()
        ?: return WarrantyMinimum(category, null, null, null, "the law module holds no least warranty for $category on $commissioned (PM-MNT-016)")
    val ends = commissioned.plusYears(years.toLong())
    return WarrantyMinimum(category, years, ends, c.warrantyEnds.isBefore(ends), null)
}
