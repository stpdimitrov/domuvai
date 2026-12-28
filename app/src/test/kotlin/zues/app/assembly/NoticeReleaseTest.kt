package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.springframework.context.ApplicationEventPublisher
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Role
import zues.app.policy.RoleSource
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/** The release of an agent-drafted notice (ADR-016 §2.4): the real policy and guard, repositories mocked, no database. */
class NoticeReleaseTest {
    private val issuer = "https://id.example.test/realms/domuvai"
    private val entranceId = UUID.randomUUID()
    private val manager = UUID.randomUUID()
    private val owner = UUID.randomUUID()
    private val occupant = UUID.randomUUID()
    private val roles = mapOf(manager to Role.BM, owner to Role.OWN, occupant to Role.OCC)
    private val clock = Clock.fixed(Instant.parse("2026-12-27T09:00:00Z"), ZoneOffset.UTC)
    private val policy = Policy(listOf(RoleSource { who, e, _ -> if (e == entranceId) setOfNotNull(roles[who.party]?.let { Held(it, e) }) else emptySet() }))
    private val acting = Acting(policy, mock(), clock)

    private val assembly = Assembly(
        UUID.randomUUID(), entranceId, manager, "BM", Instant.parse("2027-01-15T16:30:00Z"), "фоайето на вх. А", "IN_PERSON", "DRAFT", false, null,
        convenedLoginIssuer = "https://id.example.test/realms/domuvai", convenedLoginSubject = "login-convenor",
    )
    private val items = listOf(AgendaItem(UUID.randomUUID(), entranceId, assembly.id, 1, "Отчет на управителя", "GENERAL", "GA"))
    private val good = "ПОКАНА\nУправителят свиква общо събрание на 15.01.2027 от 18:30 ч. във фоайето на вх. А.\nДневен ред:\n1. Отчет на управителя"

    private val assemblies: AssemblyRepository = mock {
        on { findById(any<UUID>()) } doAnswer { Optional.of(assembly) }
        on { lock(any(), any()) } doAnswer { assembly }
    }
    private val agenda: AgendaItemRepository = mock { on { findByAssemblyIdOrderByOrdinal(any()) } doAnswer { items } }
    private val aggregates: JdbcAggregateTemplate = mock { on { insert(any<Any>()) } doAnswer { it.arguments[0] } }
    private val releases: NoticeReleaseRepository = mock()
    private val events: ApplicationEventPublisher = mock()
    private val drafts = mutableMapOf<UUID, NoticeDraft>()
    private val cites = mutableMapOf<UUID, UUID>()   // draft → the assembly its grounding cites
    private val proposals = object : NoticeDrafts {
        override fun find(proposalId: UUID) = drafts[proposalId]
        override fun citing(entranceId: UUID, sourceId: UUID) = drafts.values.filter { it.entranceId == entranceId && cites[it.id] == sourceId }
    }
    private val acts = AssemblyActs(acting, assemblies, mock(), mock(), mock(), mock(), mock(), mock(), mock())
    private val service = NoticeReleases(acts, assemblies, agenda, RowsOnAggregates(aggregates), proposals, releases, events, clock)

    private fun who(party: UUID) = Asking(Login(issuer, "login-$party"), party)

    private fun proposal(text: String) = NoticeDraft(
        UUID.randomUUID(), entranceId, NOTICE_KIND, "DRAFT_NOTICE", text, sha256Of(text), """{"rules":["PM-GA-004"],"sources":[]}""", "ab".repeat(32), "1.9", "engine-test", clock.instant(),
    ).also { drafts[it.id] = it; cites[it.id] = assembly.id }

    @Test
    fun `PM-AI-002 a manager releases a valid draft - the release names who, when, the office and the exact content`() {
        val draft = proposal(good)
        assertThat(service.draft(who(manager), entranceId, assembly.id, draft.id).content).isEqualTo(good)   // offered on the release screen
        val release = service.release(who(manager), entranceId, assembly.id, ReleaseNoticeRequest(draft.id))
        assertThat(release.releasedBy).isEqualTo(manager)
        assertThat(release.loginSubject).isEqualTo("login-$manager")
        assertThat(release.roleHeld).isEqualTo("BM")
        assertThat(release.releasedAt).isEqualTo(clock.instant())
        assertThat(release.content).isEqualTo(good)
        assertThat(release.contentHash).isEqualTo(draft.contentHash).isEqualTo(release.proposedHash)
        assertThat(release.basisHash).isEqualTo(draft.basisHash)
        assertThat(release.states(assembly, items, release.statedAgenda)).isTrue()                                             // what it states, as the records stood
        assertThat(release.statedAgenda).isEqualTo("1. Отчет на управителя")
        verify(aggregates).insert(release)
        val raised = argumentCaptor<NoticeReleased>().also { verify(events).publishEvent(it.capture()) }.firstValue
        assertThat(raised.proposalId).isEqualTo(draft.id)
        assertThat(raised.contentHash).isEqualTo(release.contentHash)
        assertThat(raised.releasedByIssuer).isEqualTo(release.loginIssuer)
        assertThat(raised.releasedBySubject).isEqualTo("login-$manager")   // PM-AI-007: who released, for the agent's evidence
    }

    @Test
    fun `PM-SEC-010 the release event carries the hashes as stored, keyed, never the texts' plain SHA-256`() {
        val keyed: JdbcAggregateTemplate = mock {
            on { insert(any<Any>()) } doAnswer { (it.arguments[0] as NoticeRelease).copy(proposedHash = "ab".repeat(32), contentHash = "cd".repeat(32), hashKeyed = true) }
        }
        val draft = proposal(good)
        NoticeReleases(acts, assemblies, agenda, RowsOnAggregates(keyed), proposals, releases, events, clock)
            .release(who(manager), entranceId, assembly.id, ReleaseNoticeRequest(draft.id))
        val raised = argumentCaptor<NoticeReleased>().also { verify(events).publishEvent(it.capture()) }.firstValue
        assertThat(listOf(raised.proposedHash, raised.contentHash, raised.hashKeyed)).containsExactly("ab".repeat(32), "cd".repeat(32), true)
        assertThat(raised.contentHash).isNotEqualTo(sha256Of(good))
    }

    @Test
    fun `PM-AI-007 a NoticeReleased published before the keying, with no hashKeyed, still reads - unkeyed`() {
        // as the outbox kept it before SEC10-27: the event's own fields, camelCase, no hashKeyed
        val old = """{"releaseId":"${UUID.randomUUID()}","entranceId":"$entranceId","assemblyId":"${assembly.id}","proposalId":"${UUID.randomUUID()}",
            "proposedHash":"${sha256Of(good)}","contentHash":"${sha256Of(good)}","releasedAt":"2027-01-04T09:15:00Z",
            "releasedByIssuer":"$issuer","releasedBySubject":"login-x"}"""
        val read = org.springframework.http.converter.json.Jackson2ObjectMapperBuilder.json().build<com.fasterxml.jackson.databind.ObjectMapper>()
            .readValue(old, NoticeReleased::class.java)
        assertThat(read.hashKeyed).isFalse()
        assertThat(read.contentHash).isEqualTo(sha256Of(good)).isEqualTo(read.proposedHash)
    }

    @Test
    fun `PM-AI-002 an edited release keeps both hashes - the content released is the edited text`() {
        val draft = proposal(good)
        val edited = "$good\n2. Разни"
        val release = service.release(who(manager), entranceId, assembly.id, ReleaseNoticeRequest(draft.id, edited))
        assertThat(release.content).isEqualTo(edited)
        assertThat(release.contentHash).isEqualTo(sha256Of(edited)).isNotEqualTo(release.proposedHash)
        assertThat(release.proposedHash).isEqualTo(draft.contentHash)
    }

    @Test
    fun `PM-AI-010 a draft lacking a mandatory field is never offered nor released - the reason is named in Bulgarian`() {
        val noHour = proposal(good.replace("18:30", "вечерта").replace("1. Отчет на управителя", ""))
        assertThatThrownBy { service.draft(who(manager), entranceId, assembly.id, noHour.id) }
            .isInstanceOfSatisfying(NoticeDraftIncomplete::class.java) {
                assertThat(it.missing).containsExactly("часът на събранието (18:30)", "точка 1 от дневния ред (Отчет на управителя)")
            }
        assertThatThrownBy { service.release(who(manager), entranceId, assembly.id, ReleaseNoticeRequest(noHour.id)) }
            .isInstanceOf(NoticeDraftIncomplete::class.java)
        verify(aggregates, never()).insert(any<Any>())
    }

    @Test
    fun `PM-AI-010 a draft not in Bulgarian, or naming no convenor, is not a notice - and an item counts only as its own line`() {
        val inPassing = proposal(good.replace("\n1. Отчет на управителя", " след Отчет на управителя"))
        assertThat(lacks(inPassing)).containsExactly("точка 1 от дневния ред (Отчет на управителя)")
        val english = proposal("NOTICE: the manager calls a meeting on 15.01.2027 at 18:30, фоайето на вх. А. Agenda:\n1. Отчет на управителя")
        assertThat(lacks(english)).containsExactly("кой свиква събранието", "текст на български език")
        val nobody = proposal(good.replace("Управителят свиква", "Свиква се"))
        assertThat(lacks(nobody)).containsExactly("кой свиква събранието")
        val wrongDay = proposal(good.replace("15.01.2027", "16.01.2027"))
        assertThat(lacks(wrongDay)).containsExactly("датата на събранието (15.01.2027)")
    }

    @Test
    fun `PM-AI-002 an occupant or an owner cannot release a draft - the policy refuses before the draft is read`() {
        val draft = proposal(good)
        listOf(occupant, owner).forEach { party ->
            assertThatThrownBy { service.release(who(party), entranceId, assembly.id, ReleaseNoticeRequest(draft.id)) }.isInstanceOf(ActRefused::class.java)
            assertThatThrownBy { service.draft(who(party), entranceId, assembly.id, draft.id) }.isInstanceOf(ActRefused::class.java)
        }
        verify(aggregates, never()).insert(any<Any>())
    }

    @Test
    fun `PM-AI-002 another kind of draft, or one already released, is not released as this notice`() {
        val answer = proposal(good).copy(id = UUID.randomUUID(), targetKind = "assembly.minutes").also { drafts[it.id] = it }
        assertThatThrownBy { service.release(who(manager), entranceId, assembly.id, ReleaseNoticeRequest(answer.id)) }.isInstanceOf(IllegalArgumentException::class.java)
        val draft = proposal(good)
        org.mockito.kotlin.whenever(releases.existsByProposalId(draft.id)).thenReturn(true)
        assertThatThrownBy { service.release(who(manager), entranceId, assembly.id, ReleaseNoticeRequest(draft.id)) }.isInstanceOf(IllegalStateException::class.java)
        verify(aggregates, never()).insert(any<Any>())
    }

    @Test
    fun `PM-GA-004 the released notice is posted as any other - a change to the assembly since the release voids the released text`() {
        val release = service.release(who(manager), entranceId, assembly.id, ReleaseNoticeRequest(proposal(good).id))
        val moved = assembly.copy(place = "двора")
        assertThat(noticeLacks(release.content!!, assembly, items)).isEmpty()
        assertThat(noticeLacks(release.content!!, moved, items)).containsExactly("мястото на събранието (двора)")
    }

    @Test
    fun `PM-AI-002 the drafts are listed with each release's actor, time and content hash`() {
        val older = proposal(good).copy(proposedAt = clock.instant().minusSeconds(60)).also { drafts[it.id] = it }
        val newer = proposal(good)
        val release = service.release(who(manager), entranceId, assembly.id, ReleaseNoticeRequest(older.id, "$good\n2. Разни"))
        org.mockito.kotlin.whenever(releases.findByAssemblyId(assembly.id)).thenReturn(listOf(release))
        cites.remove(older.id)   // released for this assembly, so listed though it cites no record of it
        proposal(good).also { cites[it.id] = UUID.randomUUID() }   // another assembly's draft
        val listed = service.drafts(who(manager), entranceId, assembly.id)
        assertThat(listed.map { it.proposalId }).containsExactly(newer.id, older.id)
        assertThat(listed[0].release).isNull()
        assertThat(listed[0].passedValidation).isTrue()
        val shown = listed[1].release!!
        assertThat(shown.id).isEqualTo(release.id)
        assertThat(shown.releasedBy).isEqualTo(manager)
        assertThat(shown.releasedAt).isEqualTo(clock.instant())
        assertThat(shown.contentHash).isEqualTo(sha256Of("$good\n2. Разни"))
    }

    @Test
    fun `PM-AI-010 a draft that failed validation is listed as not releasable`() {
        val noHour = proposal(good.replace("18:30", "вечерта"))
        val listed = service.drafts(who(manager), entranceId, assembly.id).single()
        assertThat(listed.proposalId).isEqualTo(noHour.id)
        assertThat(listed.passedValidation).isFalse()
        assertThat(listed.missing).containsExactly("часът на събранието (18:30)")
        assertThat(listed.release).isNull()
    }

    @Test
    fun `another entrance cannot list them`() {
        proposal(good)
        assertThatThrownBy { service.drafts(who(manager), UUID.randomUUID(), assembly.id) }.isInstanceOf(ActRefused::class.java)
        assertThatThrownBy { service.drafts(who(owner), entranceId, assembly.id) }.isInstanceOf(ActRefused::class.java)
    }

    private fun lacks(p: NoticeDraft): List<String> =
        try { service.draft(who(manager), entranceId, assembly.id, p.id); emptyList() } catch (e: NoticeDraftIncomplete) { e.missing }
}
