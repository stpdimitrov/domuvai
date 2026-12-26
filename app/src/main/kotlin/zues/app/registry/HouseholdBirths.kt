package zues.app.registry

import org.springframework.data.annotation.Id
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import org.springframework.data.relational.core.mapping.Table
import org.springframework.data.repository.ListCrudRepository
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import zues.kernel.toSofiaDate
import zues.law.constantOn
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * A household member's month and year of birth (Rule: PM-FEE-005), so a child is counted for the management and
 * maintenance charges from the period after their sixth birthday rather than by a flag set by hand. The month and year
 * only, never the day: a charge period is a calendar month, so the month of the birthday is the least that tells which
 * period is the first counted (data minimisation, GDPR art. 5(1)(c)). [bornIn] is stored as that month's first day.
 * Append-only (PM-SEC-004): a correction is a new entry naming the one it [corrects]; [enteredBy] and [enteredAt] say
 * who entered it and when — null [enteredBy] with sign-in off.
 */
@Table("household_member_birth")
data class HouseholdMemberBirth(
    @Id val id: UUID,
    val entranceId: UUID,
    val memberId: UUID,
    val bornIn: LocalDate,
    val corrects: UUID?,
    val enteredBy: UUID?,
    val enteredAt: Instant,
) {
    val month: YearMonth get() = YearMonth.from(bornIn)
}

interface HouseholdMemberBirthRepository : ListCrudRepository<HouseholdMemberBirth, UUID> {
    fun findByEntranceId(entranceId: UUID): List<HouseholdMemberBirth>
    fun findByMemberId(memberId: UUID): List<HouseholdMemberBirth>
}

/** Where a member's count in a period comes from: the month of birth on record, or, with none, the flag set by hand. */
enum class CountingBasis { BIRTH_MONTH, HAND_SET_FLAG }

/** One resident of a unit, and whether the management and maintenance charges of the period count them (PM-FEE-005). */
data class MemberCounted(val memberId: UUID, val unitId: UUID, val counted: Boolean, val basis: CountingBasis)

/** The pure reading of PM-FEE-005, proved without a database. */
object ChildrenCounted {
    /** The entry in force: the one no other entry corrects; null with none on record. */
    fun inForce(entries: List<HouseholdMemberBirth>): HouseholdMemberBirth? {
        val corrected = entries.mapNotNull { it.corrects }.toSet()
        return entries.singleOrNull { it.id !in corrected }
    }

    /**
     * The first period a person born in [bornIn] is counted in: the month after the one of their [ageNotCounted]th
     * birthday. A birthday falls in that month on some day, so it falls mid-period and the count starts the period after;
     * born on the 1st, the month is still not counted — never a child under the age, the reading the day-less entry gives.
     */
    // Rule: PM-FEE-005
    fun countedFrom(bornIn: YearMonth, ageNotCounted: Int): YearMonth = bornIn.plusYears(ageNotCounted.toLong()).plusMonths(1)

    /** Counted in [period]: from the month of birth when one is on record, else not when the hand-set flag says a child. */
    // Rule: PM-FEE-005
    fun of(member: HouseholdMember, bornIn: YearMonth?, period: YearMonth, ageNotCounted: Int): MemberCounted =
        if (bornIn != null) MemberCounted(member.id, member.unitId, period >= countedFrom(bornIn, ageNotCounted), CountingBasis.BIRTH_MONTH)
        else MemberCounted(member.id, member.unitId, !member.isChildUnder6, CountingBasis.HAND_SET_FLAG)
}

/**
 * The registry's published read of who the management and maintenance charges of a period count (Rule: PM-FEE-005).
 * Money reads this port, never the tables (ADR-003). Implemented in-module by [HouseholdCountingAdapter].
 */
interface HouseholdCounting {
    /**
     * The entrance's residents on [on] — the period's legal date — each counted or not in [period]. The age is the law's
     * CHILD_AGE_NOT_COUNTED in force on [on] (PM-SYS-002). A member with no month of birth keeps the hand-set flag, so a
     * figure changes only once a month of birth is entered.
     */
    fun forPeriod(entranceId: UUID, period: YearMonth, on: LocalDate): List<MemberCounted>
}

@Component
class HouseholdCountingAdapter(
    private val household: HouseholdMemberRepository,
    private val births: HouseholdMemberBirthRepository,
) : HouseholdCounting {
    // Rule: PM-FEE-005
    override fun forPeriod(entranceId: UUID, period: YearMonth, on: LocalDate): List<MemberCounted> {
        val age = constantOn("CHILD_AGE_NOT_COUNTED", on.toString()).value.toInt()
        val bornIn = births.findByEntranceId(entranceId).groupBy { it.memberId }.mapValues { (_, e) -> ChildrenCounted.inForce(e)?.month }
        return household.findByEntranceId(entranceId)
            .filter { it.validFrom <= on && (it.validTo == null || on < it.validTo) }
            .map { ChildrenCounted.of(it, bornIn[it.id], period, age) }
    }
}

/** What the manager or the board enters: the month of birth, `YYYY-MM`. */
data class RecordBirthMonth(val bornIn: String?)

/** The book's entries of a member's month of birth: entered once each, never changed; a new one corrects the one in force. */
@Service
class HouseholdBirthEntries(
    private val household: HouseholdMemberRepository,
    private val births: HouseholdMemberBirthRepository,
    private val aggregates: JdbcAggregateTemplate,
    private val clock: Clock,
) {
    /** Everything is checked before anything is stored; a refusal is an [IllegalArgumentException] naming the rule. */
    // Rule: PM-FEE-005
    // Rule: PM-SEC-004
    @Transactional
    fun record(entranceId: UUID, unitId: UUID, memberId: UUID, entry: RecordBirthMonth, enteredBy: UUID?): UUID {
        // one answer whether the member is missing or of another unit or entrance: a manager here learns nothing of others
        household.findById(memberId).orElse(null)?.takeIf { it.entranceId == entranceId && it.unitId == unitId }
            ?: throw NoSuchElementException("no resident $memberId in unit $unitId")
        val text = requireNotNull(entry.bornIn?.trim()?.takeIf { it.isNotEmpty() }) { "PM-FEE-005: the month of birth is given as YYYY-MM" }
        val month = runCatching { YearMonth.parse(text) }.getOrElse { throw IllegalArgumentException("PM-FEE-005: the month of birth is given as YYYY-MM, not '$text'") }
        val now = clock.instant()
        require(month <= YearMonth.from(LocalDate.parse(toSofiaDate(now)))) { "PM-FEE-005: the month of birth $month is after this month" }
        return aggregates.insert(
            HouseholdMemberBirth(
                id = UUID.randomUUID(),
                entranceId = entranceId,
                memberId = memberId,
                bornIn = month.atDay(1),
                corrects = ChildrenCounted.inForce(births.findByMemberId(memberId))?.id,
                enteredBy = enteredBy,
                enteredAt = now.truncatedTo(ChronoUnit.MICROS),
            ),
        ).id
    }
}
