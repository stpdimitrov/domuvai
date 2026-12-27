package zues.app.compliance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import zues.app.identity_org.Deployment
import zues.app.identity_org.MandateStanding
import zues.app.identity_org.NotInThisDeployment
import zues.app.identity_org.Standing
import zues.app.identity_org.StandingKind
import zues.app.identity_org.StandingMandate
import zues.app.money.AgeingBucket
import zues.app.money.ArrearsService
import zues.app.money.EntranceArrears
import zues.app.money.FundFloors
import zues.app.money.TariffVersions
import zues.app.money.UnitArrears
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Policy
import zues.app.policy.Role
import zues.app.policy.RoleSource
import zues.app.registry.Entrance
import zues.app.registry.RegistryService
import zues.app.registry.Units
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import java.util.UUID

class RiskBoardTest {

    private val today = LocalDate.parse("2026-12-10")
    private val clock = Clock.fixed(Instant.parse("2026-12-10T08:00:00Z"), ZoneOffset.UTC)

    private fun row(overdue: Int = 0, expiring: Int = 0, fund: FloorState = FloorState.MET, arrears: Long = 0, id: UUID = UUID.randomUUID()) = RiskRow(
        0, id, "вход",
        OverdueFilings(overdue, if (overdue > 0) today.minusDays(5) else null, emptyList(), emptyList()),
        ExpiringMandates(YearMonth.from(today), expiring, emptyList()),
        FundFloorStanding(fund, null, null, null),
        EntranceDueDebt(arrears),
    )

    private fun task(dueOn: LocalDate, state: TaskState, rule: String = "PM-MNT-005", law: String = "1.9") = TaskOnDay(
        StatutoryTask(UUID.randomUUID(), UUID.randomUUID(), rule, "s", dueOn, "{}", "h", law, "0.38.0", Instant.EPOCH), state, null,
    )

    private fun mandate(validTo: LocalDate, role: Role = Role.BM, kind: StandingKind = StandingKind.IN_TERM) =
        StandingMandate(UUID.randomUUID(), UUID.randomUUID(), role, validTo.minusYears(3), validTo, Standing(kind))

    @Test
    fun `PM-PMC-011 the risk board ranks the entrance with overdue filings first`() {
        val quiet = row(expiring = 3, fund = FloorState.BELOW, arrears = 9_999_999)
        val late = row(overdue = 1)
        val board = ranked(listOf(quiet, late))
        assertThat(board.map { it.entranceId }).containsExactly(late.entranceId, quiet.entranceId)
        assertThat(board.map { it.rank }).containsExactly(1, 2)
    }

    @Test
    fun `PM-PMC-011 ties fall through to the next fact in order - mandates, then fund BELOW, NOT_CHECKED, MET, then arrears`() {
        val byMandates = row(overdue = 2, expiring = 1)
        val below = row(overdue = 2, fund = FloorState.BELOW)
        val unchecked = row(overdue = 2, fund = FloorState.NOT_CHECKED, arrears = 50_000)
        val metOwing = row(overdue = 2, arrears = 100)
        val met = row(overdue = 2)
        val board = ranked(listOf(met, metOwing, unchecked, below, byMandates))
        assertThat(board.map { it.entranceId }).containsExactly(byMandates.entranceId, below.entranceId, unchecked.entranceId, metOwing.entranceId, met.entranceId)
    }

    @Test
    fun `PM-PMC-011 a mandate ending next month is not counted, one ending this month is - validTo is the first day outside it`() {
        val lastDayDec31 = mandate(LocalDate.parse("2027-01-01"))                       // its last day is 2026-12-31
        val lastDayDec15 = mandate(LocalDate.parse("2026-12-16"), Role.MB)
        val expiring = expiringMandates(listOf(
            lastDayDec31, lastDayDec15,
            mandate(LocalDate.parse("2027-01-02")),                                    // last day 2027-01-01: next month
            mandate(LocalDate.parse("2026-12-01"), Role.CTL),                          // last day 2026-11-30: last month
        ), today)
        assertThat(expiring.month).isEqualTo(YearMonth.parse("2026-12"))
        assertThat(expiring.count).isEqualTo(2)
        assertThat(expiring.mandates.map { it.mandateId }).containsExactly(lastDayDec15.mandateId, lastDayDec31.mandateId)
        assertThat(expiring.mandates.map { it.lastDay }).containsExactly(LocalDate.parse("2026-12-15"), LocalDate.parse("2026-12-31"))
    }

    @Test
    fun `PM-PMC-011 a mandate held past its term counts as expiring, whenever it ended`() {
        val acting = mandate(LocalDate.parse("2026-03-01"), kind = StandingKind.EXPIRED_ACTING)
        val expiring = expiringMandates(listOf(acting, mandate(LocalDate.parse("2027-06-01"))), today)
        assertThat(expiring.mandates.map { it.mandateId to it.standing }).containsExactly(acting.mandateId to StandingKind.EXPIRED_ACTING)
    }

    @Test
    fun `PM-PMC-011 an unknown fact ranks ahead of every known one at its level, never as safe`() {
        val known = row(overdue = 5)
        val unknown = row().copy(overdueFilings = null, unknown = listOf(UnknownFact(RiskFact.OVERDUE_FILINGS, "x")))
        assertThat(ranked(listOf(known, unknown)).map { it.entranceId }).containsExactly(unknown.entranceId, known.entranceId)
    }

    @Test
    fun `PM-PMC-011 overdue filings count the breached tasks and name the oldest due day and the versions that raised them`() {
        val filings = breachedFilings(listOf(
            task(LocalDate.parse("2026-11-01"), TaskState.OVERDUE),
            task(LocalDate.parse("2026-09-15"), TaskState.OVERDUE, law = "1.8"),
            task(LocalDate.parse("2026-08-01"), TaskState.MET),
            task(LocalDate.parse("2027-01-01"), TaskState.UPCOMING),
        ))
        assertThat(filings.count).isEqualTo(2)
        assertThat(filings.oldestDueOn).isEqualTo(LocalDate.parse("2026-09-15"))
        assertThat(filings.lawVersions).containsExactly("1.8", "1.9")
    }

    // --- the service, over mocks of each module's published read ---

    private val a = UUID.randomUUID()
    private val b = UUID.randomUUID()
    private val staff = Asking(null, UUID.randomUUID())
    private val sweep = mock<ComplianceSweep>()
    private val registry = mock<RegistryService>()
    private val mandates = mock<MandateStanding>()
    private val tariffs = mock<TariffVersions>()
    private val arrears = mock<ArrearsService>()

    private fun reading(deployment: Deployment, held: Map<UUID, Role>): RiskBoardReading {
        whenever(registry.listEntrances()).thenReturn(listOf(Entrance(a, UUID.randomUUID(), "А", "GA"), Entrance(b, UUID.randomUUID(), "Б", "GA")))
        whenever(sweep.of(any(), any())).thenReturn(emptyList())
        whenever(mandates.of(any(), any())).thenReturn(emptyList())
        whenever(tariffs.list(any(), anyOrNull())).thenReturn(emptyList())
        whenever(arrears.forEntrance(any(), any())).thenAnswer { inv ->
            val id = inv.getArgument<UUID>(0)
            val buckets = listOf(AgeingBucket("CURRENT", 700), AgeingBucket("31-60", 1_200))
            EntranceArrears(id, today.toString(), 1_900, listOf(UnitArrears(UUID.randomUUID(), today.toString(), 1_900, buckets)))
        }
        val delegated = setOf(zues.app.policy.Action.READ_RISK_BOARD.name)
        val roles = RoleSource { who, entrance, _ -> if (who == staff) setOfNotNull(held[entrance]?.let { Held(it, entrance, powers = delegated) }) else emptySet() }
        return RiskBoardReading(sweep, registry, mandates, tariffs, mock<FundFloors>(), mock<Units>(), arrears, deployment, Policy(listOf(roles)), clock)
    }

    @Test
    fun `PM-PMC-007 a staff member sees only the entrances they are assigned to and delegated the board in, each read alone`() {
        val board = reading(Deployment.PROFESSIONAL, mapOf(a to Role.PMC_STAFF)).of(staff)
        assertThat(board.on).isEqualTo(today)
        assertThat(board.rows.map { it.entranceId }).containsExactly(a)
        val only = board.rows.single()
        assertThat(only.arrears!!.dueMinor).describedAs("fallen due only, never the CURRENT band").isEqualTo(1_200)
        assertThat(only.fundFloor!!.state).isEqualTo(FloorState.NOT_CHECKED)
        verify(arrears, never()).forEntrance(org.mockito.kotlin.eq(b), any())
        verify(sweep, never()).of(org.mockito.kotlin.eq(b), any())
    }

    @Test
    fun `PM-PMC-011 a fact that cannot be read is UNKNOWN on its row and the board still answers`() {
        val reading = reading(Deployment.PROFESSIONAL, mapOf(a to Role.PMC_STAFF, b to Role.PMC_STAFF))
        whenever(arrears.forEntrance(org.mockito.kotlin.eq(b), any())).thenThrow(IllegalStateException("no payment term in force"))
        val rows = reading.of(staff).rows.associateBy { it.entranceId }
        assertThat(rows.getValue(b).arrears).isNull()
        assertThat(rows.getValue(b).unknown).containsExactly(UnknownFact(RiskFact.ARREARS, "no payment term in force"))
        assertThat(rows.getValue(b).overdueFilings).isNotNull()
        assertThat(rows.getValue(a).unknown).isEmpty()
        assertThat(rows.getValue(a).arrears!!.dueMinor).isEqualTo(1_200)
        assertThat(rows.getValue(b).rank).describedAs("unknown arrears rank ahead of known").isLessThan(rows.getValue(a).rank)
    }

    @Test
    fun `PM-PMC-011 a staff member not delegated the board is refused`() {
        val roles = RoleSource { who, entrance, _ -> if (who == staff) setOf(Held(Role.PMC_STAFF, entrance)) else emptySet() }
        reading(Deployment.PROFESSIONAL, emptyMap())
        val undelegated = RiskBoardReading(sweep, registry, mandates, tariffs, mock<FundFloors>(), mock<Units>(), arrears, Deployment.PROFESSIONAL, Policy(listOf(roles)), clock)
        assertThatThrownBy { undelegated.of(staff) }.isInstanceOf(RiskBoardForbidden::class.java)
    }

    @Test
    fun `PM-PMC-011 a non-firm role is refused - the manager of an entrance reads no risk board`() {
        assertThatThrownBy { reading(Deployment.PROFESSIONAL, mapOf(a to Role.BM, b to Role.OWN)).of(staff) }
            .isInstanceOf(RiskBoardForbidden::class.java).extracting("ruleId").isEqualTo("PM-PMC-011")
        verify(arrears, never()).forEntrance(any(), any())
    }

    @Test
    fun `PM-PMC-014 a self-managed deployment has no risk board`() {
        assertThatThrownBy { reading(Deployment.SELF_MANAGED, mapOf(a to Role.PMC_STAFF)).of(staff) }.isInstanceOf(NotInThisDeployment::class.java)
        verify(registry, never()).listEntrances()
    }
}
