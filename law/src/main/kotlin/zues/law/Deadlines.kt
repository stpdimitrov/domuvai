package zues.law

import zues.kernel.CivilDate
import zues.kernel.deadline
import zues.kernel.isWeekend
import zues.kernel.rollToWorkingDay
import java.time.LocalDate

/**
 * The statutory non-working-day calendar: weekends (from the kernel), the fixed public holidays, the four Orthodox Easter
 * days, and — from [NonWorkingConfig.substitutionFrom] — the working day or days that stand in for a fixed holiday falling
 * on a Saturday or Sunday. The whole set, and the ГПК чл. 60 roll for ЗУЕС deadlines, is unconfirmed (the recommended
 * reading of 2026-12-30, assumption A12). Rule: PM-SYS-005
 */
data class Holiday(val date: String, val name: String) // date is MM-DD

data class NonWorkingConfig(
    val verified: Boolean,
    val source: String,
    val todoLegal: String?,
    val fixed: List<Holiday>,
    /** The first day a fixed holiday on a weekend moves its rest to the next working day (КТ чл. 154 ал. 2). */
    val substitutionFrom: LegalDate,
)

private val NON_WORKING = NonWorkingConfig(
    verified = false,
    source = "Кодекс на труда чл. 154",
    todoLegal = "PM-SYS-005 — confirm the official non-working-day list, the movable Orthodox Easter days " +
        "(Разпети петък … Велики понеделник) and the КТ чл. 154 ал. 2 weekend-substitution rule against the " +
        "consolidated Кодекс на труда (the substitution's start, 2017-01-01, is from an unofficial account of the 2016 " +
        "amendment; earlier Council of Ministers reshuffles and declared one-off rest days are not held), and confirm " +
        "the ГПК чл. 60 roll rule as it applies to ЗУЕС deadlines.",
    fixed = listOf(
        Holiday("01-01", "Нова година"),
        Holiday("03-03", "Ден на Освобождението на България"),
        Holiday("05-01", "Ден на труда и на международната работническа солидарност"),
        Holiday("05-06", "Гергьовден, Ден на храбростта и на Българската армия"),
        Holiday("05-24", "Ден на българската просвета и култура и на славянската писменост"),
        Holiday("09-06", "Ден на Съединението на България"),
        Holiday("09-22", "Ден на независимостта на България"),
        Holiday("12-24", "Бъдни вечер"),
        Holiday("12-25", "Рождество Христово"),
        Holiday("12-26", "Рождество Христово"),
    ),
    substitutionFrom = "2017-01-01",
)

/** The verification state of the statutory non-working-day set. Rule: PM-SYS-005 */
fun nonWorkingDaysMeta(): NonWorkingConfig = NON_WORKING

/**
 * Orthodox Easter Sunday of [year] in the Gregorian calendar: the Julian computus (Meeus), then the Julian date moved by
 * the calendars' gap in that century. Arithmetic, not a legal number. Rule: PM-SYS-005
 */
fun orthodoxEaster(year: Int): LocalDate {
    val a = year % 4
    val b = year % 7
    val c = year % 19
    val d = (19 * c + 15) % 30
    val e = (2 * a + 4 * b - d + 34) % 7
    val month = (d + e + 114) / 31
    val day = (d + e + 114) % 31 + 1
    val gap = year / 100 - year / 400 - 2 // Julian → Gregorian: 13 days in 1900–2099
    return LocalDate.of(year, month, day).plusDays(gap.toLong())
}

/**
 * Every statutory holiday of [year] under the law in force on `on`, by full date: the fixed list, Good Friday to Easter
 * Monday, and the substitute rest days — each fixed holiday on a Saturday or Sunday gives the first working day after it
 * that is not already a holiday, in date order. The Easter days give none: they fall Friday to Monday by construction.
 * Rule: PM-SYS-005
 */
// TODO(legal): PM-SYS-005 — Easter and the substitution are the recommended reading of docs/legal/assumptions-2026-12-30.md
// §A12, not counsel's answer
fun statutoryHolidaysOfYear(year: Int, on: LegalDate): Map<CivilDate, String> {
    val days = sortedMapOf<CivilDate, String>()
    NON_WORKING.fixed.forEach { days["%04d-%s".format(year, it.date)] = it.name }
    val easter = orthodoxEaster(year)
    listOf(-2L to "Разпети петък", -1L to "Велика събота", 0L to "Великден", 1L to "Велики понеделник")
        .forEach { (offset, name) -> days.putIfAbsent(easter.plusDays(offset).toString(), name) }
    // The substitution is dated by the substitute day itself, not by the caller's legal date `on`: a rest day moved
    // on or after the rule's start is non-working, one before it is not (assumption A12). `on` stays in the signature
    // so callers need not change when the list gains temporal bounds.
    @Suppress("UNUSED_EXPRESSION") on
    val from = NON_WORKING.substitutionFrom
    NON_WORKING.fixed.map { "%04d-%s".format(year, it.date) to it.name }
        .filter { (date, _) -> isWeekend(date) }
        .forEach { (date, name) ->
            var sub = LocalDate.parse(date).plusDays(1).toString()
            while (isWeekend(sub) || days.containsKey(sub)) sub = LocalDate.parse(sub).plusDays(1).toString()
            if (sub >= from) days[sub] = "Почивен ден вместо $name ($date)"
        }
    return days
}

/**
 * The statutory holidays of the year of the legal date `on`, under the law in force that day, as `MM-DD` → name: the
 * fixed list, the Easter days and the substitute rest days of that year. Rule: PM-SYS-005
 */
fun statutoryHolidaysOn(on: LegalDate): Map<String, String> =
    statutoryHolidaysOfYear(LocalDate.parse(on).year, on).mapKeys { (date, _) -> date.substring(5) }

/** A legal deadline may not fall on a weekend or a statutory holiday of its own year. Rule: PM-SYS-005 */
fun isStatutoryNonWorkingDay(d: CivilDate, on: LegalDate): Boolean =
    isWeekend(d) || statutoryHolidaysOfYear(LocalDate.parse(d).year, on).containsKey(LocalDate.parse(d).toString())

/**
 * The single statutory deadline: `days` calendar days from `from`, rolled off any
 * weekend or holiday to the next working day, under the law in force on `on`.
 * The one entry point every module uses. Rule: PM-SYS-004, PM-SYS-005
 */
fun statutoryDeadline(from: CivilDate, days: Int, on: LegalDate): CivilDate =
    deadline(from, days) { d -> isStatutoryNonWorkingDay(d, on) }

/**
 * A statutory term counted in months: the same day [months] months after `from` (the month's last day where that month
 * is shorter), rolled off any weekend or holiday to the next working day as [statutoryDeadline] rolls a term in days,
 * under the law in force on `on`. Rule: PM-SYS-004, PM-SYS-005
 */
fun statutoryMonthDeadline(from: CivilDate, months: Int, on: LegalDate): CivilDate =
    rollToWorkingDay(LocalDate.parse(from).plusMonths(months.toLong()).toString()) { d -> isStatutoryNonWorkingDay(d, on) }
