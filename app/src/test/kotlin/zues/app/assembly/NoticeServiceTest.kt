package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.law.constantOn
import zues.app.registry.HeldOn
import zues.app.registry.Holding
import zues.app.registry.Holdings
import zues.app.registry.Resident
import zues.app.registry.TitleRole
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * The notice: the period, the posting act, and what voids it — repositories mocked, the clock fixed.
 * The assembly "table" is one variable, so a sequence of calls sees what the last one saved.
 */
class NoticeServiceTest {

    private val now = Instant.parse("2026-10-09T09:00:00Z")                 // Friday 9 October 2026, noon in Sofia
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val entranceId = UUID.randomUUID()
    private val convenor = UUID.randomUUID()
    private val owner = UUID.randomUUID()
    private val photo = "3f".repeat(32)

    private var stored: Assembly? = null
    private val items = mutableListOf<AgendaItem>()
    private val acts = mutableListOf<NoticePosting>()

    private val aggregates: JdbcAggregateTemplate = mock {
        on { insert(any<Any>()) } doAnswer {
            when (val row = it.arguments[0]) {
                is Assembly -> stored = row
                is AgendaItem -> items += row
                is NoticePosting -> acts += row
            }
            it.arguments[0]
        }
    }
    private val assemblies: AssemblyRepository = mock {
        on { lock(any(), any()) } doAnswer { stored }
        on { findById(any<UUID>()) } doAnswer { java.util.Optional.ofNullable(stored) }
        on { save(any<Assembly>()) } doAnswer { (it.arguments[0] as Assembly).also { saved -> stored = saved } }
    }
    private val agenda: AgendaItemRepository = mock { on { findByAssemblyIdOrderByOrdinal(any()) } doAnswer { items.toList() } }
    private val by = Actor(convenor, "https://id.example.test/realms/domuvai", "login-convenor")

    /** The registry's port, as the test says it: who owns in the entrance, and from which day. */
    private val owners = mutableMapOf(owner to LocalDate.parse("2026-01-01"))
    private val book = object : Holdings {
        override fun inForce(entranceId: UUID, on: LocalDate, role: TitleRole) = HeldOn(
            if (role == TitleRole.OWN) owners.filterValues { !on.isBefore(it) }.keys.map { Holding(it, UUID.randomUUID(), "OWN", "1", "10", "10", "DECLARED") } else emptyList(),
            emptyList(),
        )
        override fun residents(entranceId: UUID, on: LocalDate): List<Resident> = emptyList()
    }

    private val convening = AssemblyService(aggregates, assemblies, agenda, LawMajorities(), clock, { "GA" }, RowsOnAggregates(aggregates))
    private val notices = NoticeService(aggregates, assemblies, agenda, RowsOnAggregates(aggregates), book, clock)

    private fun convened(meets: String, urgent: Boolean = false, withItem: Boolean = true): Assembly {
        val assembly = convening.convene(
            entranceId, Convene(convenor, "BM", Instant.parse(meets), "фоайето на вх. А", "IN_PERSON", urgent, if (urgent) "спукана тръба" else null),
            by,
        )
        if (withItem) convening.addAgendaItem(entranceId, assembly.id, "Отчет на управителя", "GENERAL")
        return assembly
    }

    private fun post(assembly: Assembly, postedAt: String, coSignatory: UUID = owner, hash: String = photo) =
        notices.recordPosting(entranceId, assembly.id, by, Instant.parse(postedAt), coSignatory, hash)

    @Test
    fun `PM-GA-004 scheduling an assembly 7 days out is blocked, and on the eighth day after posting it is allowed`() {
        assertThat(constantOn("GA_NOTICE_EARLIEST_DAY", "2026-10-09").let { listOf(it.value, it.verified) }).containsExactly("8", false)
        assertThatThrownBy { convened("2026-10-16T16:00:00Z") }                      // Friday 16th: 7 days after the 9th
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-GA-004").hasMessageContaining("2026-10-17")
        assertThat(stored).isNull()
        assertThat(convened("2026-10-17T05:00:00Z").status).isEqualTo("DRAFT")       // Saturday 17th, at any hour: whole days, and a weekend is no bar
    }

    @Test
    fun `PM-GA-004 the days are Sofia days - a meeting late on the 16th in UTC is on the 17th in Sofia`() {
        assertThat(convened("2026-10-16T21:30:00Z").status).isEqualTo("DRAFT")       // 00:30 on the 17th in Sofia
    }

    @Test
    fun `PM-GA-004 the day of posting is a Sofia day too - late on the 8th in UTC is already the 9th`() {
        val lateOnThe8th = Clock.fixed(Instant.parse("2026-10-08T21:30:00Z"), ZoneOffset.UTC)          // 00:30 on the 9th in Sofia
        val service = AssemblyService(aggregates, assemblies, agenda, LawMajorities(), lateOnThe8th, { "GA" }, RowsOnAggregates(aggregates))
        fun meeting(at: String) = Convene(convenor, "BM", Instant.parse(at), "фоайето", "IN_PERSON")
        assertThatThrownBy { service.convene(entranceId, meeting("2026-10-16T10:00:00Z"), by) }             // 8 days from the 8th, 7 from the 9th
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-GA-004")
        assertThat(service.convene(entranceId, meeting("2026-10-17T10:00:00Z"), by).status).isEqualTo("DRAFT")
    }

    @Test
    fun `PM-GA-004 a posting act 7 days before the meeting is refused, and 8 days before records the act with its photograph`() {
        val assembly = convened("2026-10-20T16:00:00Z")
        assertThatThrownBy { notices.recordPosting(entranceId, assembly.id, by, now.plusSeconds(1), owner, photo) }
            .isInstanceOf(IllegalArgumentException::class.java)                      // a posting still to come is not an act
        stored = stored!!.copy(scheduledAt = Instant.parse("2026-10-16T16:00:00Z")) // as if the meeting were 7 days from the posting
        assertThatThrownBy { post(assembly, "2026-10-09T09:00:00Z") }
            .isInstanceOf(NoticeTooLate::class.java).hasMessageContaining("PM-GA-004")
        assertThat(acts).isEmpty()
        assertThat(stored!!.status).isEqualTo("DRAFT")

        stored = stored!!.copy(scheduledAt = Instant.parse("2026-10-17T16:00:00Z"))
        val act = post(assembly, "2026-10-09T09:00:00Z")
        assertThat(act.photoHash).isEqualTo(photo)
        assertThat(act.postedAt).isEqualTo(now)
        assertThat(act.recordedAt).isEqualTo(now)
        assertThat(stored!!.status).isEqualTo("NOTICED")
        assertThat(stored!!.noticePostedAt).isEqualTo(act.postedAt)
        assertThat(stored!!.noticePostingId).isEqualTo(act.id)
    }

    @Test
    fun `PM-GA-004 PM-SYS-005 an ordinary assembly is not scheduled or moved onto an official holiday - a weekend is allowed, an urgent one is not barred`() {
        assertThatThrownBy { convened("2026-12-24T16:00:00Z") }                      // Бъдни вечер
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-GA-004").hasMessageContaining("Бъдни вечер")
        assertThatThrownBy { convened("2026-12-31T22:30:00Z") }                      // 00:30 on 1 January in Sofia: Нова година
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("2027-01-01")
        assertThat(stored).isNull()
        val assembly = convened("2026-12-27T16:00:00Z")                              // a Sunday
        assertThatThrownBy { convening.reschedule(entranceId, assembly.id, Instant.parse("2026-12-25T16:00:00Z"), "двора") }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("Рождество Христово")
        assertThat(stored!!.scheduledAt).isEqualTo(Instant.parse("2026-12-27T16:00:00Z"))
        stored = stored!!.copy(scheduledAt = Instant.parse("2026-12-26T16:00:00Z"))   // as if scheduled before the bar was built
        assertThatThrownBy { post(assembly, "2026-10-09T09:00:00Z") }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-GA-004")
        assertThat(acts).isEmpty()
        val urgentClock = Clock.fixed(Instant.parse("2026-12-23T09:00:00Z"), ZoneOffset.UTC)
        val urgent = AssemblyService(aggregates, assemblies, agenda, LawMajorities(), urgentClock, { "GA" }, RowsOnAggregates(aggregates)).convene(
            entranceId, Convene(convenor, "BM", Instant.parse("2026-12-24T16:00:00Z"), "фоайето", "IN_PERSON", true, "спукана тръба"), by,
        )
        assertThat(urgent.status).isEqualTo("DRAFT")
    }

    @Test
    fun `PM-GA-004 PM-SYS-005 an ordinary assembly is not held on Easter Monday or on a substitute rest day - an urgent one is not barred`() {
        val easterMonday = Instant.parse("2027-05-03T15:00:00Z")                     // 18:00 in Sofia, Велики понеделник
        assertThat(holidayBar(easterMonday, urgent = false)).contains("PM-GA-004").contains("Велики понеделник")
        val substitute = Instant.parse("2026-12-28T16:00:00Z")                       // Monday, standing in for Saturday 26 December
        assertThat(holidayBar(substitute, urgent = false)).contains("PM-GA-004").contains("2026-12-26")
        assertThat(holidayBar(easterMonday, urgent = true)).isNull()
        assertThat(holidayBar(substitute, urgent = true)).isNull()
        assertThat(holidayBar(Instant.parse("2026-12-29T16:00:00Z"), urgent = false)).isNull()   // Tuesday: a working day
    }

    @Test
    fun `PM-GA-004 the photograph is required as a SHA-256`() {
        val assembly = convened("2026-10-20T16:00:00Z")
        for (bad in listOf("", "photo.jpg", "3F".repeat(32), "3f".repeat(31))) {
            assertThatThrownBy { post(assembly, "2026-10-09T09:00:00Z", hash = bad) }.isInstanceOf(IllegalArgumentException::class.java)
        }
        assertThat(stored!!.status).isEqualTo("DRAFT")
    }

    @Test
    fun `PM-GA-005 an urgent assembly may meet the configured hours after posting, and not a minute sooner`() {
        val hours = constantOn("GA_URGENT_NOTICE_HOURS", "2026-10-09")
        assertThat(hours.verified).isFalse()                                         // TODO(legal): PM-GA-005
        val exactly = now.plusSeconds(hours.value.toLong() * 3600)                   // not-legal: seconds in an hour
        assertThatThrownBy { convened(exactly.minusSeconds(60).toString(), urgent = true) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-GA-005")
        val assembly = convened(exactly.toString(), urgent = true)

        stored = stored!!.copy(scheduledAt = exactly.minusSeconds(60))                // a minute short of the hours, from the posting
        assertThatThrownBy { post(assembly, now.toString()) }.isInstanceOf(NoticeTooLate::class.java).hasMessageContaining("PM-GA-005")
        assertThat(stored!!.status).isEqualTo("DRAFT")
        stored = stored!!.copy(scheduledAt = exactly)
        post(assembly, now.toString())
        assertThat(stored!!.status).isEqualTo("NOTICED")
    }

    @Test
    fun `PM-GA-005 the shorter period is for an urgent assembly only`() {
        val hours = constantOn("GA_URGENT_NOTICE_HOURS", "2026-10-09").value.toLong()
        assertThatThrownBy { convened(now.plusSeconds(hours * 3600).toString(), urgent = false) }   // not-legal: seconds in an hour
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-GA-004")
    }

    @Test
    fun `PM-GA-007 an assembly is a draft until the posting act is recorded, signed by the convenor and one owner`() {
        val assembly = convened("2026-10-20T16:00:00Z")
        assertThat(stored!!.status).isEqualTo("DRAFT")
        assertThat(stored!!.noticePostedAt).isNull()

        assertThatThrownBy { post(assembly, "2026-10-09T09:00:00Z", coSignatory = convenor) }     // the convenor alone is one signature
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-GA-007")
        assertThat(stored!!.status).isEqualTo("DRAFT")

        // "one owner": a stranger, and somebody who becomes an owner only tomorrow, do not co-sign
        assertThatThrownBy { post(assembly, "2026-10-09T09:00:00Z", coSignatory = UUID.randomUUID()) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-GA-007")
        val buyer = UUID.randomUUID().also { owners[it] = LocalDate.parse("2026-10-10") }
        assertThatThrownBy { post(assembly, "2026-10-09T09:00:00Z", coSignatory = buyer) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("owner in the entrance on the day of posting")
        assertThat(stored!!.status).isEqualTo("DRAFT")
        assertThat(acts).isEmpty()

        val act = post(assembly, "2026-10-09T09:00:00Z")
        assertThat(act.convenorPartyId).isEqualTo(convenor)                          // whoever signed as the convenor — here, the one who convened
        assertThat(act.loginSubject).isEqualTo("login-convenor")                     // the sign-in that recorded it
        assertThat(act.coSignatoryPartyId).isEqualTo(owner)
        assertThat(stored!!.status).isEqualTo("NOTICED")

        assertThatThrownBy { post(assembly, "2026-10-09T09:00:00Z") }.isInstanceOf(IllegalStateException::class.java)   // posted once
        assertThat(acts).hasSize(1)
    }

    @Test
    fun `PM-GA-006 the act keeps the date, hour, place and full agenda the notice stated, and an empty agenda cannot be noticed`() {
        val empty = convened("2026-10-20T16:00:00Z", withItem = false)
        assertThatThrownBy { post(empty, "2026-10-09T09:00:00Z") }.isInstanceOf(IllegalStateException::class.java).hasMessageContaining("PM-GA-006")
        verify(assemblies, never()).save(any<Assembly>())

        convening.addAgendaItem(entranceId, empty.id, "Отчет на управителя", "GENERAL")
        convening.addAgendaItem(entranceId, empty.id, "Избор на управител", "GENERAL")
        val act = post(empty, "2026-10-09T09:00:00Z")
        assertThat(act.statedScheduledAt).isEqualTo(Instant.parse("2026-10-20T16:00:00Z"))
        assertThat(act.statedPlace).isEqualTo("фоайето на вх. А")
        assertThat(act.statedAgenda).isEqualTo("1. Отчет на управителя\n2. Избор на управител")
    }

    @Test
    fun `PM-GA-026 the posting act keeps the agenda exactly as the protocol renders it from the same items`() {
        val assembly = convened("2026-10-20T16:00:00Z")
        convening.addAgendaItem(entranceId, assembly.id, "Ремонт на покрива", "GENERAL")
        val act = post(assembly, "2026-10-09T09:00:00Z")
        val papers = renderDocuments(act.statedScheduledAt, MinutesContent(1, "2026-10-20", act.statedPlace, null, emptyList(), items.map { MinutesItem(it, null) }, scheduledAt = act.statedScheduledAt), null)
        assertThat(act.statedAgenda).isEqualTo(agendaText(items))
        assertThat(papers.notice).endsWith("Дневен ред:\n${act.statedAgenda}")
        assertThat(papers.protocol).contains("Дневен ред:\n${act.statedAgenda}\nПрисъствали:")
    }

    @Test
    fun `PM-GA-006 adding an agenda item after the notice is posted forces a new notice with a new 7-day clock`() {
        val assembly = convened("2026-10-20T16:00:00Z")
        post(assembly, "2026-10-09T09:00:00Z")

        val aMinuteLater = AssemblyService(aggregates, assemblies, agenda, LawMajorities(), Clock.fixed(now.plusSeconds(60), ZoneOffset.UTC), { "GA" }, RowsOnAggregates(aggregates))
        val added = aMinuteLater.addAgendaItem(entranceId, assembly.id, "Ремонт на покрива", "GENERAL")
        assertThat(added.noticeVoided).isTrue()
        assertThat(stored!!.status).isEqualTo("DRAFT")
        assertThat(stored!!.noticePostedAt).isNull()

        // the first posting stated an agenda without the new item: its time cannot be given again
        assertThatThrownBy { post(assembly, "2026-10-09T09:00:00Z") }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-GA-006")
            .also { assertThat(stored!!.status).isEqualTo("DRAFT") }

        // the new clock: the meeting is on the 20th, so a notice posted on the 14th is 6 days — too late; the first act does not count
        val laterClock = Clock.fixed(Instant.parse("2026-10-14T09:00:00Z"), ZoneOffset.UTC)
        val later = NoticeService(aggregates, assemblies, agenda, RowsOnAggregates(aggregates), book, laterClock)
        assertThatThrownBy { later.recordPosting(entranceId, assembly.id, by, Instant.parse("2026-10-14T08:00:00Z"), owner, photo) }
            .isInstanceOf(NoticeTooLate::class.java)
        assertThat(stored!!.status).isEqualTo("DRAFT")

        // moved to the 22nd, the new notice is in time, and its act states the agenda with the added item
        AssemblyService(aggregates, assemblies, agenda, LawMajorities(), laterClock, { "GA" }, RowsOnAggregates(aggregates))
            .reschedule(entranceId, assembly.id, Instant.parse("2026-10-22T16:00:00Z"), "фоайето на вх. А")
        assertThatThrownBy { later.recordPosting(entranceId, assembly.id, by, Instant.parse("2026-10-14T08:00:00Z"), owner, photo) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-GA-006")     // posted before the meeting was moved
        val second = later.recordPosting(entranceId, assembly.id, by, Instant.parse("2026-10-14T09:00:00Z"), owner, photo)
        assertThat(second.statedAgenda).isEqualTo("1. Отчет на управителя\n2. Ремонт на покрива")
        assertThat(stored!!.status).isEqualTo("NOTICED")
        assertThat(acts).hasSize(2)                                                  // the voided notice keeps its act
    }

    @Test
    fun `PM-GA-006 moving the date, the hour or the place voids a posted notice, and an item added to a draft voids nothing`() {
        val assembly = convened("2026-10-20T16:00:00Z")
        assertThat(convening.addAgendaItem(entranceId, assembly.id, "Разни", "GENERAL").noticeVoided).isFalse()
        post(assembly, "2026-10-09T09:00:00Z")

        val moved = convening.reschedule(entranceId, assembly.id, Instant.parse("2026-10-20T17:00:00Z"), "двора")
        assertThat(moved.status).isEqualTo("DRAFT")
        assertThat(moved.noticePostedAt).isNull()
        assertThat(moved.place).isEqualTo("двора")

        post(assembly, "2026-10-09T09:00:00Z")
        assertThat(convening.reschedule(entranceId, assembly.id, moved.scheduledAt, " двора ").status).isEqualTo("NOTICED")   // nothing moved: the notice stands

        assertThatThrownBy { convening.reschedule(entranceId, assembly.id, Instant.parse("2026-10-15T16:00:00Z"), "двора") }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-GA-004")
    }

    @Test
    fun `PM-GA-007 a successor in the office signs the act as the convenor - it names them and their sign-in, and they do not co-sign with themselves`() {
        val assembly = convened("2026-10-20T16:00:00Z")
        val successor = Actor(UUID.randomUUID(), "https://id.example.test/realms/domuvai", "login-successor")
        owners[successor.party] = LocalDate.parse("2026-01-01")                       // an owner too: only signing twice is in the way
        assertThatThrownBy { notices.recordPosting(entranceId, assembly.id, successor, now, successor.party, photo) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-GA-007")
        val act = notices.recordPosting(entranceId, assembly.id, successor, now, owner, photo)
        assertThat(act.convenorPartyId).isEqualTo(successor.party)
        assertThat(act.loginSubject).isEqualTo("login-successor")
        assertThat(stored!!.status).isEqualTo("NOTICED")
        assertThat(stored!!.convenedBy).isEqualTo(convenor)                           // who convened does not change
    }

    private fun releaseOf(assembly: Assembly, statedAgenda: String = agendaText(items)): NoticeRelease {
        val text = "Управителят свиква общо събрание на 20.10.2026 от 19:00 ч., фоайето на вх. А.\n1. Отчет на управителя"
        return NoticeRelease(UUID.randomUUID(), entranceId, assembly.id, UUID.randomUUID(), sha256Of(text), text, sha256Of(text), convenor,
            by.loginIssuer, by.loginSubject, "BM", now, assembly.scheduledAt, assembly.place, statedAgenda, "{}", "ab".repeat(32), "1.9", "engine-test")
    }

    private fun released(vararg r: NoticeRelease) =
        whenever(aggregates.findAll(any<org.springframework.data.relational.core.query.Query>(), eq(NoticeRelease::class.java))).thenReturn(r.toList())

    @Test
    fun `PM-AI-002 a released agent draft is posted as the ordinary notice - the act carries its release, and one not of this assembly is refused`() {
        val assembly = convened("2026-10-20T16:00:00Z")
        val release = releaseOf(assembly)
        released(release, releaseOf(assembly).copy(assemblyId = UUID.randomUUID()).also { foreign = it.id })
        assertThatThrownBy { notices.recordPosting(entranceId, assembly.id, by, now, owner, photo, UUID.randomUUID()) }.isInstanceOf(NoSuchElementException::class.java)
        val act = notices.recordPosting(entranceId, assembly.id, by, now, owner, photo, release.id)
        assertThat(act.noticeReleaseId).isEqualTo(release.id)
        assertThat(act.proposalId).isEqualTo(release.proposalId)
        assertThat(stored!!.status).isEqualTo("NOTICED")
    }
    private var foreign: UUID? = null

    @Test
    fun `PM-AI-002 a release that does not hold the content its hash is of is not posted`() {
        val assembly = convened("2026-10-20T16:00:00Z")
        val release = releaseOf(assembly).copy(contentHash = "00".repeat(32))
        released(release)
        assertThatThrownBy { notices.recordPosting(entranceId, assembly.id, by, now, owner, photo, release.id) }
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("does not hold the content")
        assertThat(acts).isEmpty()
        assertThat(stored!!.status).isEqualTo("DRAFT")
    }

    @Test
    fun `PM-AI-002 origin is not the caller's to declare - with a release of this notice in force, a posting that names none is refused`() {
        val assembly = convened("2026-10-20T16:00:00Z")
        released(releaseOf(assembly))
        assertThatThrownBy { notices.recordPosting(entranceId, assembly.id, by, now, owner, photo) }
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("names that release")
        assertThat(stored!!.status).isEqualTo("DRAFT")
    }

    @Test
    fun `PM-GA-006 an agenda item taken off or a change since the release voids it - it is not posted, and a person's own notice may be`() {
        val assembly = convened("2026-10-20T16:00:00Z")
        convening.addAgendaItem(entranceId, assembly.id, "Разни", "GENERAL")
        val release = releaseOf(assembly)                                   // released with two items
        released(release)
        items.removeAt(items.lastIndex)                                     // the item taken off the agenda ("Разни")
        assertThatThrownBy { notices.recordPosting(entranceId, assembly.id, by, now, owner, photo, release.id) }
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("another meeting")
        val changed = releaseOf(assembly).copy(statedPlace = "двора")       // released for another place
        released(release, changed)
        assertThatThrownBy { notices.recordPosting(entranceId, assembly.id, by, now, owner, photo, changed.id) }.hasMessageContaining("another meeting")
        assertThat(notices.recordPosting(entranceId, assembly.id, by, now, owner, photo).noticeReleaseId).isNull()   // neither states it: binds nothing
    }
}
