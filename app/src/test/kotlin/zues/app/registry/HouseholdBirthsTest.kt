package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.law.constantOn
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * A member's month of birth and the count it gives (PM-FEE-005): counted from the period after the sixth birthday, the
 * age read from the law on the period's legal date; a member with none keeps the hand-set flag. Repositories mocked —
 * the stored rows, their history and the database's refusals are HouseholdBirthIT's.
 */
class HouseholdBirthsTest {

    private val household: HouseholdMemberRepository = mock()
    private val births: HouseholdMemberBirthRepository = mock()
    private val aggregates: JdbcAggregateTemplate = mock()
    // 2026-12-31T22:30Z is already 2027-01-01 in Sofia: "this month" is read through toSofiaDate, never off the UTC clock
    private val clock = Clock.fixed(Instant.parse("2026-12-31T22:30:00Z"), ZoneOffset.UTC)
    private val entries = HouseholdBirthEntries(household, births, aggregates, clock)
    private val counting = HouseholdCountingAdapter(household, births)

    private val entranceId = UUID.randomUUID()
    private val unitId = UUID.randomUUID()
    private val child = member(childUnder6 = true)
    private val flagged = member(childUnder6 = true)
    private val grown = member(childUnder6 = false)

    private fun member(childUnder6: Boolean) =
        HouseholdMember(UUID.randomUUID(), entranceId, unitId, null, childUnder6, LocalDate.of(2020, 1, 1), null)

    private fun birth(memberId: UUID, month: String, corrects: UUID? = null) =
        HouseholdMemberBirth(UUID.randomUUID(), entranceId, memberId, YearMonth.parse(month).atDay(1), corrects, null, Instant.parse("2026-01-01T00:00:00Z"))

    @BeforeEach
    fun stub() {
        whenever(household.findByEntranceId(entranceId)).thenReturn(listOf(child, flagged, grown))
        whenever(household.findById(child.id)).thenReturn(Optional.of(child))
        whenever(aggregates.insert(any<HouseholdMemberBirth>())).thenAnswer { it.arguments[0] }
    }

    private fun counted(period: String, on: String = "$period-01") =
        counting.forPeriod(entranceId, YearMonth.parse(period), LocalDate.parse(on)).associateBy { it.memberId }

    @Test
    fun `PM-FEE-005 a member whose sixth birthday falls mid-period starts being counted from the following period`() {
        // born in March 2020, so the sixth birthday falls in March 2026, on some day of it
        whenever(births.findByEntranceId(entranceId)).thenReturn(listOf(birth(child.id, "2020-03")))
        assertThat(constantOn("CHILD_AGE_NOT_COUNTED", "2026-03-01").value).isEqualTo("6")   // the age is the law's, not ours

        assertThat(counted("2026-02").getValue(child.id).counted).isFalse()
        assertThat(counted("2026-03").getValue(child.id).counted).isFalse()     // the birthday's period: not yet
        assertThat(counted("2026-04").getValue(child.id))
            .isEqualTo(MemberCounted(child.id, unitId, counted = true, basis = CountingBasis.BIRTH_MONTH))
        assertThat(ChildrenCounted.countedFrom(YearMonth.of(2020, 3), 6)).isEqualTo(YearMonth.of(2026, 4))
        // the age moves with the law row, never with a number of the registry's
        assertThat(ChildrenCounted.countedFrom(YearMonth.of(2020, 3), 7)).isEqualTo(YearMonth.of(2027, 4))
    }

    @Test
    fun `PM-FEE-005 a member with no month of birth keeps the hand-set flag, so no figure changes until one is entered`() {
        whenever(births.findByEntranceId(entranceId)).thenReturn(listOf(birth(child.id, "2020-03")))
        val april = counted("2026-04")
        assertThat(april.getValue(flagged.id)).isEqualTo(MemberCounted(flagged.id, unitId, counted = false, basis = CountingBasis.HAND_SET_FLAG))
        assertThat(april.getValue(grown.id)).isEqualTo(MemberCounted(grown.id, unitId, counted = true, basis = CountingBasis.HAND_SET_FLAG))
    }

    @Test
    fun `PM-FEE-005 a correction is in force in the place of the entry it replaces, and only residents on the legal date are read`() {
        val first = birth(child.id, "2019-03")
        whenever(births.findByEntranceId(entranceId)).thenReturn(listOf(first, birth(child.id, "2020-03", corrects = first.id)))
        assertThat(counted("2025-04").getValue(child.id).counted).isFalse()   // the corrected 2019 would have counted them
        whenever(household.findByEntranceId(entranceId)).thenReturn(listOf(child.copy(validTo = LocalDate.of(2026, 3, 1))))
        assertThat(counting.forPeriod(entranceId, YearMonth.of(2026, 4), LocalDate.of(2026, 4, 1))).isEmpty()
    }

    @Test
    fun `PM-FEE-005 PM-SEC-004 an entry keeps who entered it and a new one corrects the entry in force`() {
        val party = UUID.randomUUID()
        val first = birth(child.id, "2019-03")
        whenever(births.findByMemberId(child.id)).thenReturn(listOf(first))
        entries.record(entranceId, unitId, child.id, RecordBirthMonth("2020-03"), party)
        // January 2027 in Sofia is "this month" at 22:30 UTC on 31 December
        entries.record(entranceId, unitId, child.id, RecordBirthMonth("2027-01"), party)
        val stored = argumentCaptor<HouseholdMemberBirth>().also { verify(aggregates, org.mockito.kotlin.times(2)).insert(it.capture()) }.firstValue
        assertThat(listOf(stored.bornIn, stored.corrects, stored.enteredBy, stored.enteredAt))
            .containsExactly(LocalDate.of(2020, 3, 1), first.id, party, clock.instant())
    }

    @Test
    fun `PM-FEE-005 a month after this one, a day or no month, or a resident of another unit, is refused and nothing is stored`() {
        whenever(births.findByMemberId(child.id)).thenReturn(emptyList())
        assertThatThrownBy { entries.record(entranceId, unitId, child.id, RecordBirthMonth("2027-02"), null) }.hasMessageContaining("after this month")
        assertThatThrownBy { entries.record(entranceId, unitId, child.id, RecordBirthMonth("2020-03-15"), null) }.hasMessageContaining("YYYY-MM")
        assertThatThrownBy { entries.record(entranceId, unitId, child.id, RecordBirthMonth(" "), null) }.hasMessageContaining("YYYY-MM")
        assertThatThrownBy { entries.record(entranceId, UUID.randomUUID(), child.id, RecordBirthMonth("2020-03"), null) }
            .isInstanceOf(NoSuchElementException::class.java)
        verify(aggregates, never()).insert(any<HouseholdMemberBirth>())
    }
}
