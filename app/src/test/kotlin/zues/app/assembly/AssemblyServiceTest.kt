package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.law.Comparison
import zues.law.Denominator
import zues.law.MajorityNotInForce
import zues.law.MajorityRule
import zues.law.absenteeVotingOn
import zues.law.majorityRuleOn
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * Convening and the agenda with the repositories mocked — no Spring, no database. The tables and
 * their constraints are proved by AssemblyPersistenceIT.
 */
class AssemblyServiceTest {

    private val aggregates: JdbcAggregateTemplate = mock { on { insert(any<Any>()) } doAnswer { it.arguments[0] } }
    private val assemblies: AssemblyRepository = mock()
    private val agenda: AgendaItemRepository = mock()
    private val clock = Clock.fixed(Instant.parse("2026-10-09T09:00:00Z"), ZoneOffset.UTC)
    private var form = "GA"
    private val forms = ManagementForms { form }
    private fun service(majorities: Majorities = LawMajorities()) = AssemblyService(aggregates, assemblies, agenda, majorities, clock, forms, RowsOnAggregates(aggregates))

    private val entranceId = UUID.randomUUID()
    private val convenor = UUID.randomUUID()
    private val by = Actor(convenor, "https://id.example.test/realms/domuvai", "login-convenor")

    private fun convening(convenedAs: String = "BM", urgent: Boolean = false, reason: String? = null) =
        Convene(convenor, convenedAs, Instant.parse("2026-11-20T17:00:00Z"), "фоайето на вх. А", "IN_PERSON", urgent, reason)

    private fun draft(): Assembly = service().convene(entranceId, convening(), by).also {
        whenever(assemblies.lock(it.id, entranceId)).thenReturn(it)
    }

    @Test
    fun `PM-GA-002 the management board, the manager and the control board may convene, and the capacity is stored`() {
        for (office in listOf("MB", "BM", "CTL")) {
            val assembly = service().convene(entranceId, convening(convenedAs = office), by)
            assertThat(assembly.convenedAs).isEqualTo(office)
            assertThat(assembly.convenedBy).isEqualTo(convenor)
            assertThat(assembly.status).isEqualTo("DRAFT")
        }
    }

    @Test
    fun `PM-GA-002 no other capacity may convene - a cashier, a management company, an owner alone`() {
        for (other in listOf("CSH", "PMC", "OWN", "")) {
            assertThatThrownBy { service().convene(entranceId, convening(convenedAs = other), by) }
                .isInstanceOf(IllegalArgumentException::class.java)
        }
        verify(aggregates, never()).insert(any<Any>())
    }

    @Test
    fun `PM-GA-005 an urgent assembly stores its justification`() {
        val assembly = service().convene(entranceId, convening(urgent = true, reason = "  спукана тръба в мазето  "), by)
        assertThat(assembly.urgent).isTrue()
        assertThat(assembly.urgencyReason).isEqualTo("спукана тръба в мазето")
    }

    @Test
    fun `PM-GA-005 the urgent flag without a justification is refused, and so is a justification without the flag`() {
        for (reason in listOf(null, "", "   ")) {
            assertThatThrownBy { service().convene(entranceId, convening(urgent = true, reason = reason), by) }
                .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-GA-005")
        }
        assertThatThrownBy { service().convene(entranceId, convening(urgent = false, reason = "бързаме"), by) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-GA-005")
        verify(aggregates, never()).insert(any<Any>())
    }

    @Test
    fun `PM-GA-017 only an item under art 17 para 2 points 3–6 is tagged for absentee ballots - the general item, credit, letting and an election are refused`() {
        val assembly = draft()
        whenever(agenda.findByAssemblyIdOrderByOrdinal(assembly.id)).thenReturn(emptyList())
        for (type in listOf("USEFUL_EXPENSE", "MAJOR_REPAIR", "MAJOR_RENEWAL", "ENERGY_EFFICIENCY")) {
            assertThat(absenteeVotingOn(type, "2026-11-20")!!.verified).isFalse()                            // TODO(legal): PM-GA-017
            assertThat(service().addAgendaItem(entranceId, assembly.id, "Ремонт", type, absenteeEligible = true).item.absenteeEligible).isTrue()
        }
        for (type in listOf("DEBT_RELIEF", "ADVERTISING", "DISTRICT_HEATING_OR_GAS", "UTILITY_OR_EV_CHARGING")) {   // т. 4 and т. 6
            assertThat(service().addAgendaItem(entranceId, assembly.id, "Решение", type, absenteeEligible = true).item.absenteeEligible).isTrue()
        }
        for (type in listOf("GENERAL", "CREDIT", "EXTENSION", "PM_DELEGATION", "COMMON_PART_LETTING", "COMMON_PART_USE_RIGHT", "BOARD_ELECTION", "RUNNING_COST_SPLIT")) {
            assertThatThrownBy { service().addAgendaItem(entranceId, assembly.id, "Решение", type, absenteeEligible = true) }
                .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("т. 3–6").hasMessageContaining(type)
            assertThat(service().addAgendaItem(entranceId, assembly.id, "Решение", type).item.absenteeEligible).isFalse()   // untagged, it stands
        }
    }

    @Test
    fun `PM-GA-017 before 31 December 2023 no item accepts absentee ballots`() {
        assertThat(absenteeVotingOn("MAJOR_REPAIR", "2023-12-30")).isNull()
        assertThat(absenteeVotingOn("MAJOR_REPAIR", "2023-12-31")!!.point).isEqualTo("т. 5")
        assertThat(absenteeVotingOn("USEFUL_EXPENSE", "2023-12-31")!!.point).isEqualTo("т. 3")
        assertThat(absenteeVotingOn("GENERAL", "2026-11-20")).isNull()
    }

    @Test
    fun `PM-VOTE-004 an item typed COMMON_PART_USE_RIGHT is bound to the configured threshold with its source citation`() {
        // The number is the test's own: the catalogue has none yet. What is proved is that the configured one is used.
        val configured = MajorityRule(
            "COMMON_PART_USE_RIGHT", "88.5", Comparison.AT_LEAST, Denominator.TOTAL, "2026-01-01", "чл. 17 ЗУЕС", false, "PM-VOTE-004",
        )
        val assembly = draft()
        val (item, majority) = service { type, on -> majorityRuleOn(type, on, listOf(configured)) }
            .addAgendaItem(entranceId, assembly.id, "Отдаване на покрива под наем", "COMMON_PART_USE_RIGHT")

        assertThat(majority).isEqualTo(configured)
        assertThat(majority.source).isEqualTo("чл. 17 ЗУЕС")
        assertThat(majority.rule).isEqualTo("PM-VOTE-004")
        assertThat(item.itemType).isEqualTo("COMMON_PART_USE_RIGHT")
        assertThat(item.majorityRuleId).isEqualTo("COMMON_PART_USE_RIGHT@2026-01-01")
        assertThat(item.ordinal).isEqualTo(1)
    }

    @Test
    fun `PM-VOTE-004 a threshold not yet in force on the meeting's day is not used`() {
        val later = MajorityRule(
            "COMMON_PART_USE_RIGHT", "88.5", Comparison.AT_LEAST, Denominator.TOTAL, "2026-11-21", "чл. 17 ЗУЕС", false, "PM-VOTE-004",
        )
        val assembly = draft()                                   // meets 20 November 2026 in Sofia
        assertThatThrownBy {
            service { type, on -> majorityRuleOn(type, on, listOf(later)) }
                .addAgendaItem(entranceId, assembly.id, "Отдаване на покрива под наем", "COMMON_PART_USE_RIGHT")
        }.isInstanceOf(MajorityPending::class.java).hasMessageContaining("not yet in force on 2026-11-20").hasMessageNotContaining("TODO(legal)")
    }

    @Test
    fun `PM-SYS-004 the meeting's day is its Sofia day - a threshold in force from that day binds an assembly late on the UTC day before`() {
        val fromThe21st = MajorityRule(
            "COMMON_PART_USE_RIGHT", "88.5", Comparison.AT_LEAST, Denominator.TOTAL, "2026-11-21", "чл. 17 ЗУЕС", false, "PM-VOTE-004",
        )
        val lateEvening = Convene(convenor, "BM", Instant.parse("2026-11-20T22:30:00Z"), "фоайето", "IN_PERSON")   // 00:30 on the 21st in Sofia
        val assembly = service().convene(entranceId, lateEvening, by).also { whenever(assemblies.lock(it.id, entranceId)).thenReturn(it) }
        val (item, _) = service { type, on -> majorityRuleOn(type, on, listOf(fromThe21st)) }
            .addAgendaItem(entranceId, assembly.id, "Отдаване на покрива под наем", "COMMON_PART_USE_RIGHT")
        assertThat(item.majorityRuleId).isEqualTo("COMMON_PART_USE_RIGHT@2026-11-21")
    }

    @Test
    fun `an assembly past its notice - any status but DRAFT and NOTICED - takes no agenda item`() {
        val assembly = draft()
        whenever(assemblies.lock(assembly.id, entranceId)).thenReturn(assembly.copy(status = "OPEN"))
        assertThatThrownBy { service().addAgendaItem(entranceId, assembly.id, "Разни", "GENERAL") }.isInstanceOf(IllegalStateException::class.java)
    }

    @Test
    fun `PM-VOTE-004 the law's own row binds a right of use to all of the ideal parts, and a lease is the letting type`() {
        val assembly = draft()                                   // meets on 2026-11-20 (Sofia)
        val (item, majority) = service().addAgendaItem(entranceId, assembly.id, "Право на ползване върху покрива", "COMMON_PART_USE_RIGHT")
        assertThat(item.majorityRuleId).isEqualTo("COMMON_PART_USE_RIGHT@2026-09-03")
        assertThat(listOf(majority.thresholdPct, majority.denominator, majority.verified)).containsExactly("100", Denominator.TOTAL, false)   // TODO(legal): PM-VOTE-004
        assertThat(majority.source).startsWith("чл. 17 ал. 2 т. 1 ЗУЕС")
        val (lease, let) = service().addAgendaItem(entranceId, assembly.id, "Покривът под наем", "COMMON_PART_LETTING")
        assertThat(lease.majorityRuleId).isEqualTo("COMMON_PART_LETTING@2009-05-01")
        assertThat(let.denominator).isEqualTo(Denominator.REPRESENTED)
    }

    @Test
    fun `PM-VOTE-006 an expulsion names the person it concerns, and no other item names one`() {
        val assembly = draft()
        val respondent = UUID.randomUUID()
        val (item, majority) = service().addAgendaItem(entranceId, assembly.id, "Изключване на собственика на ап. 4", "EXPULSION", respondentPartyId = respondent)
        assertThat(item.respondentPartyId).isEqualTo(respondent)
        assertThat(item.majorityRuleId).isEqualTo("EXPULSION@2026-09-03")
        assertThat(majority.excludesRespondent).isTrue()
        assertThatThrownBy { service().addAgendaItem(entranceId, assembly.id, "Изключване", "EXPULSION") }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-VOTE-006")
        assertThatThrownBy { service().addAgendaItem(entranceId, assembly.id, "Ремонт", "GENERAL", respondentPartyId = respondent) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `PM-VOTE-008 a works item is marked necessary and urgent with its reason in words, and no other item is`() {
        val assembly = draft()
        for (type in listOf("MAJOR_REPAIR", "MAJOR_RENEWAL")) {
            val (item, majority) = service().addAgendaItem(entranceId, assembly.id, "Ремонт на покрива", type, necessaryReason = "  покривът тече  ")
            assertThat(item.necessaryReason).isEqualTo("покривът тече")
            assertThat(item.majorityRuleId).isEqualTo(majority.id)            // its majority is the type's own, unchanged
            assertThat(service().addAgendaItem(entranceId, assembly.id, "Ремонт", type).item.necessaryReason).isNull()
        }
        assertThatThrownBy { service().addAgendaItem(entranceId, assembly.id, "Ремонт", "MAJOR_REPAIR", necessaryReason = " ") }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-VOTE-008")
        for (other in listOf("GENERAL", "USEFUL_EXPENSE")) {
            assertThatThrownBy { service().addAgendaItem(entranceId, assembly.id, "Точка", other, necessaryReason = "спешно") }
                .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-VOTE-008").hasMessageContaining(other)
        }
    }

    @Test
    fun `PM-VOTE-010 each decision art 17 gives its own majority is a distinct item type, bound to the law's row in force on the meeting's day`() {
        val assembly = draft()                                   // meets on 2026-11-20 (Sofia)
        val expected = mapOf(
            "DEBT_RELIEF" to "DEBT_RELIEF@2026-09-03", "ADVERTISING" to "ADVERTISING@2023-09-29", "DISTRICT_HEATING_OR_GAS" to "DISTRICT_HEATING_OR_GAS@2023-09-29",
            "UTILITY_OR_EV_CHARGING" to "UTILITY_OR_EV_CHARGING@2023-09-29", "BOARD_ELECTION" to "BOARD_ELECTION@2023-09-29",
            "MAINTENANCE_OUTSOURCING" to "MAINTENANCE_OUTSOURCING@2023-09-29", "RUNNING_COST_SPLIT" to "RUNNING_COST_SPLIT@2023-09-29",
            "COMMON_PART_LETTING" to "COMMON_PART_LETTING@2009-05-01",
        )
        for ((type, id) in expected) {
            val (item, majority) = service().addAgendaItem(entranceId, assembly.id, "Точка", type)
            assertThat(item.majorityRuleId).describedAs(type).isEqualTo(id)
            assertThat(majority.rule).describedAs(type).isEqualTo("PM-VOTE-010")
            assertThat(majority.verified).describedAs(type).isFalse()                              // TODO(legal): PM-VOTE-010
        }
    }

    @Test
    fun `PM-VOTE-010 before 29 September 2023 a type under art 17 para 2 points 6–8 binds no majority`() {
        for (type in listOf("ADVERTISING", "DISTRICT_HEATING_OR_GAS", "UTILITY_OR_EV_CHARGING", "BOARD_ELECTION", "MAINTENANCE_OUTSOURCING", "RUNNING_COST_SPLIT")) {
            assertThatThrownBy { majorityRuleOn(type, "2023-09-28") }.isInstanceOfSatisfying(MajorityNotInForce::class.java) {
                assertThat(it.known).isTrue()
                assertThat(it.pending).isNull()
            }
        }
    }

    @Test
    fun `PM-VOTE-010 each of the three binds its own dated majority once the law has one, with no change in assembly`() {
        // A law table of the test's own: the numbers are placeholders, never counsel's, and each type's differs.
        val table = listOf(
            MajorityRule("ADVERTISING", "61", Comparison.AT_LEAST, Denominator.TOTAL, "2026-01-01", "test", true, "PM-VOTE-010"),
            MajorityRule("DISTRICT_HEATING_OR_GAS", "62", Comparison.MORE_THAN, Denominator.REPRESENTED, "2026-01-01", "test", true, "PM-VOTE-010"),
            MajorityRule("COMMON_PART_LETTING", "63", Comparison.AT_LEAST, Denominator.TOTAL, "2026-01-01", "test", true, "PM-VOTE-010"),
            MajorityRule("COMMON_PART_LETTING", "64", Comparison.AT_LEAST, Denominator.TOTAL, "2026-12-01", "test", true, "PM-VOTE-010"),
        )
        val law = service(Majorities { type, on -> majorityRuleOn(type, on, table) })
        val assembly = draft()                                   // meets on 2026-11-20 (Sofia)
        val bound = listOf("ADVERTISING", "DISTRICT_HEATING_OR_GAS", "COMMON_PART_LETTING").associateWith { type ->
            law.addAgendaItem(entranceId, assembly.id, "Точка", type).also { (item, majority) ->
                assertThat(item.itemType).isEqualTo(type)
                assertThat(majority.itemType).isEqualTo(type)
                assertThat(item.majorityRuleId).isEqualTo("$type@2026-01-01")   // the rule in force on the day it meets, not a later one
            }.majority
        }
        assertThat(bound.values.map { it.thresholdPct }).containsExactly("61", "62", "63")
        assertThat(bound.getValue("DISTRICT_HEATING_OR_GAS").denominator).isEqualTo(Denominator.REPRESENTED)
        assertThat(bound.getValue("ADVERTISING").denominator).isEqualTo(Denominator.TOTAL)

        // a rule not yet in force on the day the assembly meets binds nothing: refused as pending, not as unknown
        val later = service(Majorities { type, on -> majorityRuleOn(type, on, table.map { it.copy(inForceFrom = "2026-12-01") }) })
        assertThatThrownBy { later.addAgendaItem(entranceId, assembly.id, "Точка", "ADVERTISING") }
            .isInstanceOf(MajorityPending::class.java).hasMessageContaining("not yet in force")
    }

    @Test
    fun `an item of a type the law does not know is the caller's error, and an ordinary item takes the next ordinal`() {
        val assembly = draft()
        assertThatThrownBy { service().addAgendaItem(entranceId, assembly.id, "Разни", "WHIM") }
            .isInstanceOf(IllegalArgumentException::class.java)

        whenever(agenda.findByAssemblyIdOrderByOrdinal(assembly.id))
            .thenReturn(listOf(AgendaItem(UUID.randomUUID(), entranceId, assembly.id, 1, "Отчет", "GENERAL", "GENERAL@2009-01-01")))
        val (item, majority) = service().addAgendaItem(entranceId, assembly.id, "Избор на управител", "GENERAL")
        assertThat(item.ordinal).isEqualTo(2)
        assertThat(majority.denominator).isEqualTo(Denominator.REPRESENTED)
    }

    @Test
    fun `an assembly of another entrance is not found`() {
        val assembly = draft()
        assertThatThrownBy { service().addAgendaItem(UUID.randomUUID(), assembly.id, "Отчет", "GENERAL") }
            .isInstanceOf(NoSuchElementException::class.java)
    }

    @Test
    fun `PM-GOV-014 with an association and a general assembly both, the deciding body is chosen - none is refused naming the rule`() {
        form = "GA+ASSOCIATION"
        assertThatThrownBy { service().convene(entranceId, convening(), by) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-GOV-014")
        verify(aggregates, never()).insert(any<Any>())
        for (body in DecidingBody.entries) {
            assertThat(service().convene(entranceId, convening().copy(decidingBody = body.name), by).decidingBody).isEqualTo(body.name)
        }
    }

    @Test
    fun `PM-GOV-014 an entrance with one deciding body convenes that one, implied - a general assembly, or the association`() {
        for ((f, body) in listOf("GA" to "GENERAL_ASSEMBLY", "CLOSED_COMPLEX" to "GENERAL_ASSEMBLY", "ASSOCIATION" to "ASSOCIATION")) {
            form = f
            assertThat(service().convene(entranceId, convening(), by).decidingBody).isEqualTo(body)
            assertThat(service().convene(entranceId, convening().copy(decidingBody = body), by).decidingBody).isEqualTo(body)
        }
    }

    @Test
    fun `PM-GOV-014 a body the entrance does not have is a conflict, and a body that is none of the two is refused`() {
        for ((f, other) in listOf("GA" to "ASSOCIATION", "CLOSED_COMPLEX" to "ASSOCIATION", "ASSOCIATION" to "GENERAL_ASSEMBLY")) {
            form = f
            assertThatThrownBy { service().convene(entranceId, convening().copy(decidingBody = other), by) }
                .isInstanceOf(BodyNotOfThisEntrance::class.java).hasMessageContaining("PM-GOV-014")
        }
        form = "GA+ASSOCIATION"
        assertThatThrownBy { service().convene(entranceId, convening().copy(decidingBody = "BOARD"), by) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-GOV-014")
        verify(aggregates, never()).insert(any<Any>())
    }

    @Test
    fun `PM-GOV-014 owners convening on a petition where both bodies exist convene the general assembly`() {
        form = "GA+ASSOCIATION"
        val owners = service().conveneByOwners(entranceId, convening(), by) { it }
        assertThat(owners.decidingBody).isEqualTo("GENERAL_ASSEMBLY")
    }

    @Test
    fun `PM-GOV-014 an entrance the registry does not know convenes nothing`() {
        assertThatThrownBy { AssemblyService(aggregates, assemblies, agenda, LawMajorities(), clock, { null }, RowsOnAggregates(aggregates)).convene(entranceId, convening(), by) }
            .isInstanceOf(NoSuchElementException::class.java)
    }
}
