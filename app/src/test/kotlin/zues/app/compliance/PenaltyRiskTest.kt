package zues.app.compliance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Policy
import zues.app.policy.Role
import zues.app.policy.RoleSource
import zues.law.Constant
import zues.law.FineRange
import zues.law.PenaltyProvision
import zues.law.fineRangeOn
import java.lang.reflect.Modifier
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** The penalty risk register derived from the sweep's tasks — no Spring, no database (PM-SYS-009). */
class PenaltyRiskTest {

    private val entrance = UUID.randomUUID()
    private val today = LocalDate.parse("2026-12-15")

    private fun task(rule: String, subject: String, due: String) =
        StatutoryTask(UUID.randomUUID(), entrance, rule, subject, LocalDate.parse(due), "basis", "h", "v", "e", Instant.EPOCH)

    private fun onDay(t: StatutoryTask, met: String? = null) =
        stateOn(t, met?.let { StatutoryTaskMet(t.id, LocalDate.parse(it), "shown", Instant.EPOCH) }, today)

    private fun row(register: PenaltyRiskRegister, rule: String) = register.obligations.single { it.ruleId == rule }

    /** A test-only table: a figure here is a fixture of the lookup's mechanics, never the law's (it is not in zues.law). */
    private fun fixture(min: String, max: String, from: String) = PenaltyProvision.entries.flatMap {
        listOf(Constant(it.minCode, min, from, "a test figure", false, rule = "PM-SYS-009"), Constant(it.maxCode, max, from, "a test figure", false, rule = "PM-SYS-009"))
    }

    @Test
    fun `PM-SYS-009 every obligation the sweep tracks has a row, and each row says the ranges must be verified`() {
        val tracked = ComplianceSweep::class.java.declaredFields
            .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .map { it.get(null) as String }.filter { it.startsWith("PM-") }
        val register = penaltyRisks(entrance, today, emptyList())
        assertThat(register.obligations.map { it.ruleId }).containsExactlyInAnyOrderElementsOf(tracked)
        assertThat(register.obligations).allSatisfy {
            assertThat(it.exposure).isEqualTo(Exposure.NOT_OVERDUE)
            assertThat(it.note).contains("трябва да бъдат проверени").isEqualTo(PENALTY_VERIFY_NOTE)
        }
    }

    @Test
    fun `PM-SYS-009 an overdue municipal filing spans the chair's paragraphs чл 56 ал 2 and 3 read from the law in force`() {
        val filing = onDay(task(ComplianceSweep.REG_FILING, "2026-10-01", "2026-11-01"))
        val r = row(penaltyRisks(entrance, today, listOf(filing)), ComplianceSweep.REG_FILING)
        val ranges = listOf(PenaltyProvision.ART_56_2, PenaltyProvision.ART_56_3).map { fineRangeOn(it, today.toString())!! }
        assertThat(r.overdue).isTrue()
        assertThat(r.overdueSubjects).containsExactly("2026-10-01")
        assertThat(r.provisions).containsExactly("чл. 56 ал. 2 ЗУЕС", "чл. 56 ал. 3 ЗУЕС")
        assertThat(r.source).contains("municipal register").contains("чл. 56 ал. 2 and ал. 3")
        assertThat(r.exposure).isEqualTo(Exposure.RANGE)
        assertThat(r.minMinor).isEqualTo(ranges.minOf { it.min.value.toLong() })
        assertThat(r.maxMinor).isEqualTo(ranges.maxOf { it.max.value.toLong() })
        assertThat(r.rangeSources).hasSize(4).allSatisfy { assertThat(it).contains("recommended answer").endsWith("unconfirmed") }
        val before = row(penaltyRisks(entrance, LocalDate.parse("2024-12-30"), listOf(filing)), ComplianceSweep.REG_FILING)
        assertThat(before.exposure).isEqualTo(Exposure.AWAITING_VALUE)                     // the paragraphs' wording is from 31.12.2024
        assertThat(before.minMinor).isNull()
    }

    @Test
    fun `PM-SYS-009 a lapsed registration spans чл 55 ал 4 with its repeat tier, and missing insurance is чл 56в`() {
        val tasks = listOf(
            onDay(task(ComplianceSweep.PMC_RENEWAL, "m/2026-12-01", "2026-12-01")),
            onDay(task(ComplianceSweep.PMC_INSURANCE, "m/GAP/2026-12-15", "2026-12-15")),      // open insurance: due the day found
        )
        val register = penaltyRisks(entrance, today, tasks)
        val renewal = row(register, ComplianceSweep.PMC_RENEWAL)
        assertThat(renewal.provisions).containsExactly("чл. 55 ал. 4 ЗУЕС", "чл. 55 ал. 4 ЗУЕС (повторно нарушение)")
        assertThat(renewal.exposure).isEqualTo(Exposure.RANGE)
        assertThat(renewal.minMinor).isEqualTo(fineRangeOn(PenaltyProvision.ART_55_4, today.toString())!!.min.value.toLong())
        assertThat(renewal.maxMinor).isEqualTo(fineRangeOn(PenaltyProvision.ART_55_4_REPEAT, today.toString())!!.max.value.toLong())
        val insurance = row(register, ComplianceSweep.PMC_INSURANCE)
        val v = fineRangeOn(PenaltyProvision.ART_56V, today.toString())!!
        assertThat(insurance.provisions).containsExactly("чл. 56в ЗУЕС")
        assertThat(insurance.exposure).isEqualTo(Exposure.RANGE)
        assertThat(listOf(insurance.minMinor, insurance.maxMinor)).containsExactly(v.min.value.toLong(), v.max.value.toLong())
    }

    @Test
    fun `PM-SYS-009 an obligation RULES section 6 names no sanction for is unmapped, not guessed`() {
        val register = penaltyRisks(entrance, today, listOf(onDay(task(ComplianceSweep.GA_YEARLY, "2025", "2025-12-31"))))
        val r = row(register, ComplianceSweep.GA_YEARLY)
        assertThat(r.overdue).isTrue()
        assertThat(r.exposure).isEqualTo(Exposure.UNMAPPED)
        assertThat(r.provisions).isEmpty()
    }

    @Test
    fun `PM-SYS-009 a met or upcoming task is not exposed`() {
        val met = onDay(task(ComplianceSweep.REG_CHANGE, "s1", "2026-11-01"), met = "2026-10-20")
        val upcoming = onDay(task(ComplianceSweep.PMC_RENEWAL, "m/2027-01-01", "2027-01-01"))
        val register = penaltyRisks(entrance, today, listOf(met, upcoming))
        assertThat(row(register, ComplianceSweep.REG_CHANGE).exposure).isEqualTo(Exposure.NOT_OVERDUE)
        assertThat(row(register, ComplianceSweep.PMC_RENEWAL).exposure).isEqualTo(Exposure.NOT_OVERDUE)
    }

    @Test
    fun `PM-SYS-009 once a range is configured it is read from the law in force on the day, spanning the obligation's provisions`() {
        val table = fixture("111", "999", "2026-12-01")
        val lookup: (PenaltyProvision, String) -> FineRange? = { p, d -> fineRangeOn(p, d, table) }
        val renewal = onDay(task(ComplianceSweep.PMC_RENEWAL, "m/2026-12-01", "2026-12-01"))
        val r = row(penaltyRisks(entrance, today, listOf(renewal), lookup), ComplianceSweep.PMC_RENEWAL)
        assertThat(r.exposure).isEqualTo(Exposure.RANGE)
        assertThat(r.minMinor).isEqualTo(111L)
        assertThat(r.maxMinor).isEqualTo(999L)
        assertThat(r.rangeSources).allSatisfy { assertThat(it).endsWith("unconfirmed") }
        val before = row(penaltyRisks(entrance, LocalDate.parse("2026-11-30"), listOf(renewal), lookup), ComplianceSweep.PMC_RENEWAL)
        assertThat(before.exposure).isEqualTo(Exposure.AWAITING_VALUE)                                   // not yet in force then
    }

    @Test
    fun `PM-SYS-009 the register is read on the legal today by the manager, the board and the controller, and refused to an owner`() {
        val roles = mutableMapOf<UUID, Role>()
        val policy = Policy(listOf(object : RoleSource {
            override fun held(who: Asking, entranceId: UUID, asAt: LocalDate) = roles[who.party]?.let { setOf(Held(it, entranceId)) }.orEmpty()
            override fun administers(who: Asking, asAt: LocalDate) = false
        }))
        val sweep = mock<ComplianceSweep>()
        val sofiaDay = LocalDate.parse("2026-12-16")                       // 22:30 UTC on 15 December is 16 December in Sofia
        whenever(sweep.of(entrance, sofiaDay)).thenReturn(emptyList())
        val reading = PenaltyRiskReading(sweep, policy, Clock.fixed(Instant.parse("2026-12-15T22:30:00Z"), ZoneOffset.UTC))
        listOf(Role.BM, Role.MB, Role.CTL).forEach { role ->
            val party = UUID.randomUUID().also { roles[it] = role }
            assertThat(reading.of(entrance, Asking(null, party)).on).isEqualTo(sofiaDay)
        }
        val owner = UUID.randomUUID().also { roles[it] = Role.OWN }
        assertThatThrownBy { reading.of(entrance, Asking(null, owner)) }.isInstanceOf(PenaltyRiskForbidden::class.java)
        assertThatThrownBy { reading.of(entrance, Asking(null, null)) }.isInstanceOf(PenaltyRiskForbidden::class.java)
        verify(sweep, times(3)).of(any(), any())
    }
}
