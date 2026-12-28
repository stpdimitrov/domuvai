package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import zues.app.registry.DecisionSource
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/** What stands behind a charge, with the repositories mocked. ChargeRunDecisionIT reads a real paper decision through the issue. */
class GaDecisionsTest {

    private val decisions: DecisionRepository = mock()
    private val merged: MergedDecisionRepository = mock()
    private val paper: PaperDecisionRepository = mock()
    private val remissionMarks: RemissionMarks = mock()
    private val standingMarks: StandingAuthorisations = mock()
    private val agendaItems: AgendaItemRepository = mock()
    private val postings: ProtocolPostingRepository = mock()
    private val paperPostings: PaperProtocolPostingRepository = mock()
    private val clock = Now(Instant.parse("2030-01-01T10:00:00Z"))
    private val port = GaDecisionsAdapter(decisions, merged, paper, remissionMarks, standingMarks, agendaItems, postings, paperPostings, clock, RowsOnAggregates(mock()))
    private val entrance = UUID.randomUUID()

    init {
        whenever(decisions.findById(any())).thenReturn(Optional.empty())
        whenever(merged.findById(any())).thenReturn(Optional.empty())
        whenever(paper.findById(any())).thenReturn(Optional.empty())
        whenever(agendaItems.findById(any())).thenReturn(Optional.empty())
    }

    /** The port's clock, set by a test that asks on a given day. */
    class Now(var at: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId?): Clock = this
        override fun instant(): Instant = at
    }

    private fun taken(outcome: String, status: String = "PROVISIONAL", of: UUID = entrance, mark: SpendingMark? = null, at: Instant = Instant.EPOCH, held: Boolean = false): Decision {
        val none = UUID.randomUUID()
        val row = Decision(
            UUID.randomUUID(), of, none, none, 1, "PM-GA-012", "TOTAL", "MORE_THAN", BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO,
            outcome, status, "basis", "hash", "v", "e", at, none, "issuer", "subject",
            spendingPurpose = mark?.purpose?.name, spendingCeilingMinor = mark?.ceilingMinor, absenteeHeld = held,
        )
        whenever(decisions.findById(row.id)).thenReturn(Optional.of(row))
        return row
    }

    private fun mergedInto(decision: Decision, outcome: String, at: Instant = Instant.EPOCH): MergedDecision {
        val none = UUID.randomUUID()
        val row = MergedDecision(
            UUID.randomUUID(), decision.entranceId, decision.assemblyId, decision.agendaItemId, decision.id, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO,
            outcome, "basis", "hash", "v", "e", at, none, "issuer", "subject",
        )
        whenever(merged.findById(row.id)).thenReturn(Optional.of(row))
        whenever(merged.findBySupersedes(decision.id)).thenReturn(row)
        return row
    }

    private fun recorded(of: UUID = entrance, mark: SpendingMark? = null, on: LocalDate = LocalDate.EPOCH, delegation: String? = null): PaperDecision {
        val row = PaperDecision(
            UUID.randomUUID(), of, "text", on, "ref", "where", "who", "basis", "hash", "v", "e", null, null, Instant.EPOCH,
            spendingPurpose = mark?.purpose?.name, spendingCeilingMinor = mark?.ceilingMinor,
            delegationForParts = delegation?.let(::BigDecimal), delegationMajorityRuleId = delegation?.let { "PM_DELEGATION@2026-09-03" },
        )
        whenever(paper.findById(row.id)).thenReturn(Optional.of(row))
        return row
    }

    private fun passed(id: UUID) = port.passed(entrance, id.toString())

    @Test
    fun `PM-FEE-012 a passed decision of the entrance stands behind a charge, PROVISIONAL or FINAL`() {
        assertThat(passed(taken("PASSED").id)).isTrue()
        assertThat(passed(taken("PASSED", "FINAL").id)).isTrue()
    }

    @Test
    fun `PM-FEE-012 a decision that did not pass, or was annulled, does not`() {
        assertThat(passed(taken("NOT_PASSED").id)).isFalse()
        assertThat(passed(taken("PASSED", "ANNULLED").id)).isFalse()
    }

    @Test
    fun `PM-FEE-012 a decision or a paper decision of another entrance does not`() {
        assertThat(passed(taken("PASSED", of = UUID.randomUUID()).id)).isFalse()
        assertThat(passed(recorded(of = UUID.randomUUID()).id)).isFalse()
    }

    @Test
    fun `PM-FEE-012 an unknown id does not, nor anything that is no id, nor another spelling of a stored one`() {
        val stored = taken("PASSED").id
        assertThat(passed(UUID.randomUUID())).isFalse()
        assertThat(port.passed(entrance, "GA-2026-03-12-4")).isFalse()
        assertThat(port.passed(entrance, "")).isFalse()
        assertThat(port.passed(entrance, stored.toString().uppercase())).isFalse()
    }

    @Test
    fun `PM-FEE-012 a decision recorded from a paper protocol does`() {
        assertThat(passed(recorded().id)).isTrue()
    }

    @Test
    fun `PM-VOTE-013 once absentee ballots are merged the merged outcome is what stands behind a charge, under either id`() {
        val overturned = taken("PASSED")
        val lost = mergedInto(overturned, "NOT_PASSED")
        assertThat(passed(overturned.id)).isFalse()
        assertThat(passed(lost.id)).isFalse()

        val turned = taken("NOT_PASSED")
        val won = mergedInto(turned, "PASSED")
        assertThat(passed(turned.id)).isTrue()
        assertThat(passed(won.id)).isTrue()
    }

    @Test
    fun `PM-FEE-012 a merged decision is the entrance's and stands only as its decision stands`() {
        assertThat(passed(mergedInto(taken("PASSED", of = UUID.randomUUID()), "PASSED").id)).isFalse()
        assertThat(passed(mergedInto(taken("PASSED", "ANNULLED"), "PASSED").id)).isFalse()
    }

    private val works = SpendingMark(SpendingPurpose.WORKS, 1_250_000)
    private val anyPurpose = SpendingMark(SpendingPurpose.GA_PURPOSE)

    private fun spending(id: UUID) = port.spending(entrance, id.toString())

    @Test
    fun `PM-FUND-007 a passed decision answers the spending mark it was closed or recorded with - purpose, and the ceiling only where one was voted`() {
        val capped = taken("PASSED", mark = works)
        assertThat(spending(capped.id)).isEqualTo(works.copy(decisionId = capped.id.toString()))
        val open = taken("PASSED", "FINAL", mark = anyPurpose)
        assertThat(spending(open.id)).isEqualTo(SpendingMark(SpendingPurpose.GA_PURPOSE, null, open.id.toString()))
        val measure = recorded(mark = SpendingMark(SpendingPurpose.PASSPORT_MEASURE, 80_000))
        assertThat(spending(measure.id)).isEqualTo(SpendingMark(SpendingPurpose.PASSPORT_MEASURE, 80_000, measure.id.toString()))
        val paper = recorded(mark = anyPurpose)
        assertThat(spending(paper.id)).isEqualTo(anyPurpose.copy(decisionId = paper.id.toString()))
    }

    @Test
    fun `PM-FUND-007 a passed decision that carries no mark answers none - it is no basis for fund spending`() {
        assertThat(spending(taken("PASSED").id)).isNull()
        assertThat(spending(recorded().id)).isNull()
    }

    @Test
    fun `PM-FUND-007 a marked decision that did not pass, was annulled, or is another entrance's answers none, nor does an unknown id`() {
        assertThat(spending(taken("NOT_PASSED", mark = works).id)).isNull()
        assertThat(spending(taken("PASSED", "ANNULLED", mark = works).id)).isNull()
        assertThat(spending(taken("PASSED", of = UUID.randomUUID(), mark = works).id)).isNull()
        assertThat(spending(recorded(of = UUID.randomUUID(), mark = works).id)).isNull()
        assertThat(spending(UUID.randomUUID())).isNull()
        assertThat(port.spending(entrance, "GA-2026-03-12-4")).isNull()
    }

    @Test
    fun `PM-FUND-007 once absentee ballots are merged the mark stands as the merged outcome does, under either id`() {
        val turned = taken("NOT_PASSED", mark = works)
        val won = mergedInto(turned, "PASSED")
        assertThat(spending(turned.id)?.copy(decisionId = null)).isEqualTo(works)
        assertThat(spending(won.id)?.copy(decisionId = null)).isEqualTo(works)

        val overturned = taken("PASSED", mark = works)
        val lost = mergedInto(overturned, "NOT_PASSED")
        assertThat(spending(overturned.id)).isNull()
        assertThat(spending(lost.id)).isNull()
    }

    @Test
    fun `PM-VOTE-013 a sitting decision and its absentee merge are one decision - the mark names the sitting decision's id under either`() {
        val sitting = taken("PASSED", mark = works)
        val merge = mergedInto(sitting, "PASSED")
        assertThat(spending(sitting.id)?.decisionId).isEqualTo(sitting.id.toString())
        assertThat(spending(merge.id)?.decisionId).isEqualTo(sitting.id.toString())
        val paper = recorded(mark = works)
        assertThat(spending(paper.id)?.decisionId).isEqualTo(paper.id.toString())
    }

    @Test
    fun `PM-VOTE-013 the canonical id is the port's answer, never on the wire - a mark as entered or shown carries none`() {
        val json = com.fasterxml.jackson.module.kotlin.jacksonObjectMapper()
        assertThat(json.writeValueAsString(works.copy(decisionId = "x"))).doesNotContain("decisionId")
        assertThat(json.readValue("""{"purpose":"WORKS","ceilingMinor":1250000}""", SpendingMark::class.java)).isEqualTo(works)
    }

    @Test
    fun `PM-FUND-006 a spending mark is a purpose, its ceiling optional and, where given, more than nothing`() {
        assertThat(SpendingMark(SpendingPurpose.WORKS).ceilingMinor).isNull()
        assertThat(SpendingMark(SpendingPurpose.WORKS, 1).ceilingMinor).isEqualTo(1)
        for (none in listOf(0L, -1L)) assertThatThrownBy { SpendingMark(SpendingPurpose.WORKS, none) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThat(SpendingPurpose.entries.map { it.name }).containsExactly("WORKS", "PASSPORT_MEASURE", "GA_PURPOSE")
    }

    private val unit = UUID.randomUUID()
    private val remits = RemissionMark(listOf(RemittedUnit(unit, 40_000), RemittedUnit(UUID.randomUUID())))

    private fun remission(id: UUID) = port.remission(entrance, id.toString())

    @Test
    fun `PM-DEBT-010 a passed decision answers the remission mark it was closed or recorded with, under its canonical id`() {
        val sitting = taken("PASSED")
        whenever(remissionMarks.ofDecision(sitting.id)).thenReturn(remits)
        val merge = mergedInto(sitting, "PASSED")
        assertThat(remission(sitting.id)).isEqualTo(remits.copy(decisionId = sitting.id.toString()))
        assertThat(remission(merge.id)).isEqualTo(remits.copy(decisionId = sitting.id.toString()))
        assertThat(remission(merge.id)?.of(unit)?.ceilingMinor).isEqualTo(40_000)
        val paperDecision = recorded()
        whenever(remissionMarks.ofPaper(paperDecision.id)).thenReturn(remits)
        assertThat(remission(paperDecision.id)?.decisionId).isEqualTo(paperDecision.id.toString())
    }

    @Test
    fun `PM-DEBT-010 a decision that did not pass, another entrance's, or a passed one with no mark answers none`() {
        val lost = taken("NOT_PASSED")
        whenever(remissionMarks.ofDecision(lost.id)).thenReturn(remits)
        assertThat(remission(lost.id)).isNull()
        val elsewhere = recorded(of = UUID.randomUUID())
        whenever(remissionMarks.ofPaper(elsewhere.id)).thenReturn(remits)
        assertThat(remission(elsewhere.id)).isNull()
        assertThat(remission(taken("PASSED").id)).isNull()
        assertThat(remission(recorded().id)).isNull()
        assertThat(port.remission(entrance, "GA-7")).isNull()
    }

    @Test
    fun `PM-DEBT-010 a remission mark names its units each once, a ceiling only more than nothing, and never its canonical id on the wire`() {
        assertThatThrownBy { RemissionMark(emptyList()) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { RemissionMark(listOf(RemittedUnit(unit), RemittedUnit(unit, 5))) }.isInstanceOf(IllegalArgumentException::class.java)
        for (none in listOf(0L, -1L)) assertThatThrownBy { RemittedUnit(unit, none) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThat(remits.of(UUID.randomUUID())).isNull()
        val json = com.fasterxml.jackson.module.kotlin.jacksonObjectMapper()
        assertThat(json.writeValueAsString(remits.copy(decisionId = "x"))).doesNotContain("decisionId")
        assertThat(json.readValue("""{"units":[{"unitId":"$unit","ceilingMinor":40000}]}""", RemissionMark::class.java).of(unit)).isEqualTo(RemittedUnit(unit, 40_000))
    }

    private val urgent = StandingAuthorisation(500_000, LocalDate.parse("2027-06-30"))
    private val sittingDay = LocalDate.parse("2026-03-02")   // a Monday

    private fun standing(id: UUID) = port.standingAuthorisation(entrance, id.toString())

    /** A sitting held on [sittingDay] — its protocol posted that day unless [posted] says none, its item eligible for absentee ballots, and the sitting holding them, if [eligible]. */
    private fun sat(outcome: String = "PASSED", posted: Boolean = true, eligible: Boolean = false): Decision = taken(outcome, at = Instant.parse("${sittingDay}T08:00:00Z"), held = eligible).also {
        if (posted) whenever(postings.findByAssemblyId(it.assemblyId))
            .thenReturn(ProtocolPosting(UUID.randomUUID(), entrance, it.assemblyId, sittingDay, UUID.randomUUID(), "issuer", "subject", Instant.EPOCH, place = "the board"))
        whenever(agendaItems.findById(it.agendaItemId)).thenReturn(Optional.of(AgendaItem(it.agendaItemId, entrance, it.assemblyId, 1, "Авария", "ORDINARY", "PM-GA-012", eligible)))
    }

    /** The port asks on [day], noon in Sofia. */
    private fun askOn(day: LocalDate) { clock.at = Instant.parse("${day}T10:00:00Z") }

    @Test
    fun `PM-VOTE-009 a passed decision answers its standing authorisation under its canonical id, from the day it was taken`() {
        val sitting = sat()
        whenever(standingMarks.ofDecision(sitting.id)).thenReturn(urgent)
        val merge = mergedInto(sitting, "PASSED")
        val canonical = urgent.copy(decisionId = sitting.id.toString(), takenOn = sittingDay)
        assertThat(standing(sitting.id)).isEqualTo(canonical)
        assertThat(standing(merge.id)).isEqualTo(canonical)                // the merged decision's id answers the same, by the sitting's id
        val paperDecision = recorded()
        whenever(standingMarks.ofPaper(paperDecision.id)).thenReturn(urgent)
        assertThat(standing(paperDecision.id)).isEqualTo(urgent.copy(decisionId = paperDecision.id.toString(), takenOn = paperDecision.protocolDate))
    }

    @Test
    fun `PM-VOTE-009 a provisional decision's standing authorisation answers none, and the same decision answers it once final`() {
        val sitting = sat()
        whenever(standingMarks.ofDecision(sitting.id)).thenReturn(urgent)
        val merge = mergedInto(sitting, "PASSED")
        val finalOn = LocalDate.parse(checkNotNull(standing(sittingDay.toString(), sittingDay.toString(), sittingDay.toString()).finalOn))
        assertThat(finalOn).isAfter(sittingDay.plusDays(30))                     // the time to seek annulment runs first (PM-GA-023)
        for (day in listOf(sittingDay, finalOn.minusDays(1))) {
            askOn(day)
            assertThat(standing(sitting.id)).describedAs("on $day").isNull()
            assertThat(standing(merge.id)).describedAs("on $day").isNull()
            assertThat(port.passed(entrance, sitting.id.toString())).isTrue()   // still passed (#326): only the authorisation waits
        }
        askOn(finalOn)
        assertThat(standing(sitting.id)).isEqualTo(urgent.copy(decisionId = sitting.id.toString(), takenOn = sittingDay))
        assertThat(standing(merge.id)).isEqualTo(urgent.copy(decisionId = sitting.id.toString(), takenOn = sittingDay))
    }

    @Test
    fun `PM-VOTE-009 a decision whose final day is not known answers none - no protocol posted, or absentee ballots not merged`() {
        val unposted = sat(posted = false)
        whenever(standingMarks.ofDecision(unposted.id)).thenReturn(urgent)
        assertThat(standing(unposted.id)).isNull()                          // 2030: years on, still PROVISIONAL
        val awaiting = sat(eligible = true)
        whenever(standingMarks.ofDecision(awaiting.id)).thenReturn(urgent)
        assertThat(standing(awaiting.id)).isNull()
        val mergedOn = sittingDay.plusDays(60)
        val merge = mergedInto(awaiting, "PASSED", at = Instant.parse("${mergedOn}T08:00:00Z"))
        askOn(mergedOn.minusDays(1))
        assertThat(standing(merge.id)).isNull()                             // final only on the merge's day
        askOn(mergedOn)
        assertThat(standing(merge.id)).isEqualTo(urgent.copy(decisionId = awaiting.id.toString(), takenOn = sittingDay))
    }

    @Test
    fun `PM-VOTE-009 a decision that did not pass, a merge that turned it, another entrance's, or one with no authorisation answers none`() {
        val lost = sat("NOT_PASSED")
        whenever(standingMarks.ofDecision(lost.id)).thenReturn(urgent)
        assertThat(standing(lost.id)).isNull()
        val turned = sat()
        whenever(standingMarks.ofDecision(turned.id)).thenReturn(urgent)
        assertThat(standing(mergedInto(turned, "NOT_PASSED").id)).isNull()
        assertThat(standing(turned.id)).isNull()
        val elsewhere = recorded(of = UUID.randomUUID())
        whenever(standingMarks.ofPaper(elsewhere.id)).thenReturn(urgent)
        assertThat(standing(elsewhere.id)).isNull()
        assertThat(standing(sat().id)).isNull()
        assertThat(port.standingAuthorisation(entrance, "GA-7")).isNull()
    }

    @Test
    fun `PM-VOTE-009 a standing authorisation names its cap - none, nothing, less or a fraction of a cent is refused - and never its canonical id on the wire`() {
        val json = com.fasterxml.jackson.module.kotlin.jacksonObjectMapper().findAndRegisterModules()
        for (none in listOf(0L, -1L)) assertThatThrownBy { StandingAuthorisation(none) }.isInstanceOf(IllegalArgumentException::class.java)
        for (wrong in listOf("""{}""", """{"validUntil":"2027-06-30"}""", """{"capMinor":0}""", """{"capMinor":12.5}"""))
            assertThatThrownBy { json.readValue(wrong, StandingAuthorisation::class.java) }.describedAs(wrong).hasRootCauseInstanceOf(IllegalArgumentException::class.java)
        assertThat(json.readValue("""{"capMinor":500000,"validUntil":"2027-06-30"}""", StandingAuthorisation::class.java)).isEqualTo(urgent)
        assertThat(json.readValue("""{"capMinor":500000}""", StandingAuthorisation::class.java).validUntil).isNull()
        assertThat(json.writeValueAsString(urgent.copy(decisionId = "x", takenOn = LocalDate.EPOCH))).doesNotContain("decisionId").doesNotContain("takenOn")
        assertThatThrownBy { urgent.requireFrom(LocalDate.parse("2027-07-01")) }.isInstanceOf(LapsedAuthorisation::class.java)
        urgent.requireFrom(LocalDate.parse("2027-06-30"))   // valid on the day it is taken
    }

    @Test
    fun `PM-VOTE-009 the authorisations in force on a day - taken by it, final by it, valid through it, of a passed decision, each once`() {
        val finalOn = LocalDate.parse(checkNotNull(standing(sittingDay.toString(), sittingDay.toString(), sittingDay.toString()).finalOn))
        val (open, until) = sat() to sat()
        val lost = sat("NOT_PASSED")
        mergedInto(open, "PASSED")
        val onPaper = recorded(on = sittingDay)   // final as recorded
        whenever(decisions.findByEntranceId(entrance)).thenReturn(listOf(open, until, lost))
        whenever(paper.findByEntranceIdOrderByProtocolDateDescRecordedAtDesc(entrance)).thenReturn(listOf(onPaper))
        whenever(standingMarks.marked(listOf(open.id, until.id, lost.id), listOf(onPaper.id))).thenReturn(listOf(open.id, until.id, lost.id, onPaper.id))
        whenever(standingMarks.ofDecision(open.id)).thenReturn(StandingAuthorisation(100))
        whenever(standingMarks.ofDecision(until.id)).thenReturn(StandingAuthorisation(200, finalOn.plusDays(10)))
        whenever(standingMarks.ofDecision(lost.id)).thenReturn(StandingAuthorisation(300))
        whenever(standingMarks.ofPaper(onPaper.id)).thenReturn(StandingAuthorisation(400))
        fun caps(on: LocalDate) = port.standingAuthorisations(entrance, on).map { it.capMinor }
        assertThat(caps(finalOn.plusDays(10))).containsExactlyInAnyOrder(100, 200, 400)
        assertThat(caps(finalOn.plusDays(11))).containsExactlyInAnyOrder(100, 400)
        assertThat(caps(finalOn.minusDays(1))).containsExactly(400)           // the sittings' decisions are PROVISIONAL that day
        assertThat(caps(sittingDay.minusDays(1))).isEmpty()                           // before any was taken
        assertThat(port.standingAuthorisations(entrance, finalOn).map { it.decisionId }).doesNotHaveDuplicates().doesNotContainNull()
    }

    @Test
    fun `PM-ORG-012 an entrance's history is every decision it took, adopted or not, in force only where it stands`() {
        val agenda: AgendaItemRepository = mock()
        val adopted = taken("PASSED")
        val rejected = taken("NOT_PASSED")
        val annulled = taken("PASSED", "ANNULLED")
        val turned = taken("PASSED")
        val merge = mergedInto(turned, "NOT_PASSED")
        val onPaper = recorded()
        val sitting = listOf(adopted, rejected, annulled, turned)
        whenever(decisions.findByEntranceId(entrance)).thenReturn(sitting)
        whenever(merged.findByEntranceId(entrance)).thenReturn(listOf(merge))
        whenever(paper.findByEntranceIdOrderByProtocolDateDescRecordedAtDesc(entrance)).thenReturn(listOf(onPaper))
        whenever(agenda.findAllById(any())).thenReturn(sitting.map { AgendaItem(it.agendaItemId, entrance, it.assemblyId, 1, "item of ${it.id}", "ORDINARY", "PM-GA-012") })

        val history = BindingDecisionsAdapter(decisions, merged, agenda, paper, port, RowsOnAggregates(mock())).of(entrance)

        assertThat(history.map { listOf(it.id, it.text, it.source, it.decidedOn, it.adopted, it.inForce) }).containsExactlyInAnyOrder(
            listOf(adopted.id, "item of ${adopted.id}", DecisionSource.SITTING, LocalDate.EPOCH, true, true),
            listOf(rejected.id, "item of ${rejected.id}", DecisionSource.SITTING, LocalDate.EPOCH, false, false),
            listOf(annulled.id, "item of ${annulled.id}", DecisionSource.SITTING, LocalDate.EPOCH, true, false),
            listOf(turned.id, "item of ${turned.id}", DecisionSource.SITTING, LocalDate.EPOCH, false, false),
            listOf(onPaper.id, "text", DecisionSource.PAPER, LocalDate.EPOCH, true, true),
        )
    }

    private fun announced(id: UUID) = port.announcement(entrance, id.toString())

    /** A sitting decision of the roof, its item's text kept, the sitting at the epoch: 1970-01-01 in Sofia. */
    private fun roof(outcome: String = "PASSED", of: UUID = entrance): Decision = taken(outcome, of = of).also {
        whenever(agendaItems.findById(it.agendaItemId)).thenReturn(Optional.of(AgendaItem(it.agendaItemId, of, it.assemblyId, 1, "Ремонт на покрива", "ORDINARY", "PM-GA-012")))
    }

    private fun postedFor(decision: Decision, place: String? = "the notice board by the lift", of: UUID = decision.entranceId): ProtocolPosting {
        val row = ProtocolPosting(UUID.randomUUID(), of, decision.assemblyId, LocalDate.parse("1970-01-05"), UUID.randomUUID(), "issuer", "subject", Instant.EPOCH, place = place)
        whenever(postings.findByAssemblyId(decision.assemblyId)).thenReturn(row)
        return row
    }

    @Test
    fun `PM-DEBT-004 a posted decision answers its text, its tally as recorded, the day it was taken and the posting act`() {
        val sitting = roof()
        val posting = postedFor(sitting)
        val answer = announced(sitting.id)!!
        assertThat(answer.decisionId).isEqualTo(sitting.id.toString())
        assertThat(answer.text).isEqualTo("Ремонт на покрива")
        assertThat(answer.takenOn).isEqualTo(LocalDate.EPOCH)
        assertThat(answer.tally).isEqualTo(RecordedTally("PM-GA-012", "TOTAL", "MORE_THAN", BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ZERO, false, "hash"))
        assertThat(answer.protocolRef).isNull()
        assertThat(answer.posting).isEqualTo(PostingAct(posting.postedOn, "the notice board by the lift", posting.postedBy, posting.recordedAt))
        assertThat(announced(roof().also { postedFor(it, place = null) }.id)!!.posting!!.place).isNull()   // entered before the place was asked: still the act
    }

    @Test
    fun `PM-DEBT-004 a passed decision whose protocol has no posting recorded answers the act as none - another entrance's posting is none too`() {
        val unposted = roof()
        whenever(postings.findByAssemblyId(unposted.assemblyId)).thenReturn(null)
        assertThat(announced(unposted.id)!!.posting).isNull()
        assertThat(announced(unposted.id)!!.text).isEqualTo("Ремонт на покрива")
        val strayed = roof().also { postedFor(it, of = UUID.randomUUID()) }
        assertThat(announced(strayed.id)!!.posting).isNull()
    }

    @Test
    fun `PM-DEBT-004 a merged decision answers under either id with the canonical id and the merged tally`() {
        val sitting = roof("NOT_PASSED")
        val merge = mergedInto(sitting, "PASSED")
        val posting = postedFor(sitting)
        for (asked in listOf(sitting.id, merge.id)) {
            val answer = announced(asked)!!
            assertThat(answer.decisionId).isEqualTo(sitting.id.toString())
            assertThat(answer.tally!!.merged).isTrue()
            assertThat(answer.tally!!.forParts).isEqualTo(merge.tallyFor)
            assertThat(answer.tally!!.basisHash).isEqualTo(merge.basisHash)
            assertThat(answer.takenOn).isEqualTo(LocalDate.EPOCH)
            assertThat(answer.posting!!.postedOn).isEqualTo(posting.postedOn)
        }
        assertThat(announced(mergedInto(roof(), "NOT_PASSED").id)).isNull()   // a merge that turned it: no decision to enforce
    }

    @Test
    fun `PM-GA-025 the announcement answers the term the decision states - a sitting's and a paper decision's - and none where none is stated`() {
        val term = LocalDate.parse("1970-03-01")
        val sitting = roof().copy(statedTerm = term).also { whenever(decisions.findById(it.id)).thenReturn(Optional.of(it)) }
        assertThat(announced(sitting.id)!!.statedTerm).isEqualTo(term)
        val onPaper = recorded().copy(statedTerm = term).also { whenever(paper.findById(it.id)).thenReturn(Optional.of(it)) }
        assertThat(announced(onPaper.id)!!.statedTerm).isEqualTo(term)
        assertThat(announced(roof().id)!!.statedTerm).isNull()
    }

    @Test
    fun `PM-DEBT-004 a paper decision answers from its recorded protocol - no tally, and no posting while none is recorded`() {
        val onPaper = recorded()
        assertThat(announced(onPaper.id)).isEqualTo(DecisionAnnouncement(onPaper.id.toString(), "text", onPaper.protocolDate, null, "ref", null))
    }

    @Test
    fun `PM-GA-020 a paper decision whose protocol's posting is recorded answers that posting act - another entrance's posting is none`() {
        val onPaper = recorded()
        val row = PaperProtocolPosting(UUID.randomUUID(), entrance, onPaper.id, LocalDate.parse("1970-01-05"), "the notice board by the lift", UUID.randomUUID(), "issuer", "subject", Instant.EPOCH, UUID.randomUUID())
        whenever(paperPostings.findByPaperDecisionId(onPaper.id)).thenReturn(row)
        assertThat(announced(onPaper.id)).isEqualTo(
            DecisionAnnouncement(onPaper.id.toString(), "text", onPaper.protocolDate, null, "ref", PostingAct(row.postedOn, row.place, row.postedBy, row.recordedAt)),
        )
        val strayed = recorded()
        whenever(paperPostings.findByPaperDecisionId(strayed.id)).thenReturn(row.copy(paperDecisionId = strayed.id, entranceId = UUID.randomUUID()))
        assertThat(announced(strayed.id)!!.posting).isNull()
    }

    @Test
    fun `PM-SYS-013 only a recorded posting act is a paper decision's delivery - without one the act is none`() {
        val onPaper = recorded()
        whenever(paperPostings.findByPaperDecisionId(onPaper.id)).thenReturn(null)
        assertThat(announced(onPaper.id)!!.posting).isNull()
    }

    @Test
    fun `PM-DEBT-004 a decision that did not pass, another entrance's, an unknown id or no id answers none`() {
        assertThat(announced(roof("NOT_PASSED").id)).isNull()
        assertThat(announced(roof(of = UUID.randomUUID()).id)).isNull()
        assertThat(announced(recorded(of = UUID.randomUUID()).id)).isNull()
        assertThat(announced(UUID.randomUUID())).isNull()
        assertThat(port.announcement(entrance, "GA-7")).isNull()
    }

    private fun underItem(decision: Decision, type: String): Decision = decision.also {
        whenever(agendaItems.findById(it.agendaItemId)).thenReturn(Optional.of(AgendaItem(it.agendaItemId, it.entranceId, it.assemblyId, 1, "Възлагане на професионален управител", type, "$type@2026-09-03")))
    }

    @Test
    fun `PM-GOV-010 the item type is told of a passed sitting decision only, under either id of a merged one`() {
        val delegated = underItem(taken("PASSED"), "PM_DELEGATION")
        assertThat(port.itemType(entrance, delegated.id.toString())).isEqualTo("PM_DELEGATION")
        assertThat(port.itemType(entrance, underItem(taken("NOT_PASSED"), "PM_DELEGATION").id.toString())).isNull()
        assertThat(port.itemType(entrance, underItem(taken("PASSED", of = UUID.randomUUID()), "PM_DELEGATION").id.toString())).isNull()
        val turned = underItem(taken("NOT_PASSED"), "PM_DELEGATION")
        assertThat(port.itemType(entrance, mergedInto(turned, "PASSED").id.toString())).isEqualTo("PM_DELEGATION")
        assertThat(port.itemType(entrance, turned.id.toString())).isEqualTo("PM_DELEGATION")
        assertThat(port.itemType(entrance, recorded().id.toString())).isNull()      // a paper decision claims no item
        assertThat(port.itemType(entrance, "GA-7")).isNull()
    }

    @Test
    fun `PM-FEE-003 the majority a decision met for its item type is a sitting's as counted, and a paper record's only with its parts stated`() {
        val split = underItem(taken("PASSED"), "RUNNING_COST_SPLIT")
        assertThat(port.itemMajority(entrance, split.id.toString())).isEqualTo(split.majorityRuleId)
        assertThat(port.itemMajority(entrance, underItem(taken("NOT_PASSED"), "RUNNING_COST_SPLIT").id.toString())).isNull()
        fun typed(parts: String?) = recorded().copy(itemType = "RUNNING_COST_SPLIT", itemForParts = parts?.let(::BigDecimal), itemMajorityRuleId = "RUNNING_COST_SPLIT@x")
            .also { whenever(paper.findById(it.id)).thenReturn(Optional.of(it)) }
        assertThat(port.itemMajority(entrance, typed("60").id.toString())).isEqualTo("RUNNING_COST_SPLIT@x")
        assertThat(port.itemMajority(entrance, typed(null).id.toString())).isNull()                 // a type with no parts shows no majority met
        assertThat(port.itemMajority(entrance, recorded().id.toString())).isNull()
        assertThat(port.itemMajority(entrance, "GA-7")).isNull()
    }

    @Test
    fun `PM-MNT-003 the agenda item a sitting decision was taken on is told passed or not, under either id of a merged one`() {
        val against = taken("NOT_PASSED")
        assertThat(port.agendaItem(entrance, against.id.toString())).isEqualTo(against.agendaItemId)
        val turned = taken("NOT_PASSED")
        assertThat(port.agendaItem(entrance, mergedInto(turned, "PASSED").id.toString())).isEqualTo(turned.agendaItemId)
        assertThat(port.agendaItem(entrance, taken("PASSED", of = UUID.randomUUID()).id.toString())).isNull()   // another entrance's
        assertThat(port.agendaItem(entrance, taken("PASSED", status = "ANNULLED").id.toString())).isNull()
        assertThat(port.agendaItem(entrance, recorded().id.toString())).isNull()      // a paper decision claims no item
        assertThat(port.agendaItem(entrance, "GA-7")).isNull()
    }

    @Test
    fun `PM-GOV-010 a paper decision answers PM_DELEGATION only where it carries a delegation mark, an unmarked one none`() {
        val marked = recorded(delegation = "60")
        val unmarked = recorded()
        assertThat(port.itemType(entrance, marked.id.toString())).isEqualTo("PM_DELEGATION")
        assertThat(port.itemType(entrance, unmarked.id.toString())).isNull()
        assertThat(port.itemType(UUID.randomUUID(), marked.id.toString())).isNull()   // another entrance's
    }

    @Test
    fun `PM-PMC-004 the firm's mandate may cite a marked paper decision and no other`() {
        val adapter = DelegationDecisionsAdapter(port)
        assertThat(adapter.delegates(entrance, recorded(delegation = "50.5").id.toString())).isTrue()
        assertThat(adapter.delegates(entrance, recorded().id.toString())).isFalse()
    }

    /** A correction of [old] recorded on [on], superseding it (DEC-02): the old row is left as it was. */
    private fun corrects(old: PaperDecision, mark: SpendingMark? = null, on: LocalDate = old.protocolDate, text: String = "corrected"): PaperDecision {
        val row = recorded(old.entranceId, mark, on).copy(decisionText = text, supersedes = old.id, correctionReason = "transcribed wrong")
        whenever(paper.findById(row.id)).thenReturn(Optional.of(row))
        whenever(paper.findBySupersedes(old.id)).thenReturn(row)
        return row
    }

    @Test
    fun `PM-FEE-012 the tariff basis read follows the correction - under either id the correction answers, and the old id says it was superseded`() {
        val wrong = recorded(mark = SpendingMark(SpendingPurpose.WORKS, 100))
        val right = corrects(wrong, SpendingMark(SpendingPurpose.GA_PURPOSE, 250))
        assertThat(passed(wrong.id)).isTrue()                                         // what was issued on it is not voided
        assertThat(passed(right.id)).isTrue()
        for (asked in listOf(wrong.id, right.id)) {
            assertThat(port.spending(entrance, asked.toString())).isEqualTo(SpendingMark(SpendingPurpose.GA_PURPOSE, 250, right.id.toString()))
            assertThat(announced(asked)?.decisionId).isEqualTo(right.id.toString())
            assertThat(announced(asked)?.text).isEqualTo("corrected")
        }
        assertThat(port.supersededBy(entrance, wrong.id.toString())).isEqualTo(right.id.toString())
        assertThat(port.supersededBy(entrance, right.id.toString())).isNull()         // the correction stands
        assertThat(port.supersededBy(UUID.randomUUID(), wrong.id.toString())).isNull() // another entrance learns nothing
        assertThat(port.supersededBy(entrance, "not an id")).isNull()
        val again = corrects(right, SpendingMark(SpendingPurpose.WORKS, 300))          // a chain: the last correction answers
        assertThat(port.supersededBy(entrance, wrong.id.toString())).isEqualTo(again.id.toString())
        assertThat(port.spending(entrance, wrong.id.toString())?.decisionId).isEqualTo(again.id.toString())
    }

    @Test
    fun `PM-FEE-012 an entrance's history lists a correction in place of the record it supersedes`() {
        val agenda: AgendaItemRepository = mock()
        val wrong = recorded()
        val right = corrects(wrong)
        val untouched = recorded()
        whenever(decisions.findByEntranceId(entrance)).thenReturn(emptyList())
        whenever(merged.findByEntranceId(entrance)).thenReturn(emptyList())
        whenever(agenda.findAllById(any())).thenReturn(emptyList())
        whenever(paper.findByEntranceIdOrderByProtocolDateDescRecordedAtDesc(entrance)).thenReturn(listOf(right, wrong, untouched))
        assertThat(BindingDecisionsAdapter(decisions, merged, agenda, paper, port, RowsOnAggregates(mock())).of(entrance).map { it.id }).containsExactly(right.id, untouched.id)
    }
}
