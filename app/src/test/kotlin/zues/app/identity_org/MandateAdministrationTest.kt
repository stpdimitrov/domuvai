package zues.app.identity_org

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argThat
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Role
import zues.app.policy.RoleSource
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

private const val THE_ISSUER = "https://id.example.test/realms/domuvai"

/**
 * Recording and ending a mandate, with the real policy and the real administrators over a configuration the test
 * gives and the tables mocked — no Spring, no database. Proves only a login the deployment names does either, that
 * everybody else is refused before anything is looked at or changed, that a new executive mandate ends the ones it
 * succeeds, and that every act is recorded (PM-SEC-001, PM-GOV-004, PM-SEC-004).
 */
class MandateAdministrationTest {

    private val store: MandateStore = mock()
    /** Everybody holds a title here, save in the PM-GOV-006 tests, which give their own. */
    private val titled = TitleHolders { _, _, _ -> true }
    private val acts: MandateActLog = mock()
    private val entrance = UUID.randomUUID()
    private val manager = Asking(Login(THE_ISSUER, "manager"), UUID.randomUUID())
    private val owner = Asking(Login(THE_ISSUER, "owner"), UUID.randomUUID())
    private val inTheEntrance = RoleSource { who, at, _ ->
        when (who) { manager -> setOf(Held(Role.BM, at)); owner -> setOf(Held(Role.OWN, at, setOf(UUID.randomUUID()))); else -> emptySet() }
    }
    private val policy = Policy(listOf(inTheEntrance, Administrators(THE_ISSUER, "operator")))
    // 00:30 on 1 June in Sofia; still 31 May in UTC
    private val clock = Clock.fixed(Instant.parse("2026-05-31T21:30:00Z"), ZoneOffset.UTC)
    private val administration = MandateAdministration(store, policy, acts, clock, titled)

    private val operator = Asking(Login(THE_ISSUER, "operator"), null)
    private val maria = UUID.randomUUID()
    private val from = LocalDate.parse("2026-05-10")
    private val to = LocalDate.parse("2028-05-10")
    private fun aMandate(body: String = "BM") = RecordMandate(body, maria, from, to, "  Протокол № 3 от 10.05.2026 ")

    @Test
    fun `PM-SEC-001 the administrator records a mandate from its protocol, and the act is on the record`() {
        val done = (administration.record(operator, entrance, aMandate("CTL")) as MandateAnswer.Done).value
        verify(store).add(done.mandateId, entrance, "CTL", maria, from, to, "Протокол № 3 от 10.05.2026", false)
        verify(acts).record(MandateAct("RECORDED", entrance, operator.login!!, "PM-SEC-001", done.mandateId, "CTL", maria, from, to, protocolRef = "Протокол № 3 от 10.05.2026", chair = false))
        assertThat(done.succeeded).isEmpty()
        verify(store, never()).end(any(), any())
    }

    /** The assembly's answer: only "delegated" in [entrance] is a passed decision of the delegation item (PM-GOV-010). */
    private val delegations = DelegationDecisions { at, decision -> at == entrance && decision == "delegated" }
    private val firmRecorder = MandateAdministration(store, policy, acts, clock, titled, "", delegations, Deployment.PROFESSIONAL)
    private val firm = UUID.randomUUID()
    private fun theFirms(decision: String?) = RecordMandate("PMC", firm, from, from.plusYears(5), "Протокол № 5", delegationDecisionId = decision)

    @Test
    fun `PM-GOV-010 the firm's mandate is recorded on a passed decision of the delegation item in this entrance — the decision kept on it and its entry`() {
        val done = (firmRecorder.record(operator, entrance, theFirms(" delegated ")) as MandateAnswer.Done).value
        verify(store).addDelegated(done.mandateId, entrance, firm, from, from.plusYears(5), "Протокол № 5", "delegated", null)
        verify(store, never()).add(any(), any(), any(), any(), any(), any(), any(), any(), anyOrNull())
        verify(acts).record(MandateAct("RECORDED", entrance, operator.login!!, "PM-SEC-001", done.mandateId, "PMC", firm, from, from.plusYears(5), protocolRef = "Протокол № 5", chair = false, delegationDecisionId = "delegated"))
        // the firm sits on no board, so no title is asked of it; its mandate stays roleless
        assertThat(Mandate(done.mandateId, entrance, "PMC", firm, from, from.plusYears(5), null).role).isNull()
    }

    @Test
    fun `PM-PMC-004 the firm's mandate without a passed delegation decision of this entrance is refused, and nothing is stored`() {
        val otherEntrance = DelegationDecisions { at, decision -> at != entrance && decision == "delegated" }
        val cases = mapOf(
            "no decision" to (firmRecorder to theFirms(null)),
            "a blank one" to (firmRecorder to theFirms("  ")),
            "a failed or another item's decision" to (firmRecorder to theFirms("failed")),
            "another entrance's decision" to (MandateAdministration(store, policy, acts, clock, titled, "", otherEntrance, Deployment.PROFESSIONAL) to theFirms("delegated")),
            "no assembly to answer" to (MandateAdministration(store, policy, acts, clock, titled, deployment = Deployment.PROFESSIONAL) to theFirms("delegated")),
        )
        for ((case, run) in cases) {
            assertThatThrownBy { run.first.record(operator, entrance, run.second) }.describedAs(case).isInstanceOf(DelegationNotDecided::class.java)
        }
        assertThatThrownBy { firmRecorder.record(operator, entrance, aMandate("BM").copy(delegationDecisionId = "delegated")) }.isInstanceOf(IllegalArgumentException::class.java)
        verifyNoInteractions(store)
        verify(acts, never()).record(any())
    }

    @Test
    fun `PM-SEC-001 nobody else records or ends a mandate — refused before anything is looked at or changed, a signed-in attempt recorded`() {
        val others = listOf(
            manager, owner, Asking(Login(THE_ISSUER, "stranger"), UUID.randomUUID()), Asking(Login(THE_ISSUER, "untied"), null),
            Asking(Login("$THE_ISSUER-other", "operator"), null), Asking(null, UUID.randomUUID()), Asking(null, null),
        )
        val someMandate = UUID.randomUUID()
        for (who in others) {
            assertThat(administration.record(who, entrance, aMandate())).describedAs("$who").isEqualTo(MandateAnswer.Refused("PM-SEC-001"))
            assertThat(administration.record(who, entrance, RecordMandate())).describedAs("$who").isEqualTo(MandateAnswer.Refused("PM-SEC-001"))   // not told what it lacks
            assertThat(administration.end(who, entrance, someMandate, from, "Протокол")).describedAs("$who").isEqualTo(MandateAnswer.Refused("PM-SEC-001"))
            assertThat(administration.end(who, entrance, someMandate, null, null)).describedAs("$who").isEqualTo(MandateAnswer.Refused("PM-SEC-001"))
        }
        verifyNoInteractions(store)
        // the manager making himself a mandate: entered as his attempt, with what he asked for
        verify(acts).record(MandateAct("RECORD_REFUSED", entrance, manager.login!!, "PM-SEC-001", body = "BM", partyId = maria))
        verify(acts).record(MandateAct("END_REFUSED", entrance, owner.login!!, "PM-SEC-001", someMandate, onDay = from))
        verify(acts, never()).record(argThat { act == "RECORDED" || act == "ENDED" })
        verify(acts, never()).record(argThat { by == null })                              // nobody signed in: nobody to enter
        administration.record(owner, entrance, RecordMandate("B\u0000M\n" + "x".repeat(200), maria))
        verify(acts).record(argThat { act == "RECORD_REFUSED" && body == "BM" + "x".repeat(62) })   // kept as a short line of ordinary characters
    }

    @Test
    fun `PM-SEC-001 nobody asking is refused unless sign-in is switched off in so many words — nothing recorded and nothing written`() {
        for (mode in listOf("", " ", "on", "of", "false", "off please")) {
            val closed = MandateAdministration(store, policy, acts, clock, titled, mode)
            assertThat(closed.record(Asking(null, null), entrance, aMandate())).describedAs("mode '$mode'").isEqualTo(MandateAnswer.Refused("PM-SEC-001"))
        }
        verifyNoInteractions(store, acts)
    }

    @Test
    fun `PM-SEC-001 with sign-in switched off only nobody asking is served — whoever is somebody is decided, and an end is refused`() {
        val open = MandateAdministration(store, policy, acts, clock, titled, "off")
        assertThat(open.record(manager, entrance, aMandate())).isEqualTo(MandateAnswer.Refused("PM-SEC-001"))
        assertThat(open.record(Asking(null, UUID.randomUUID()), entrance, aMandate())).isEqualTo(MandateAnswer.Refused("PM-SEC-001"))
        assertThat(open.end(Asking(null, null), entrance, UUID.randomUUID(), from, "Протокол")).isEqualTo(MandateAnswer.Refused("PM-SEC-001"))
        verifyNoInteractions(store)
        verify(acts).record(MandateAct("RECORD_REFUSED", entrance, manager.login!!, "PM-SEC-001", body = "BM", partyId = maria))   // the attempt of the one with a login
        verify(acts, never()).record(argThat { by == null })
        // the administrator is named as always, the mode changing nothing for a login
        val done = (open.record(operator, entrance, aMandate("CTL")) as MandateAnswer.Done).value
        verify(acts).record(argThat { act == "RECORDED" && mandateId == done.mandateId && by == operator.login })
    }

    @Test
    fun `PM-SEC-004 with sign-in switched off a mandate and the ends it brings are each an entry naming nobody`() {
        val open = MandateAdministration(store, policy, acts, clock, titled, " OFF ")
        val earlier = held("BM", "2024-05-10", "2026-05-10")
        whenever(store.ofEntrance(entrance)).thenReturn(listOf(earlier))
        whenever(store.end(earlier.id, from)).thenReturn(true)
        val done = (open.record(Asking(null, null), entrance, aMandate()) as MandateAnswer.Done).value
        assertThat(done.succeeded).containsExactly(earlier.id)
        verify(store).add(done.mandateId, entrance, "BM", maria, from, to, "Протокол № 3 от 10.05.2026", false)
        verify(acts).record(MandateAct("RECORDED", entrance, null, "PM-SEC-001", done.mandateId, "BM", maria, from, to, protocolRef = "Протокол № 3 от 10.05.2026", chair = false))
        verify(acts).record(MandateAct("ENDED", entrance, null, "PM-GOV-004", earlier.id, onDay = from, succeededBy = done.mandateId))
    }

    /** A mandate of the test's entrance as the table would hold it, open unless [ended]. */
    private fun held(body: String, begins: String, runsTo: String, ended: String? = null, at: UUID = entrance) =
        Mandate(UUID.randomUUID(), at, body, UUID.randomUUID(), LocalDate.parse(begins), LocalDate.parse(runsTo), ended?.let { LocalDate.parse(it) })

    @Test
    fun `PM-GOV-004 a new manager ends every open executive mandate before it, on its first day — each end on the record as the successor's doing`() {
        val oldManager = held("BM", "2024-05-10", "2026-05-10")
        val sittingMember = held("MB", "2025-05-10", "2027-05-10")                                // within its own dates: a sole manager replaces the board all the same
        val endedMeanwhile = held("MB", "2025-06-01", "2027-06-01")
        val alreadyEnded = held("BM", "2022-05-10", "2024-05-10", ended = "2024-05-10")
        val controller = held("CTL", "2025-05-10", "2027-05-10")
        val nextDoor = held("BM", "2024-05-10", "2026-05-10", at = UUID.randomUUID())
        whenever(store.ofEntrance(entrance)).thenReturn(listOf(alreadyEnded, oldManager, sittingMember, endedMeanwhile, controller, nextDoor))
        whenever(store.end(oldManager.id, from)).thenReturn(true)
        whenever(store.end(sittingMember.id, from)).thenReturn(true)
        whenever(store.end(endedMeanwhile.id, from)).thenReturn(false)                             // somebody ended it first: not ended twice
        val done = (administration.record(operator, entrance, aMandate("BM")) as MandateAnswer.Done).value
        assertThat(done.succeeded).containsExactly(oldManager.id, sittingMember.id)
        inOrder(store, acts) {
            verify(store).add(eq(done.mandateId), eq(entrance), eq("BM"), eq(maria), eq(from), eq(to), any(), eq(false), org.mockito.kotlin.isNull())
            verify(acts).record(argThat { act == "RECORDED" && mandateId == done.mandateId })
            verify(store).ofEntrance(entrance)
        }
        verify(acts).record(MandateAct("ENDED", entrance, operator.login!!, "PM-GOV-004", oldManager.id, onDay = from, succeededBy = done.mandateId))
        verify(acts).record(MandateAct("ENDED", entrance, operator.login!!, "PM-GOV-004", sittingMember.id, onDay = from, succeededBy = done.mandateId))
        verify(acts, never()).record(argThat { mandateId == endedMeanwhile.id })
        for (untouched in listOf(alreadyEnded, controller, nextDoor)) verify(store, never()).end(eq(untouched.id), any())
    }

    @Test
    fun `PM-GOV-004 recording a manager ends no firm's mandate — that is not this api's to end, in term or out of it`() {
        val firmInTerm = held("PMC", "2025-05-10", "2027-05-10")
        val firmRanOut = held("PMC", "2023-01-01", "2025-01-01")
        whenever(store.ofEntrance(entrance)).thenReturn(listOf(firmRanOut, firmInTerm))
        for (office in listOf("BM", "MB")) assertThat((administration.record(operator, entrance, aMandate(office)) as MandateAnswer.Done).value.succeeded).isEmpty()
        verify(store, never()).end(any(), any())
    }

    @Test
    fun `PM-GOV-007 recording a controller ends nobody — not the controller before them, whose end is a recorded one`() {
        val sitting = held("CTL", "2025-05-10", "2027-05-10")
        val ranOut = held("CTL", "2024-01-01", "2026-01-01")
        whenever(store.ofEntrance(entrance)).thenReturn(listOf(ranOut, sitting))
        assertThat((administration.record(operator, entrance, aMandate("CTL")) as MandateAnswer.Done).value.succeeded).isEmpty()
        verify(store, never()).end(any(), any())
    }

    @Test
    fun `PM-GOV-004 a new board member ends an earlier manager, and board members whose dates have run out — never a fellow member still in term`() {
        // the new member's first day is 2026-05-10
        val oldManager = held("BM", "2024-01-01", "2026-01-01")
        val ranOut = held("MB", "2024-05-10", "2026-05-10")                                       // runs up to the new member's first day, and not into it
        val inTerm = held("MB", "2025-03-01", "2027-03-01")
        val aDayLeft = held("MB", "2024-05-11", "2026-05-11")
        whenever(store.ofEntrance(entrance)).thenReturn(listOf(oldManager, ranOut, aDayLeft, inTerm))
        whenever(store.end(any(), eq(from))).thenReturn(true)
        val done = (administration.record(operator, entrance, aMandate("MB")) as MandateAnswer.Done).value
        assertThat(done.succeeded).containsExactly(oldManager.id, ranOut.id)
        for (fellow in listOf(inTerm, aDayLeft)) verify(store, never()).end(eq(fellow.id), any())
        for (office in listOf("CTL", "CSH")) assertThat((administration.record(operator, entrance, aMandate(office)) as MandateAnswer.Done).value.succeeded).isEmpty()
    }

    @Test
    fun `PM-GOV-004 the recording side and the reading side read 'successor' alike — on every day, a mandate the recorder ended and one it left alone hold exactly when the reader says`() {
        // An earlier mandate E (2024-01-01 → 2026-01-01) and a later one L recorded after it, for every pair of offices
        // and a spread of first days around E's last. Two rows of the table are then read on every day that matters:
        //  · as recorded — E stamped with L's first day where the recorder ended it;
        //  · as if nobody had stamped anything — the reader finding the successor by itself.
        // The two agree on every day, within E's dates as past them: the recorder ends exactly what the reader would. A
        // firm's mandate is the reader's alone to pass over — the recorder never stamps one, and it holds no role.
        val begins = LocalDate.parse("2024-01-01")
        val runsTo = LocalDate.parse("2026-01-01")
        var endedInTerm = 0; var endedPastTerm = 0; var leftAlone = 0
        for (earlierBody in listOf("BM", "MB", "CTL", "PMC")) for (laterBody in listOf("BM", "MB", "CTL")) for (gap in listOf(-300L, -1L, 0L, 1L, 90L)) {
            val unstamped = Mandate(UUID.randomUUID(), entrance, earlierBody, UUID.randomUUID(), begins, runsTo, null)
            val laterFrom = runsTo.plusDays(gap)
            org.mockito.Mockito.reset(store)
            whenever(store.ofEntrance(entrance)).thenReturn(listOf(unstamped))
            whenever(store.end(unstamped.id, laterFrom)).thenReturn(true)
            val done = (administration.record(operator, entrance, RecordMandate(laterBody, maria, laterFrom, laterFrom.plusYears(1), "Протокол")) as MandateAnswer.Done).value
            val later = Mandate(done.mandateId, entrance, laterBody, maria, laterFrom, laterFrom.plusYears(1), null)
            val ended = unstamped.id in done.succeeded
            val stamped = if (ended) unstamped.copy(succeededAt = laterFrom) else unstamped
            val case = "$earlierBody then $laterBody, ${gap}d from the earlier one's last day"
            // the recorder ends only a manager or a board member, and exactly the ones the one reading names
            assertThat(ended).describedAs(case).isEqualTo(earlierBody in listOf("BM", "MB") && later.succeeds(unstamped))
            for (day in listOf(laterFrom.minusDays(1), laterFrom, runsTo.minusDays(1), runsTo, maxOf(runsTo, laterFrom).plusDays(1), runsTo.plusYears(3))) {
                val asRecorded = stamped.inForceOn(day, listOf(stamped, later))
                val byTheReaderAlone = unstamped.inForceOn(day, listOf(unstamped, later))
                assertThat(asRecorded).describedAs("$case, on $day").isEqualTo(byTheReaderAlone)
                if (ended && !day.isBefore(laterFrom)) assertThat(asRecorded).describedAs("$case, on $day").isFalse()
                if (!later.succeeds(unstamped) && day.isBefore(runsTo)) assertThat(byTheReaderAlone).describedAs("$case, on $day: nobody took its place").isTrue()
            }
            if (ended && laterFrom.isBefore(runsTo)) endedInTerm++ else if (ended) endedPastTerm++ else leftAlone++
        }
        assertThat(listOf(endedInTerm, endedPastTerm, leftAlone)).allMatch { it > 0 }             // every kind of case was drawn
    }

    @Test
    fun `a mandate that is not recorded is not on the record as recorded — whatever it lacks, the administrator is told`() {
        val lacking = listOf(
            aMandate().copy(body = null), aMandate().copy(body = "KING"), aMandate().copy(partyId = null),
            aMandate().copy(validFrom = null), aMandate().copy(validTo = null), aMandate().copy(validTo = from), aMandate().copy(validTo = from.minusDays(1)),
            aMandate().copy(protocolRef = null), aMandate().copy(protocolRef = "  "), aMandate().copy(protocolRef = "\u0000\n"), aMandate().copy(protocolRef = "п".repeat(PROTOCOL_REF_MAX + 1)),
        )
        for (request in lacking) assertThatThrownBy { administration.record(operator, entrance, request) }.describedAs("$request").isInstanceOf(IllegalArgumentException::class.java)
        verifyNoInteractions(store, acts)
    }

    /** The term the law module has in force on a day, in years — asked of the law, so the test names no figure of its own. */
    private fun term(code: String, on: LocalDate) = zues.law.numberOn(code, on.toString()).toLong()

    @Test
    fun `PM-GOV-004 a board's or a manager's mandate runs no longer than the term in force on its first day — to the day`() {
        for (office in listOf("BM", "MB")) {
            val last = from.plusYears(term("MANDATE_TERM_YEARS", from))
            assertThat(administration.record(operator, entrance, aMandate(office).copy(validTo = last))).describedAs("$office to the day").isInstanceOf(MandateAnswer.Done::class.java)
            assertThatThrownBy { administration.record(operator, entrance, aMandate(office).copy(validTo = last.plusDays(1))) }.describedAs("$office a day over")
                .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-GOV-004")
        }
        verify(store, org.mockito.kotlin.times(2)).add(any(), any(), any(), any(), any(), any(), any(), any(), org.mockito.kotlin.anyOrNull())   // the two that fit, and neither that did not
    }

    @Test
    fun `PM-GOV-007 a controller's mandate runs no longer than the controller's term in force on its first day`() {
        val last = from.plusYears(term("CONTROL_TERM_YEARS", from))
        assertThat(administration.record(operator, entrance, aMandate("CTL").copy(validTo = last))).isInstanceOf(MandateAnswer.Done::class.java)
        assertThatThrownBy { administration.record(operator, entrance, aMandate("CTL").copy(validTo = last.plusDays(1))) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-GOV-007")
    }

    @Test
    fun `the cashier keeps the cap every mandate had — from a constant of its own, not yet confirmed, and a refusal cites no rule`() {
        val last = from.plusYears(term("CASHIER_TERM_YEARS", from))
        assertThat(administration.record(operator, entrance, aMandate("CSH").copy(validTo = last))).isInstanceOf(MandateAnswer.Done::class.java)
        assertThatThrownBy { administration.record(operator, entrance, aMandate("CSH").copy(validTo = last.plusDays(1))) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("not yet confirmed").hasMessageNotContaining("PM-")
        assertThat(zues.law.unverified().map { it.code }).contains("CASHIER_TERM_YEARS").doesNotContain("MANDATE_TERM_YEARS", "CONTROL_TERM_YEARS")
    }

    @Test
    fun `PM-SYS-002 the term is the one in force on the mandate's first day — a day the law has no term for is refused, whatever today is`() {
        // The law module's term is in force from a day; a mandate dated before it has no term to be judged by, and is
        // not recorded on today's. (Today, by the test's clock, is 2026 — a term is in force.)
        val beforeTheStatute = LocalDate.parse("2008-12-31")
        assertThatThrownBy { administration.record(operator, entrance, aMandate("BM").copy(validFrom = beforeTheStatute, validTo = beforeTheStatute.plusMonths(6))) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("no term").hasMessageContaining("2008-12-31")
        verify(store, never()).add(any(), any(), any(), any(), any(), any(), any(), any(), org.mockito.kotlin.anyOrNull())
    }

    @Test
    fun `PM-SEC-011 an end is recorded once, with its basis, on a day the mandate had begun and not in the future — a past day's answer is not moved afterwards`() {
        val mandate = UUID.randomUUID()
        val began = LocalDate.parse("2024-05-10")
        val today = LocalDate.parse("2026-06-01")                                                  // in Sofia; the clock's own day is 31 May
        whenever(store.find(entrance, mandate)).thenReturn(began to null)
        whenever(store.end(mandate, today)).thenReturn(true)
        assertThat(administration.end(operator, entrance, mandate, today, " Протокол № 4, оставка ")).isEqualTo(MandateAnswer.Done(MandateEnded(mandate, today)))
        verify(acts).record(MandateAct("ENDED", entrance, operator.login!!, "PM-SEC-001", mandate, onDay = today, protocolRef = "Протокол № 4, оставка"))

        whenever(store.find(entrance, mandate)).thenReturn(began to today)                         // now it has its end
        assertThatThrownBy { administration.end(operator, entrance, mandate, from, "Протокол") }.isInstanceOf(MandateAlreadyEnded::class.java)
        val another = UUID.randomUUID()
        whenever(store.find(entrance, another)).thenReturn(began to null)
        assertThatThrownBy { administration.end(operator, entrance, another, began.minusDays(1), "Протокол") }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { administration.end(operator, entrance, another, today.plusDays(1), "Протокол") }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("future")
        assertThatThrownBy { administration.end(operator, entrance, another, null, "Протокол") }.isInstanceOf(IllegalArgumentException::class.java)
        for (noBasis in listOf(null, " ", "\u0000", "п".repeat(PROTOCOL_REF_MAX + 1)))
            assertThatThrownBy { administration.end(operator, entrance, another, from, noBasis) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { administration.end(operator, entrance, UUID.randomUUID(), from, "Протокол") }.isInstanceOf(NoSuchElementException::class.java)   // not this entrance's
        whenever(store.end(another, from)).thenReturn(false)                                       // ended by somebody else between the look and the write
        assertThatThrownBy { administration.end(operator, entrance, another, from, "Протокол") }.isInstanceOf(MandateAlreadyEnded::class.java)
        verify(store, never()).end(eq(mandate), eq(from))
        verify(store, never()).end(eq(another), eq(today.plusDays(1)))
        verify(acts, never()).record(argThat { mandateId == another })
    }

    @Test
    fun `PM-GOV-004 a mandate is recorded after what it succeeds — a manager beside or behind another executive mandate, or a board member beside or behind a manager, is refused`() {
        whenever(store.beginsNoEarlier(entrance, listOf("BM", "MB"), from)).thenReturn(true)
        assertThatThrownBy { administration.record(operator, entrance, aMandate("BM")) }.isInstanceOf(MandateOutOfOrder::class.java)
        whenever(store.beginsNoEarlier(entrance, listOf("BM"), from)).thenReturn(true)
        assertThatThrownBy { administration.record(operator, entrance, aMandate("MB")) }.isInstanceOf(MandateOutOfOrder::class.java)
        verify(store, never()).add(any(), any(), any(), any(), any(), any(), any(), any(), org.mockito.kotlin.anyOrNull())
        verifyNoInteractions(acts)
        // a board member beside other members, and a controller or a cashier beside anybody, are not: the question is not asked of them
        whenever(store.beginsNoEarlier(entrance, listOf("BM"), from)).thenReturn(false)
        assertThat(administration.record(operator, entrance, aMandate("MB"))).isInstanceOf(MandateAnswer.Done::class.java)
        for (office in listOf("CTL", "CSH")) assertThat(administration.record(operator, entrance, aMandate(office))).isInstanceOf(MandateAnswer.Done::class.java)
        verify(store, never()).beginsNoEarlier(eq(entrance), eq(listOf("MB")), any())
    }

    @Test
    fun `who may record is decided as at today in Sofia, whatever the mandate's own dates`() {
        val asked = mutableListOf<LocalDate>()
        val dated = object : RoleSource {
            override fun held(who: Asking, entranceId: UUID, asAt: LocalDate): Set<Held> = emptySet()
            override fun administers(who: Asking, asAt: LocalDate) = (asAt == LocalDate.parse("2026-06-01")).also { asked += asAt }
        }
        val sofia = MandateAdministration(store, Policy(listOf(dated)), acts, clock, titled)
        assertThat(sofia.record(operator, entrance, aMandate("CTL").copy(validFrom = LocalDate.parse("2020-01-01"), validTo = LocalDate.parse("2021-01-01")))).isInstanceOf(MandateAnswer.Done::class.java)
        assertThat(asked).containsOnly(LocalDate.parse("2026-06-01"))
        // an allowance with no login to put on the record is a refusal
        val anyone = object : RoleSource {
            override fun held(who: Asking, entranceId: UUID, asAt: LocalDate): Set<Held> = emptySet()
            override fun administers(who: Asking, asAt: LocalDate) = true
        }
        assertThat(MandateAdministration(store, Policy(listOf(anyone)), acts, clock, titled).record(Asking(null, UUID.randomUUID()), entrance, aMandate())).isEqualTo(MandateAnswer.Refused("PM-SEC-001"))
    }

    private fun aChair(body: String = "MB") = aMandate(body).copy(chair = true)

    @Test
    fun `PM-FUND-004 a board member's mandate is recorded as the chair of the board — the mark stored, and its entry says so`() {
        val fellow = held("MB", "2025-05-10", "2027-05-10")                                         // an unmarked member in term: no chair to meet
        whenever(store.ofEntrance(entrance)).thenReturn(listOf(fellow))
        val done = (administration.record(operator, entrance, aChair()) as MandateAnswer.Done).value
        verify(store).add(done.mandateId, entrance, "MB", maria, from, to, "Протокол № 3 от 10.05.2026", true)
        verify(acts).record(MandateAct("RECORDED", entrance, operator.login!!, "PM-SEC-001", done.mandateId, "MB", maria, from, to, protocolRef = "Протокол № 3 от 10.05.2026", chair = true))
        // a member beside the chair is no chair, and needs none
        val member = (administration.record(operator, entrance, aMandate("MB").copy(chair = false)) as MandateAnswer.Done).value
        verify(store).add(member.mandateId, entrance, "MB", maria, from, to, "Протокол № 3 от 10.05.2026", false)
    }

    @Test
    fun `PM-FUND-004 only a board member's mandate is marked the chair — the manager's, a controller's or the cashier's is a 400, and nothing is stored`() {
        for (office in listOf("BM", "CTL", "CSH"))
            assertThatThrownBy { administration.record(operator, entrance, aChair(office)) }.describedAs(office)
                .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("board member")
        verify(store, never()).add(any(), any(), any(), any(), any(), any(), any(), any(), org.mockito.kotlin.anyOrNull())
        verifyNoInteractions(acts)
    }

    @Test
    fun `PM-FUND-004 one chair at a time — a chair whose days in force would meet another chair's is a 409, and nothing is stored or entered`() {
        val meeting = listOf(
            held("MB", "2025-05-10", "2027-05-10").copy(chair = true),                                // in term on the new one's first day
            held("MB", "2026-01-01", "2026-05-11").copy(chair = true),                                // its term outlasts the new one's first day, so nobody succeeds it
            held("MB", "2027-01-01", "2029-01-01").copy(chair = true),                                // begins later, inside the new one's term
            held("MB", "2026-05-10", "2028-05-10", ended = "2026-05-11").copy(chair = true),          // ended, but a day after the new one began
        )
        for (other in meeting) {
            whenever(store.ofEntrance(entrance)).thenReturn(listOf(other))
            assertThatThrownBy { administration.record(operator, entrance, aChair()) }.describedAs("$other").isInstanceOf(MandateChairTaken::class.java)
        }
        verify(store, never()).add(any(), any(), any(), any(), any(), any(), any(), any(), org.mockito.kotlin.anyOrNull())
        verifyNoInteractions(acts)
    }

    @Test
    fun `PM-FUND-004 a new chair follows one no longer in force — ended, over, or past its term and succeeded by the new one on its first day`() {
        val following = listOf(
            held("MB", "2024-05-10", "2027-05-10", ended = "2026-05-10").copy(chair = true),          // ended the day the new one begins
            held("CTL", "2024-05-10", "2027-05-10"),                                                  // no chair at all
            held("MB", "2026-06-01", "2028-06-01"),                                                   // a member, unmarked
            held("MB", "2024-05-10", "2026-05-10").copy(chair = true),                                // past term, continuing — until the new one succeeds it
        )
        for (other in following) {
            whenever(store.ofEntrance(entrance)).thenReturn(listOf(other))
            whenever(store.end(other.id, from)).thenReturn(true)
            assertThat(administration.record(operator, entrance, aChair())).describedAs("$other").isInstanceOf(MandateAnswer.Done::class.java)
        }
        verify(store, org.mockito.kotlin.times(following.size)).add(any(), eq(entrance), eq("MB"), eq(maria), eq(from), eq(to), any(), eq(true), org.mockito.kotlin.isNull())
        verify(store).end(following[3].id, from)                                                    // the outgoing chair ends as any member past term does
    }

    @Test
    fun `PM-SEC-004 a refused attempt to record the chair keeps the mark it was asked with`() {
        assertThat(administration.record(manager, entrance, aChair())).isEqualTo(MandateAnswer.Refused("PM-SEC-001"))
        verify(acts).record(MandateAct("RECORD_REFUSED", entrance, manager.login!!, "PM-SEC-001", body = "MB", partyId = maria, chair = true))
        verifyNoInteractions(store)
    }

    /** Only the parties in [holders] hold a title in the entrance, and only from [since] on; every question asked is kept. */
    private class Titles(private val holders: Set<UUID>, private val since: LocalDate) : TitleHolders {
        val asked = mutableListOf<Triple<UUID, UUID, LocalDate>>()
        override fun holdsTitle(entranceId: UUID, partyId: UUID, on: LocalDate): Boolean {
            asked += Triple(entranceId, partyId, on)
            return partyId in holders && !on.isBefore(since)
        }
    }

    @Test
    fun `PM-GOV-006 an occupant holding no title is refused a seat on the management board and on the control board — nothing stored, nothing recorded`() {
        val titles = Titles(emptySet(), from)
        val guarded = MandateAdministration(store, policy, acts, clock, titles)
        for (office in listOf("MB", "CTL")) {
            assertThatThrownBy { guarded.record(operator, entrance, aMandate(office)) }
                .describedAs(office).isInstanceOf(MandateHolderUntitled::class.java).hasMessageContaining("owners and users")
        }
        assertThat(titles.asked).containsExactly(Triple(entrance, maria, from), Triple(entrance, maria, from))   // in this entrance, on the first day
        verify(store, never()).add(any(), any(), any(), any(), any(), any(), any(), any(), org.mockito.kotlin.anyOrNull())
        verify(store, never()).end(any(), any())
        verifyNoInteractions(acts)
    }

    @Test
    fun `PM-GOV-006 a party holding a title on the mandate's first day sits on the board and on the control board`() {
        val guarded = MandateAdministration(store, policy, acts, clock, Titles(setOf(maria), from))
        for (office in listOf("MB", "CTL")) {
            val done = (guarded.record(operator, entrance, aMandate(office)) as MandateAnswer.Done).value
            verify(store).add(done.mandateId, entrance, office, maria, from, to, "Протокол № 3 от 10.05.2026", false)
        }
    }

    @Test
    fun `PM-GOV-006 a title that starts after the mandate's first day does not seat its holder`() {
        val guarded = MandateAdministration(store, policy, acts, clock, Titles(setOf(maria), from.plusDays(1)))
        assertThatThrownBy { guarded.record(operator, entrance, aMandate("MB")) }.isInstanceOf(MandateHolderUntitled::class.java)
        verify(store, never()).add(any(), any(), any(), any(), any(), any(), any(), any(), org.mockito.kotlin.anyOrNull())
    }

    @Test
    fun `PM-GOV-006 the sole manager and the cashier are no board — their titles are not asked`() {
        val titles = Titles(emptySet(), from)
        val guarded = MandateAdministration(store, policy, acts, clock, titles)
        for (office in listOf("BM", "CSH")) {
            val done = (guarded.record(operator, entrance, aMandate(office)) as MandateAnswer.Done).value
            verify(store).add(done.mandateId, entrance, office, maria, from, to, "Протокол № 3 от 10.05.2026", false)
        }
        assertThat(titles.asked).isEmpty()
    }

    /** The parties a board is elected from, as many as asked, each named once. */
    private fun parties(n: Int) = List(n) { UUID.randomUUID() }
    private fun aBoard(members: List<UUID>, chair: UUID? = null, on: LocalDate = from) =
        ElectBoard(members, chair, on, on.plusYears(2), "  Протокол № 4 от $on ")
    private fun nothingStored() {
        verify(store, never()).add(any(), any(), any(), any(), any(), any(), any(), any(), org.mockito.kotlin.anyOrNull())
        verify(acts, never()).record(argThat { act == "RECORDED" || act == "ENDED" })
    }

    @Test
    fun `PM-GOV-003 saving a 4-member board is rejected, and so is a board of 2 — nothing of either is stored or entered`() {
        for (n in listOf(4, 2, 6, 0, 1)) {
            assertThatThrownBy { administration.elect(operator, entrance, aBoard(parties(n))) }.describedAs("a board of $n")
                .isInstanceOf(BoardSizeUnlawful::class.java).hasMessageContaining("odd")
        }
        nothingStored()
    }

    @Test
    fun `PM-GOV-003 a board of 3 and a board of 5 are recorded — every member's mandate and its entry, the chair marked once`() {
        for (n in listOf(3, 5)) {
            val members = parties(n)
            val done = (administration.elect(operator, entrance, aBoard(members, chair = members[1])) as MandateAnswer.Done).value
            assertThat(done.mandateIds).hasSize(n).doesNotHaveDuplicates()
            members.forEachIndexed { i, member ->
                verify(store).add(done.mandateIds[i], entrance, "MB", member, from, from.plusYears(2), "Протокол № 4 от $from", i == 1)
                verify(acts).record(MandateAct("RECORDED", entrance, operator.login!!, "PM-SEC-001", done.mandateIds[i], "MB", member, from, from.plusYears(2), protocolRef = "Протокол № 4 от $from", chair = i == 1))
            }
        }
    }

    @Test
    fun `PM-GOV-003 the minimum is the law's in force on the board's first day — a dated change moves it`() {
        val raised = LocalDate.parse("2026-01-01")
        // a law that raises the minimum to 5 from 2026: everything else as the law module has it
        val law = { code: String, on: String -> if (code == "BOARD_MIN_MEMBERS" && on >= raised.toString()) 5.0 else zues.law.numberOn(code, on) }
        val dated = MandateAdministration(store, policy, acts, clock, titled, law)
        assertThatThrownBy { dated.elect(operator, entrance, aBoard(parties(3), on = raised)) }.isInstanceOf(BoardSizeUnlawful::class.java).hasMessageContaining("at least 5")
        nothingStored()
        assertThat(dated.elect(operator, entrance, aBoard(parties(3), on = raised.minusDays(1)))).isInstanceOf(MandateAnswer.Done::class.java)   // the day before, 3 is enough
        assertThat(dated.elect(operator, entrance, aBoard(parties(5), on = raised))).isInstanceOf(MandateAnswer.Done::class.java)
        // a day the law holds no minimum for is not judged on another day's
        val silent = MandateAdministration(store, policy, acts, clock, titled, { code: String, on: String -> if (code == "BOARD_MIN_MEMBERS") throw NoSuchElementException(code) else zues.law.numberOn(code, on) })
        assertThatThrownBy { silent.elect(operator, entrance, aBoard(parties(3))) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("no board minimum")
    }

    @Test
    fun `PM-GOV-003 one member holding no title refuses the whole board — nothing of it is stored`() {
        val members = parties(3)
        val titles = Titles(setOf(members[0], members[2]), from)
        val guarded = MandateAdministration(store, policy, acts, clock, titles)
        assertThatThrownBy { guarded.elect(operator, entrance, aBoard(members)) }.isInstanceOf(MandateHolderUntitled::class.java)
        nothingStored()
        assertThat(titles.asked.map { it.second }).contains(members[1])
    }

    @Test
    fun `PM-GOV-004 a board elected as one act ends what it succeeds on its first day — an earlier manager and a board whose dates ran out — each end entered once`() {
        val oldManager = held("BM", "2024-05-10", "2026-05-10")
        val oldMember = held("MB", "2024-05-10", "2026-05-10")
        whenever(store.ofEntrance(entrance)).thenReturn(listOf(oldManager, oldMember))
        whenever(store.end(any(), eq(from))).thenReturn(true)
        val done = (administration.elect(operator, entrance, aBoard(parties(3))) as MandateAnswer.Done).value
        assertThat(done.succeeded).containsExactly(oldManager.id, oldMember.id)
        for (earlier in listOf(oldManager, oldMember)) {
            verify(store).end(earlier.id, from)
            verify(acts).record(MandateAct("ENDED", entrance, operator.login!!, "PM-GOV-004", earlier.id, onDay = from, succeededBy = done.mandateIds[0]))
        }
    }

    @Test
    fun `PM-GOV-003 a board is elected by the administrator alone, from a whole protocol — anything lacking is said, and nothing stored`() {
        assertThat(administration.elect(manager, entrance, aBoard(parties(3)))).isEqualTo(MandateAnswer.Refused("PM-SEC-001"))
        verify(acts).record(MandateAct("RECORD_REFUSED", entrance, manager.login!!, "PM-SEC-001", body = "MB"))
        val three = parties(3)
        val lacking = listOf(
            ElectBoard(), aBoard(three).copy(members = null), aBoard(three).copy(members = listOf(three[0], null, three[2])),
            aBoard(listOf(three[0], three[1], three[0])), aBoard(three, chair = UUID.randomUUID()),
            aBoard(three).copy(validFrom = null), aBoard(three).copy(validTo = null), aBoard(three).copy(validTo = from),
            aBoard(three).copy(validTo = from.plusYears(term("MANDATE_TERM_YEARS", from)).plusDays(1)), aBoard(three).copy(protocolRef = " "),
        )
        for (request in lacking) assertThatThrownBy { administration.elect(operator, entrance, request) }.describedAs("$request").isInstanceOf(IllegalArgumentException::class.java)
        nothingStored()
    }

    @Test
    fun `PM-FUND-004 a board elected as one act stands beside no other chair, and behind no manager recorded from its first day on`() {
        whenever(store.beginsNoEarlier(entrance, listOf("BM"), from)).thenReturn(true)
        assertThatThrownBy { administration.elect(operator, entrance, aBoard(parties(3))) }.isInstanceOf(MandateOutOfOrder::class.java)
        whenever(store.beginsNoEarlier(entrance, listOf("BM"), from)).thenReturn(false)
        whenever(store.ofEntrance(entrance)).thenReturn(listOf(Mandate(UUID.randomUUID(), entrance, "MB", UUID.randomUUID(), from.minusYears(1), from.plusYears(1), null, chair = true)))
        val members = parties(3)
        assertThatThrownBy { administration.elect(operator, entrance, aBoard(members, chair = members[0])) }.isInstanceOf(MandateChairTaken::class.java)
        nothingStored()
    }

    private val decision = "Решение № 5 от ОС, протокол № 3 от 10.05.2026"

    @Test
    fun `PM-GOV-015 remuneration = 0 is a valid configured state, not a missing value — the GA's decision to pay nothing is stored with the mandate and its entry`() {
        val nothing = Remuneration(0, RemunerationPeriod.MONTH, decision)
        val paid = Remuneration(15_000, RemunerationPeriod.YEAR, decision)
        for ((office, set) in listOf("CTL" to nothing, "CSH" to paid, "MB" to nothing, "BM" to paid)) {
            val asked = aMandate(office).copy(remuneration = SetRemuneration(set.amountMinor, set.period, "  ${set.decisionRef}\n"))
            val done = (administration.record(operator, entrance, asked) as MandateAnswer.Done).value
            verify(store).add(done.mandateId, entrance, office, maria, from, to, "Протокол № 3 от 10.05.2026", false, set)
            verify(acts).record(MandateAct("RECORDED", entrance, operator.login!!, "PM-SEC-001", done.mandateId, office, maria, from, to, protocolRef = "Протокол № 3 от 10.05.2026", chair = false, remuneration = set))
        }
        // none given is "not set": nothing stored for it, and it is not a 0
        val unset = (administration.record(operator, entrance, aMandate("CTL")) as MandateAnswer.Done).value
        verify(store).add(unset.mandateId, entrance, "CTL", maria, from, to, "Протокол № 3 от 10.05.2026", false, null)
    }

    @Test
    fun `PM-GOV-015 a remuneration without its amount, its period or the GA decision that set it, or below 0, is refused — nothing stored or entered`() {
        val lacking = listOf(
            SetRemuneration(null, RemunerationPeriod.MONTH, decision) to "amount",
            SetRemuneration(-1, RemunerationPeriod.MONTH, decision) to "0 or more",
            SetRemuneration(0, null, decision) to "period",
            SetRemuneration(0, RemunerationPeriod.MONTH, null) to "GA decision",
            SetRemuneration(0, RemunerationPeriod.MONTH, " \u0000 ") to "GA decision",
            SetRemuneration(0, RemunerationPeriod.MONTH, "x".repeat(PROTOCOL_REF_MAX + 1)) to "GA decision",
        )
        for ((given, said) in lacking) {
            assertThatThrownBy { administration.record(operator, entrance, aMandate("CTL").copy(remuneration = given)) }.describedAs("$given")
                .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining(said)
            assertThatThrownBy { administration.elect(operator, entrance, aBoard(parties(3)).copy(remuneration = given)) }.describedAs("board, $given")
                .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining(said)
        }
        nothingStored()
    }

    @Test
    fun `PM-GOV-015 a board elected as one act carries the remuneration the GA set, on every member's mandate and entry`() {
        val members = parties(3)
        val set = Remuneration(0, RemunerationPeriod.MONTH, decision)
        val done = (administration.elect(operator, entrance, aBoard(members).copy(remuneration = SetRemuneration(0, RemunerationPeriod.MONTH, decision))) as MandateAnswer.Done).value
        members.forEachIndexed { i, member ->
            verify(store).add(done.mandateIds[i], entrance, "MB", member, from, from.plusYears(2), "Протокол № 4 от $from", false, set)
            verify(acts).record(argThat { act == "RECORDED" && mandateId == done.mandateIds[i] && remuneration == set })
        }
    }

    @Test
    fun `PM-GOV-015 a refused caller is told nothing of what the remuneration lacks`() {
        assertThat(administration.record(manager, entrance, aMandate("CTL").copy(remuneration = SetRemuneration()))).isEqualTo(MandateAnswer.Refused("PM-SEC-001"))
        verifyNoInteractions(store)
    }
}
