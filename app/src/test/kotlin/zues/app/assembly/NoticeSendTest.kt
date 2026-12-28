package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.app.registry.HeldOn
import zues.app.registry.Holding
import zues.app.registry.Holdings
import zues.app.registry.Resident
import zues.app.policy.Asking
import zues.app.registry.TitleRole
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * The notice's electronic sends beside its posting act: repositories mocked, the clock fixed, the assembly "table" one
 * variable — so what a send did to the assembly is what the last save left there.
 */
class NoticeSendTest {

    private val now = Instant.parse("2026-10-09T09:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val entranceId = UUID.randomUUID()
    private val convenor = UUID.randomUUID()
    private val owner = UUID.randomUUID()
    private val by = Actor(convenor, "https://id.example.test/realms/domuvai", "login-convenor")

    private var stored: Assembly? = null
    private var saves = 0
    private val items = mutableListOf<AgendaItem>()
    private val acts = mutableListOf<NoticePosting>()
    private val sent = mutableListOf<NoticeSend>()
    private val kept = mutableListOf<VoteRequestKeyRow>()

    private val aggregates: JdbcAggregateTemplate = mock {
        on { insert(any<Any>()) } doAnswer {
            when (val row = it.arguments[0]) {
                is Assembly -> stored = row
                is AgendaItem -> items += row
                is NoticePosting -> acts += row
                is NoticeSend -> sent += row
                is VoteRequestKeyRow -> kept += row
            }
            it.arguments[0]
        }
    }
    private val assemblies: AssemblyRepository = mock {
        on { lock(any(), any()) } doAnswer { stored }
        on { findById(any<UUID>()) } doAnswer { Optional.ofNullable(stored) }
        on { save(any<Assembly>()) } doAnswer { saves++; (it.arguments[0] as Assembly).also { saved -> stored = saved } }
    }
    private val agenda: AgendaItemRepository = mock { on { findByAssemblyIdOrderByOrdinal(any()) } doAnswer { items.toList() } }
    private val postings: NoticePostingRepository = mock {
        on { findById(any<UUID>()) } doAnswer { inv -> Optional.ofNullable(acts.find { it.id == inv.arguments[0] }) }
        on { findByAssemblyIdOrderByPostedAtAscIdAsc(any()) } doAnswer { inv -> acts.filter { it.assemblyId == inv.arguments[0] }.sortedBy { it.postedAt } }
    }
    private val sends: NoticeSendRepository = mock {
        on { findByRequestKeyId(any()) } doAnswer { inv -> sent.find { it.requestKeyId == inv.arguments[0] } }
        on { findByNoticePostingIdOrderBySentAtAscIdAsc(any()) } doAnswer { inv -> sent.filter { it.noticePostingId == inv.arguments[0] }.sortedBy { it.sentAt } }
        on { findByProtocolPostingIdOrderBySentAtAscIdAsc(any()) } doAnswer { inv -> sent.filter { it.protocolPostingId == inv.arguments[0] }.sortedBy { it.sentAt } }
    }
    private var protocol: ProtocolPosting? = null
    private val protocols: ProtocolPostingRepository = mock { on { findByAssemblyId(any()) } doAnswer { inv -> protocol?.takeIf { it.assemblyId == inv.arguments[0] } } }
    private val keyRows: VoteRequestKeyRepository = mock {
        on { findByEntranceIdAndIdempotencyKey(any(), any()) } doAnswer { inv -> kept.find { it.entranceId == inv.arguments[0] && it.idempotencyKey == inv.arguments[1] } }
    }
    private val book = object : Holdings {
        override fun inForce(entranceId: UUID, on: LocalDate, role: TitleRole) =
            HeldOn(if (role == TitleRole.OWN) listOf(Holding(owner, UUID.randomUUID(), "OWN", "1", "10", "10", "DECLARED")) else emptyList(), emptyList())
        override fun residents(entranceId: UUID, on: LocalDate): List<Resident> = emptyList()
    }

    private val convening = AssemblyService(aggregates, assemblies, agenda, LawMajorities(), clock, { "GA" }, RowsOnAggregates(aggregates))
    private val notices = NoticeService(aggregates, assemblies, agenda, RowsOnAggregates(aggregates), book, clock)
    private val electronic = NoticeSends(mock(), assemblies, postings, sends, aggregates, VoteRequestKeys(keyRows, aggregates, clock), clock, protocols, mock(), mock(), mock())
    private val reader = Asking(null, UUID.randomUUID())

    private fun convened(): Assembly = convening.convene(
        entranceId, Convene(convenor, "BM", Instant.parse("2026-10-20T16:00:00Z"), "фоайето на вх. А", "IN_PERSON"), by,
    ).also { convening.addAgendaItem(entranceId, it.id, "Отчет на управителя", "GENERAL") }

    private fun send(assembly: Assembly, channel: String = "EMAIL", at: Instant = now, key: String = UUID.randomUUID().toString(), notice: String? = null) =
        electronic.recordAs(by, entranceId, assembly.id, key, RecordNoticeSendRequest(channel, at, 12, notice))

    private fun protocolPosted(assembly: Assembly, on: LocalDate) {
        protocol = ProtocolPosting(UUID.randomUUID(), entranceId, assembly.id, on, convenor, by.loginIssuer, by.loginSubject, now, UUID.randomUUID(), "таблото във входа")
    }

    @Test
    fun `PM-GA-008 sending email alone leaves the assembly in DRAFT - only the posting act moves it, and a send after it moves nothing`() {
        val assembly = convened()
        for (channel in listOf("EMAIL", "PORTAL", "SMS")) {
            assertThatThrownBy { send(assembly, channel) }.isInstanceOf(IllegalStateException::class.java).hasMessageContaining("PM-GA-008")
        }
        assertThat(sent).isEmpty()
        assertThat(kept).isEmpty()                                          // a refused send keeps no key either
        assertThat(stored!!.status).isEqualTo("DRAFT")

        notices.recordPosting(entranceId, assembly.id, by, now, owner, "3f".repeat(32))
        assertThat(stored!!.status).isEqualTo("NOTICED")                    // the posting act alone is the transition
        val savesAfterPosting = saves
        val email = send(assembly)
        assertThat(email.noticePostingId).isEqualTo(acts.single().id)
        assertThat(saves).isEqualTo(savesAfterPosting)                      // the send never saved the assembly
        assertThat(stored!!.status).isEqualTo("NOTICED")
    }

    @Test
    fun `PM-SYS-007 physical posting remains a first-class, recorded action - the sends are evidence beside it`() {
        val assembly = convened()
        assertThat(electronic.delivery(stored!!)).isNull()                  // nothing delivered before the posting act
        notices.recordPosting(entranceId, assembly.id, by, now, owner, "3f".repeat(32))

        assertThatThrownBy { send(assembly, at = now.minusSeconds(60)) }    // a send before the posting stood instead of it
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("PM-GA-008")
        assertThatThrownBy { send(assembly, at = now.plusSeconds(1)) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { send(assembly, channel = "PUSH") }.isInstanceOf(IllegalArgumentException::class.java)

        val sms = send(assembly, "SMS", key = "k-1")
        assertThat(send(assembly, "SMS", key = "k-1")).isEqualTo(sms)        // the same request again stores nothing more
        assertThatThrownBy { send(assembly, "PORTAL", key = "k-1") }.isInstanceOf(IdempotencyKeyReused::class.java)
        send(assembly, "PORTAL")

        val (posting, beside) = electronic.delivery(stored!!)!!
        assertThat(posting.id).isEqualTo(stored!!.noticePostingId)          // the posting act is the delivery
        assertThat(beside.map { it.channel }).containsExactly("SMS", "PORTAL")
        assertThat(beside.map { it.recordedBy }.distinct()).containsExactly(convenor)

        // an item added after posting voids the notice: the assembly is a draft again, and a send has nothing to go beside
        convening.addAgendaItem(entranceId, assembly.id, "Ремонт на покрива", "GENERAL")
        assertThat(stored!!.status).isEqualTo("DRAFT")
        assertThatThrownBy { send(assembly) }.isInstanceOf(IllegalStateException::class.java)
        assertThat(electronic.delivery(stored!!)).isNull()
    }

    @Test
    fun `PM-SYS-007 the protocol's posting is the delivery of its decisions - a send goes only beside it, from its day`() {
        val assembly = convened()
        notices.recordPosting(entranceId, assembly.id, by, now, owner, "3f".repeat(32))
        assertThatThrownBy { send(assembly, notice = "PROTOCOL") }           // no posting act of the protocol: nothing to go beside
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("PM-SYS-007")
        assertThat(sent).isEmpty()

        protocolPosted(assembly, LocalDate.parse("2026-10-09"))
        assertThatThrownBy { send(assembly, at = Instant.parse("2026-10-08T20:59:59Z"), notice = "PROTOCOL") }   // 8 Oct in Sofia
            .isInstanceOf(IllegalStateException::class.java).hasMessageContaining("PM-SYS-007")
        assertThatThrownBy { send(assembly, notice = "MINUTES") }.isInstanceOf(IllegalArgumentException::class.java)
        val statusBefore = stored!!.status
        val savesBefore = saves
        val early = send(assembly, at = Instant.parse("2026-10-08T21:00:00Z"), notice = "PROTOCOL", key = "p-1")   // 9 Oct in Sofia
        assertThat(early.noticeKind).isEqualTo("PROTOCOL")
        assertThat(early.protocolPostingId).isEqualTo(protocol!!.id)
        assertThat(early.noticePostingId).isNull()
        assertThat(send(assembly, at = Instant.parse("2026-10-08T21:00:00Z"), notice = "PROTOCOL", key = "p-1")).isEqualTo(early)
        assertThatThrownBy { send(assembly, at = Instant.parse("2026-10-08T21:00:00Z"), key = "p-1") }   // the same key for the notice is another request
            .isInstanceOf(IdempotencyKeyReused::class.java)
        assertThat(saves).isEqualTo(savesBefore)                             // a send moves nothing
        assertThat(stored!!.status).isEqualTo(statusBefore)
    }

    @Test
    fun `PM-PMC-018 every notice has a delivery record - the send history lists each posting act with its sends, a voided notice too`() {
        val assembly = convened()
        assertThat(electronic.history(reader, entranceId, assembly.id)).isEmpty()
        notices.recordPosting(entranceId, assembly.id, by, now, owner, "3f".repeat(32))
        send(assembly, "EMAIL")
        convening.addAgendaItem(entranceId, assembly.id, "Ремонт на покрива", "GENERAL")   // voids the first notice
        notices.recordPosting(entranceId, assembly.id, by, now, owner, "4e".repeat(32))
        send(assembly, "SMS")
        protocolPosted(assembly, LocalDate.parse("2026-10-09"))
        send(assembly, "PORTAL", notice = "PROTOCOL")

        val history = electronic.history(reader, entranceId, assembly.id)
        assertThat(history.map { it.notice }).containsExactly("NOTICE", "NOTICE", "PROTOCOL")
        assertThat(history.map { it.postingId }).containsExactly(acts[0].id, acts[1].id, protocol!!.id)
        assertThat(history.map { it.inForce }).containsExactly(false, true, true)   // the voided notice keeps its record
        assertThat(history.map { r -> r.electronicSends.map { it.channel } }).containsExactly(listOf("EMAIL"), listOf("SMS"), listOf("PORTAL"))
        assertThat(history.last().place).isEqualTo("таблото във входа")
        assertThat(history.first().postedOn).isEqualTo(LocalDate.parse("2026-10-09"))
        assertThatThrownBy { electronic.history(reader, UUID.randomUUID(), assembly.id) }.isInstanceOf(NoSuchElementException::class.java)
    }
}
