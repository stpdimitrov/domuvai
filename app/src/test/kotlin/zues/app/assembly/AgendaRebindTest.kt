package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import zues.law.majorityRuleOn
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * A move of an assembly to another day binds its items again to the law in force on that day (ASM-153): repositories
 * mocked, the clock fixed. The assembly "table" is one variable, the agenda and the bindings lists.
 */
class AgendaRebindTest {

    private val entranceId = UUID.randomUUID()
    private val convenor = UUID.randomUUID()
    private val by = Actor(convenor, "https://id.example.test/realms/domuvai", "login-convenor")

    private var stored: Assembly? = null
    private val items = mutableListOf<AgendaItem>()
    private val bindings = mutableListOf<AgendaBinding>()

    private val aggregates: JdbcAggregateTemplate = mock {
        on { insert(any<Any>()) } doAnswer {
            when (val row = it.arguments[0]) {
                is Assembly -> stored = row
                is AgendaItem -> items += row
                is AgendaBinding -> bindings += row
            }
            it.arguments[0]
        }
    }
    private val assemblies: AssemblyRepository = mock {
        on { lock(any(), any()) } doAnswer { stored }
        on { findById(any<UUID>()) } doAnswer { java.util.Optional.ofNullable(stored) }
        on { save(any<Assembly>()) } doAnswer { (it.arguments[0] as Assembly).also { saved -> stored = saved } }
    }
    private val agenda: AgendaItemRepository = mock {
        on { findByAssemblyIdOrderByOrdinal(any()) } doAnswer { items.sortedBy { it.ordinal } }
        on { save(any<AgendaItem>()) } doAnswer { (it.arguments[0] as AgendaItem).also { saved -> items.removeIf { i -> i.id == saved.id }; items += saved } }
    }

    private fun service(now: String, majorities: Majorities = LawMajorities()) =
        AssemblyService(aggregates, assemblies, agenda, majorities, Clock.fixed(Instant.parse(now), ZoneOffset.UTC), { "GA" }, RowsOnAggregates(aggregates))

    private fun convened(service: AssemblyService, meets: String): Assembly =
        service.convene(entranceId, Convene(convenor, "BM", Instant.parse(meets), "фоайето на вх. А", "IN_PERSON"), by)

    private fun bindingsOf(item: AgendaItem) = bindings.filter { it.agendaItemId == item.id }

    @Test
    fun `PM-SYS-002 a move across a row change rebinds each item to the row in force on the new day, and the old binding stays`() {
        // the law as a test says it: GENERAL as it is, and the same row again from 2027-03-01 — a row change between the two days
        val today = majorityRuleOn("GENERAL", "2027-01-01")
        val changed = today.copy(inForceFrom = "2027-03-01", source = "a later amendment (test)")
        val law = Majorities { type, on -> majorityRuleOn(type, on, listOf(today, changed)) }
        val convening = service("2027-02-01T09:00:00Z", law)
        val assembly = convened(convening, "2027-02-20T16:00:00Z")
        val item = convening.addAgendaItem(entranceId, assembly.id, "Отчет на управителя", "GENERAL").item
        assertThat(item.majorityRuleId).isEqualTo(today.id)

        convening.reschedule(entranceId, assembly.id, Instant.parse("2027-03-05T16:00:00Z"), "фоайето на вх. А")
        assertThat(items.single().majorityRuleId).isEqualTo("GENERAL@2027-03-01")         // the row in force on the meeting day
        val (added, moved) = bindingsOf(item)
        assertThat(added.cause to added.majorityRuleId).isEqualTo("ADDED" to today.id)    // the old binding stays
        assertThat(added.legalDate.toString()).isEqualTo("2027-02-20")
        assertThat(moved.cause to moved.majorityRuleId).isEqualTo("MOVED" to "GENERAL@2027-03-01")
        assertThat(moved.legalDate.toString()).isEqualTo("2027-03-05")
        assertThat(moved.basis).contains("majority GENERAL@2027-03-01").contains("a later amendment (test)")
        assertThat(moved.basisHash).hasSize(64).isNotEqualTo(added.basisHash)
        assertThat(moved.lawVersion to moved.engineVersion).isEqualTo(CATALOGUE_VERSION to ENGINE_VERSION)

        // an hour on the same day is the same law: nothing is bound again
        convening.reschedule(entranceId, assembly.id, Instant.parse("2027-03-05T17:00:00Z"), "фоайето на вх. А")
        assertThat(bindingsOf(item)).hasSize(2)
        // and back across the change, the earlier row again
        convening.reschedule(entranceId, assembly.id, Instant.parse("2027-02-25T16:00:00Z"), "фоайето на вх. А")
        assertThat(items.single().majorityRuleId).isEqualTo(today.id)
        assertThat(bindingsOf(item).map { it.majorityRuleId }).containsExactly(today.id, "GENERAL@2027-03-01", today.id)
    }

    @Test
    fun `PM-SYS-002 a move to a day on which an item could not be drafted so is refused, and nothing is rebound`() {
        val convening = service("2023-12-01T09:00:00Z")
        val assembly = convened(convening, "2024-01-10T16:00:00Z")
        convening.addAgendaItem(entranceId, assembly.id, "Отчет", "GENERAL")
        val repair = convening.addAgendaItem(entranceId, assembly.id, "Реклама на фасадата", "ADVERTISING", absenteeEligible = true).item

        // absent owners vote in writing on it from 2023-12-31 only (PM-GA-017): on the 20th it could not be open to them
        assertThatThrownBy { convening.reschedule(entranceId, assembly.id, Instant.parse("2023-12-20T16:00:00Z"), "двора") }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-GA-017").hasMessageContaining("2023-12-20")
        assertThat(stored!!.scheduledAt).isEqualTo(Instant.parse("2024-01-10T16:00:00Z"))
        assertThat(bindings.map { it.cause }).containsOnly("ADDED")                            // the GENERAL item is not rebound either
        assertThat(items.single { it.id == repair.id }.majorityRuleId).isEqualTo(repair.majorityRuleId)
    }

    @Test
    fun `PM-VOTE-003 an EXTENSION item is not moved to a day before its row is in force`() {
        val convening = service("2026-08-01T09:00:00Z")
        val assembly = convened(convening, "2026-09-10T16:00:00Z")
        val extension = convening.addAgendaItem(entranceId, assembly.id, "Надстрояване", "EXTENSION").item
        assertThat(extension.majorityRuleId).isEqualTo(majorityRuleOn("EXTENSION", "2026-09-10").id)

        assertThatThrownBy { convening.reschedule(entranceId, assembly.id, Instant.parse("2026-08-20T16:00:00Z"), "двора") }
            .isInstanceOf(MajorityPending::class.java).hasMessageContaining("EXTENSION").hasMessageContaining("2026-08-20")
        assertThat(stored!!.scheduledAt).isEqualTo(Instant.parse("2026-09-10T16:00:00Z"))
        assertThat(bindingsOf(extension).map { it.cause }).containsExactly("ADDED")
    }

    @Test
    fun `PM-GA-012 a move across 2023-09-29 binds the quorum row of the new day - the June-2023 row before it`() {
        val convening = service("2023-09-01T09:00:00Z")
        val assembly = convened(convening, "2023-10-05T16:00:00Z")
        val item = convening.addAgendaItem(entranceId, assembly.id, "Отчет", "GENERAL").item
        convening.reschedule(entranceId, assembly.id, Instant.parse("2023-09-20T16:00:00Z"), "двора")

        val (added, moved) = bindingsOf(item)
        assertThat(added.basis).contains("quorum GA_QUORUM_PCT@2023-09-29")       // ДВ 82/2023's row on 5 October
        assertThat(moved.basis).contains("quorum GA_QUORUM_PCT@2009-05-01")       // the row before it on 20 September
            .doesNotContain("GA_QUORUM_PCT@2023-09-29")
    }
}
