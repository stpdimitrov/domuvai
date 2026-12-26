package zues.app.compliance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import zues.app.assembly.HeldInYear
import zues.app.assembly.YearlyAssembly
import zues.app.identity_org.HouseRulesReading
import zues.app.identity_org.HouseRulesVersion
import zues.app.identity_org.MandateStanding
import zues.app.identity_org.Standing
import zues.app.identity_org.StandingKind
import zues.app.identity_org.StandingMandate
import zues.app.money.AdequacyYear
import zues.app.money.FundAccountService
import zues.app.money.FundAdequacies
import zues.app.money.FundAdequacy
import zues.app.money.MeasureRemaining
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Policy
import zues.app.policy.Role
import zues.app.policy.RoleSource
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import zues.law.CATALOGUE_VERSION
import zues.law.CatalogueSignOff
import zues.law.GazetteSource
import zues.law.SignOff

/** The legal health derived from each module's answer, stubbed — no Spring, no database (PM-SYS-008). */
class LegalHealthTest {

    private val entrance = UUID.randomUUID()
    private val today = LocalDate.parse("2026-12-07")

    private fun task(rule: String, subject: String, due: String) =
        StatutoryTask(UUID.randomUUID(), entrance, rule, subject, LocalDate.parse(due), "basis", "h", "v", "e", Instant.EPOCH)

    private fun onDay(t: StatutoryTask, met: LocalDate? = null) =
        stateOn(t, met?.let { StatutoryTaskMet(t.id, it, "shown", Instant.EPOCH) }, today)

    private fun held(n: Int) = HeldInYear(entrance, 2026, n, 1, "чл. 12 ЗУЕС", null, if (n > 0) LocalDate.parse("2026-05-10") else null)

    private fun rules() = HouseRulesVersion(UUID.randomUUID(), 2, "text", "h", "protocol 3", LocalDate.parse("2026-02-01"), LocalDate.parse("2026-03-01"), Instant.EPOCH)

    private fun mandate(role: Role, kind: StandingKind, validTo: String = "2027-05-01") =
        StandingMandate(UUID.randomUUID(), UUID.randomUUID(), role, LocalDate.parse("2024-05-01"), LocalDate.parse(validTo), Standing(kind))

    private fun adequacy(underfunded: Int? = null, measures: Boolean = true) = FundAdequacy(
        entrance, "2026-12", 500_00, 12,
        if (measures) listOf(MeasureRemaining("ROOF", "roof", 2028, 900_00, 0, 900_00)) else emptyList(),
        listOf(AdequacyYear(2028, 0, 0, 0, if (underfunded != null) -100_00 else 100_00, if (underfunded != null) 100_00 else 0, underfunded != null)),
        underfunded, if (underfunded != null) 100_00 else 0, emptyList(),
    )

    private fun healthy() = HealthInputs(
        LocalDate.parse("2026-12-07"),
        listOf(onDay(task(ComplianceSweep.GA_YEARLY, "2026", "2026-12-31"), met = LocalDate.parse("2026-05-11"))),
        held(1), rules(), listOf(mandate(Role.BM, StandingKind.IN_TERM), mandate(Role.CTL, StandingKind.IN_TERM)), adequacy(), valid(),
    )

    private fun valid(until: String? = "2036-03-01") = PassportOnDay(today, PassportState.VALID, until?.let(LocalDate::parse))
    private val none = PassportOnDay(today, PassportState.NONE, null)

    private fun stateOf(h: LegalHealth, check: HealthCheck) = h.checks.single { it.check == check }

    @Test
    fun `PM-SYS-008 one number a manager can act on - each of the six checks met, not met or unknown by the rule it reads`() {
        val good = legalHealth(entrance, today, healthy())
        assertThat(good.checks.map { it.check }).containsExactly(*HealthCheck.values())
        assertThat(good.checks.map { it.state }).containsExactly(
            CheckState.MET, CheckState.MET, CheckState.MET, CheckState.MET, CheckState.MET, CheckState.MET,
        )
        assertThat(good.checks.map { it.rule }).containsExactly("PM-SYS-011", "PM-GOV-016", "PM-GOV-004", "PM-MNT-005", "PM-FUND-011", "PM-GA-001")
        assertThat(good.score).isEqualTo("6 of 6 met")
        assertThat(good.met to good.unknown).isEqualTo(6 to 0)

        val bad = legalHealth(
            entrance, today,
            HealthInputs(
                LocalDate.parse("2026-12-07"),
                listOf(
                    onDay(task(ComplianceSweep.GOV_HANDOVER, UUID.randomUUID().toString(), "2026-11-01")),
                    onDay(task(ComplianceSweep.GA_YEARLY, "2025", "2025-12-31")),
                    onDay(task(ComplianceSweep.GA_YEARLY, "2026", "2026-12-31")),
                ),
                held(0), null, listOf(mandate(Role.BM, StandingKind.EXPIRED_ACTING, validTo = "2026-10-01")), adequacy(underfunded = 2028), none,
            ),
        )
        assertThat(bad.score).isEqualTo("0 of 6 met")
        assertThat(bad.checks.filter { it.state == CheckState.NOT_MET }.map { it.check }).containsExactly(
            HealthCheck.OVERDUE_FILINGS, HealthCheck.INTERNAL_RULES, HealthCheck.EXPIRED_MANDATES, HealthCheck.TECHNICAL_PASSPORT,
            HealthCheck.FUND_ADEQUACY, HealthCheck.GA_CADENCE,
        )
        // the overdue assembly is the cadence's, not counted again as a filing
        assertThat(stateOf(bad, HealthCheck.OVERDUE_FILINGS).reason).contains("просрочени законови задължения: 1", "PM-GOV-018 със срок 2026-11-01").doesNotContain("PM-GA-001")
        assertThat(stateOf(bad, HealthCheck.GA_CADENCE).reason).contains("2025")
        assertThat(stateOf(bad, HealthCheck.EXPIRED_MANDATES).reason).contains("изтекъл на 2026-10-01")
        assertThat(stateOf(bad, HealthCheck.FUND_ADEQUACY).reason).contains("фондът не стига от 2028")
    }

    @Test
    fun `PM-SYS-008 a check nothing on record can answer is unknown, never met`() {
        val nothing = legalHealth(entrance, today, HealthInputs(null, emptyList(), held(0), rules(), emptyList(), null, none))
        assertThat(nothing.checks.filter { it.state == CheckState.UNKNOWN }.map { it.check }).containsExactly(
            HealthCheck.OVERDUE_FILINGS, HealthCheck.EXPIRED_MANDATES, HealthCheck.GA_CADENCE,
        )
        // no passport on record is a missing passport — the signal the rule names — not an unknown
        assertThat(stateOf(nothing, HealthCheck.TECHNICAL_PASSPORT).state).isEqualTo(CheckState.NOT_MET)
        assertThat(nothing.score).isEqualTo("1 of 6 met")
        // swept before this entrance was registered: no task of its own yet, so nothing is known of its filings
        val unswept = legalHealth(entrance, today, HealthInputs(today, emptyList(), held(0), rules(), emptyList(), null, none))
        assertThat(stateOf(unswept, HealthCheck.OVERDUE_FILINGS).state).isEqualTo(CheckState.UNKNOWN)
        assertThat(fundAdequacy(adequacy(measures = false)).state).isEqualTo(CheckState.UNKNOWN)
        // a controller alone is no manager or board to read
        assertThat(expiredMandates(listOf(mandate(Role.CTL, StandingKind.IN_TERM))).state).isEqualTo(CheckState.UNKNOWN)
        // the year's assembly not yet held, its task open within the year: the cadence holds
        val open = gaCadence(today, listOf(onDay(task(ComplianceSweep.GA_YEARLY, "2026", "2026-12-31"))), held(0))
        assertThat(open.state to open.reason).isEqualTo(CheckState.MET to "проведени 0 от 1 през 2026 досега; срок до 2026-12-31")
    }

    @Test
    fun `PM-FUND-001 an entrance without a fund raises a compliance flag`() {
        val none = legalHealth(entrance, today, healthy().copy(adequacy = null))
        val flag = stateOf(none, HealthCheck.FUND_ADEQUACY)
        assertThat(flag.state).isEqualTo(CheckState.NOT_MET)                         // a breach, never an unknown
        assertThat(flag.rule).isEqualTo("PM-FUND-001")
        assertThat(flag.reason).contains("Ремонт и обновяване")
        assertThat(none.met to none.unknown).isEqualTo(5 to 0)
        assertThat(stateOf(legalHealth(entrance, today, healthy()), HealthCheck.FUND_ADEQUACY).rule).isEqualTo("PM-FUND-011")
    }

    @Test
    fun `PM-SYS-008 the health is read on the legal today by the manager, the board and the controller, and refused to an owner`() {
        val roles = mutableMapOf<UUID, Role>()
        val policy = Policy(listOf(object : RoleSource {
            override fun held(who: Asking, entranceId: UUID, asAt: LocalDate) = roles[who.party]?.let { setOf(Held(it, entranceId)) }.orEmpty()
            override fun administers(who: Asking, asAt: LocalDate) = false
        }))
        val sweep = mock<ComplianceSweep>()
        val runs = mock<SweepRunRepository>()
        val yearly = mock<YearlyAssembly>()
        val houseRules = mock<HouseRulesReading>()
        val mandates = mock<MandateStanding>()
        val adequacies = mock<FundAdequacies>()
        val passports = mock<PassportStandingSource>()
        val sofiaDay = LocalDate.parse("2026-12-08")                       // 22:30 UTC on 7 December is 8 December in Sofia
        whenever(sweep.of(entrance, sofiaDay)).thenReturn(emptyList())
        whenever(yearly.heldIn(entrance, 2026)).thenReturn(held(1))
        whenever(houseRules.inForceOn(entrance, sofiaDay)).thenReturn(rules())
        whenever(mandates.of(entrance, sofiaDay)).thenReturn(listOf(mandate(Role.MB, StandingKind.IN_TERM)))
        whenever(passports.standingOn(entrance, sofiaDay)).thenReturn(PassportOnDay(sofiaDay, PassportState.VALID, null))
        val fundAccounts = mock<FundAccountService>()
        whenever(fundAccounts.list(entrance)).thenReturn(emptyList())              // no fund account on record
        val reading = LegalHealthReading(sweep, runs, yearly, houseRules, mandates, adequacies, fundAccounts, passports, policy,
            Clock.fixed(Instant.parse("2026-12-07T22:30:00Z"), ZoneOffset.UTC))

        listOf(Role.BM, Role.MB, Role.CTL).forEach { role ->
            val party = UUID.randomUUID().also { roles[it] = role }
            val health = reading.of(entrance, Asking(null, party))
            assertThat(health.on).isEqualTo(sofiaDay)
            assertThat(health.score).isEqualTo("4 of 6 met")
            assertThat(stateOf(health, HealthCheck.TECHNICAL_PASSPORT).state).isEqualTo(CheckState.MET)   // read on the Sofia day, stubbed only for it
            assertThat(stateOf(health, HealthCheck.FUND_ADEQUACY).reason).isEqualTo("входът няма вписана сметка на фонда „Ремонт и обновяване“")
        }
        val owner = UUID.randomUUID().also { roles[it] = Role.OWN }
        assertThatThrownBy { reading.of(entrance, Asking(null, owner)) }.isInstanceOf(LegalHealthForbidden::class.java)
        assertThatThrownBy { reading.of(entrance, Asking(null, null)) }.isInstanceOf(LegalHealthForbidden::class.java)
        verify(adequacies, never()).project(any())                                    // no fund: nothing to project
        verify(sweep, never()).run()
    }

    @Test
    fun `PM-SYS-008 each check states its reason in Bulgarian, in every state`() {
        val on = LocalDate.parse("2026-12-07")
        val reasons = { h: LegalHealth -> h.checks.associate { it.check to (it.state to it.reason) } }
        assertThat(reasons(legalHealth(entrance, today, healthy()))).containsExactlyInAnyOrderEntriesOf(mapOf(
            HealthCheck.OVERDUE_FILINGS to (CheckState.MET to "няма просрочено законово задължение към проверката от $on"),
            HealthCheck.INTERNAL_RULES to (CheckState.MET to "в сила е версия 2 от 2026-03-01"),
            HealthCheck.EXPIRED_MANDATES to (CheckState.MET to "всеки действащ мандат на управител и член на управителния съвет е в срок"),
            HealthCheck.TECHNICAL_PASSPORT to (CheckState.MET to "техническият паспорт е валиден до 2036-03-01"),
            HealthCheck.FUND_ADEQUACY to (CheckState.MET to "фондът покрива всяка планирана мярка от ${adequacy().from}"),
            HealthCheck.GA_CADENCE to (CheckState.MET to "проведени 1 от 1 през 2026, първото на ${held(1).firstHeldOn}"),
        ))
        val expired = mandate(Role.MB, StandingKind.EXPIRED_ACTING, validTo = "2026-10-01")
        assertThat(overdueFilings(on, listOf(onDay(task(ComplianceSweep.GOV_HANDOVER, "x", "2026-11-01")))).reason)
            .isEqualTo("просрочени законови задължения: 1 — PM-GOV-018 със срок 2026-11-01")
        assertThat(overdueFilings(null, emptyList()).reason).isEqualTo("проверката за съответствие още не е достигнала този вход")
        assertThat(internalRules(null, on).reason).isEqualTo("няма правилник за вътрешния ред в сила към 2026-12-07")
        assertThat(expiredMandates(listOf(expired)).reason)
            .isEqualTo("действа след изтичане на мандата: член на управителния съвет — мандат ${expired.mandateId}, изтекъл на 2026-10-01")
        assertThat(expiredMandates(emptyList()).reason).isEqualTo("няма вписан действащ мандат на управител или член на управителния съвет")
        assertThat(fundAdequacy(null).reason).isEqualTo("входът няма вписана сметка на фонда „Ремонт и обновяване“")
        assertThat(fundAdequacy(adequacy(measures = false)).reason).isEqualTo("няма планирана мярка от паспорта, спрямо която да се прогнозира фондът")
        val short = adequacy(underfunded = 2028)
        assertThat(fundAdequacy(short).reason).isEqualTo("фондът не стига от 2028; най-голям недостиг ${short.largestGapMinor} евроцента")
        assertThat(gaCadence(on, listOf(onDay(task(ComplianceSweep.GA_YEARLY, "2025", "2025-12-31"))), held(0)).reason)
            .isEqualTo("не е проведено общо събрание през 2025")
        assertThat(gaCadence(null, emptyList(), held(0)).reason).isEqualTo("проверката за съответствие още не е изпълнявана")
        assertThat(gaCadence(on, emptyList(), held(0)).reason).isEqualTo("проверката още няма задача за 2026")
    }

    @Test
    fun `PM-PMC-003 an open insurance task shows the firm non-compliant from the day it was found, naming the breach, until met`() {
        val mandateId = UUID.randomUUID()
        val gap = task(ComplianceSweep.PMC_INSURANCE, "$mandateId/GAP/2026-12-07", "2026-12-07")       // due the sweep day: upcoming today
        val withGap = healthy().let { it.copy(tasks = it.tasks + onDay(gap)) }
        val check = stateOf(legalHealth(entrance, today, withGap), HealthCheck.OVERDUE_FILINGS)
        assertThat(check.state).isEqualTo(CheckState.NOT_MET)
        assertThat(check.reason).contains("PM-PMC-003", "мандат $mandateId", "период без покритие", "(GAP)", "от 2026-12-07")
        val late = task(ComplianceSweep.PMC_INSURANCE, "$mandateId/LATE_SUBMISSION/2026-12-01", "2026-12-01")
        assertThat(stateOf(legalHealth(entrance, today, healthy().let { it.copy(tasks = it.tasks + onDay(late)) }), HealthCheck.OVERDUE_FILINGS).reason)
            .contains("не е представена в срок", "(LATE_SUBMISSION)")
        val cured = healthy().let { it.copy(tasks = it.tasks + onDay(gap, met = LocalDate.parse("2026-12-07"))) }
        assertThat(stateOf(legalHealth(entrance, today, cured), HealthCheck.OVERDUE_FILINGS).state).isEqualTo(CheckState.MET)
    }

    @Test
    fun `PM-MNT-005 PM-SYS-008 the passport check is met while valid, not met with none, and not met once expired, naming its validity, on the legal date`() {
        val valid = technicalPassport(valid("2026-12-07"))
        assertThat(valid.state to valid.reason).isEqualTo(CheckState.MET to "техническият паспорт е валиден до 2026-12-07")
        val noTerm = technicalPassport(valid(null))
        assertThat(noTerm.state to noTerm.reason).isEqualTo(CheckState.MET to "има технически паспорт; в него не е посочен срок на валидност")
        val missing = technicalPassport(none)
        assertThat(missing.state to missing.reason).isEqualTo(CheckState.NOT_MET to "няма технически паспорт към 2026-12-07")
        val expired = technicalPassport(PassportOnDay(today, PassportState.EXPIRED, LocalDate.parse("2026-12-06")))
        assertThat(expired.state to expired.reason).isEqualTo(CheckState.NOT_MET to "техническият паспорт е изтекъл — валиден беше до 2026-12-06")
        assertThat(listOf(valid, missing, expired).map { it.rule }.distinct()).containsExactly("PM-MNT-005")
        // an expired passport no longer scores as a valid one
        val lapsed = healthy().copy(passport = PassportOnDay(today, PassportState.EXPIRED, LocalDate.parse("2026-12-06")))
        assertThat(legalHealth(entrance, today, lapsed).score).isEqualTo("5 of 6 met")
        // a valid passport's overdue measure is the overdue filings' to name, not counted again here
        val measure = onDay(task(ScheduledTasks.MNT_PASSPORT_MEASURE, "p/1", "2026-11-01"))
        val withOverdue = legalHealth(entrance, today, healthy().let { it.copy(tasks = it.tasks + measure) })
        assertThat(stateOf(withOverdue, HealthCheck.OVERDUE_FILINGS).state).isEqualTo(CheckState.NOT_MET)
        assertThat(stateOf(withOverdue, HealthCheck.TECHNICAL_PASSPORT).state).isEqualTo(CheckState.MET)
        assertThat(withOverdue.score).isEqualTo("5 of 6 met")
    }

    @Test
    fun `PM-LAW-006 the health read says the published catalogue version has no legal sign-off, naming no approver`() {
        val shown = legalHealth(entrance, today, healthy()).catalogue
        assertThat(shown.version).isEqualTo(CATALOGUE_VERSION)
        assertThat(shown.signOff).isEqualTo(SignOff.RELEASED_WITHOUT_SIGN_OFF)
        assertThat(shown.approvedBy).isNull()
        assertThat(shown.approvedOn).isNull()
    }

    @Test
    fun `PM-LAW-006 an approved version is read with its approver, approval day and ДВ references`() {
        val source = GazetteSource("ЗУЕС", "ДВ бр. 82/2023", "чл. 17")
        val shown = catalogueStanding(CatalogueSignOff("2.0", SignOff.APPROVED, "A. Counsel", "2027-01-31", "a test record", listOf(source)))
        assertThat(shown).isEqualTo(CatalogueStanding("2.0", SignOff.APPROVED, "A. Counsel", LocalDate.of(2027, 1, 31), listOf(source)))
    }
}
