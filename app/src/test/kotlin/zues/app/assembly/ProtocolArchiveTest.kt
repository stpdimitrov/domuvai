package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.app.policy.Action
import zues.app.policy.Asking
import zues.app.policy.Decision
import zues.kernel.KeyDecision
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/** Where a sitting protocol's paper original is kept: recorded with history, and flagged missing while there is none. */
class ProtocolArchiveTest {
    private val entrance = UUID.randomUUID()
    private val id = UUID.randomUUID()
    private val at = Instant.parse("2026-12-01T09:00:00Z")
    private val who = Asking(null, UUID.randomUUID())
    private val stored = mutableListOf<ProtocolArchive>()
    private var met = true

    private val reads: AssemblyReads = mock()
    private val acting: Acting = mock { on { actor(any(), any(), any()) } doReturn Actor(who.party!!, "realm", "login") }
    private val assembly = Assembly(id, entrance, who.party!!, "BM", at, "фоайето", "HYBRID", "OPEN", false, null)
    private val assemblies: AssemblyRepository = mock {
        on { lock(id, entrance) } doReturn assembly
        on { findById(id) } doReturn Optional.of(assembly)
    }
    private val sittings: SittingRepository = mock {
        on { findByAssemblyIdOrderBySessionNo(id) } doAnswer {
            listOf(Sitting(UUID.randomUUID(), entrance, id, 1, at, BigDecimal("51"), met, at, LocalDate.parse("2026-12-01"), BigDecimal("51"), "c", true, "b", "h", "v", "e", who.party!!, "r", "s"))
        }
    }
    private val records: ProtocolArchiveRepository = mock {
        on { findByAssemblyIdOrderByRecordedAtAscIdAsc(id) } doAnswer { stored.toList() }
        on { findByRequestKeyId(any()) } doAnswer { c -> stored.firstOrNull { it.requestKeyId == c.arguments[0] } }
    }
    private val aggregates: JdbcAggregateTemplate = mock {
        on { insert(any<ProtocolArchive>()) } doAnswer { c -> (c.arguments[0] as ProtocolArchive).also { stored += it } }
        on { insert(any<ProtocolArchiveRead>()) } doAnswer { it.arguments[0] as ProtocolArchiveRead }
    }
    private val keys: VoteRequestKeys = mock {
        on { decide(any(), any(), any(), any()) } doReturn KeyDecision.Apply
        on { keep(any(), any(), any(), any()) } doAnswer { UUID.randomUUID() }
    }
    private val service = ProtocolArchiveService(reads, acting, assemblies, sittings, records, aggregates, keys, Clock.fixed(at, ZoneOffset.UTC), RowsOnAggregates(aggregates))

    private fun allowed(allowed: Boolean) = whenever(reads.decided(entrance, who, Action.READ_MANDATES)).thenReturn(Decision(allowed, "PM-SEC-001", null, 1))

    @Test
    fun `PM-GA-022 the protocol records its physical archive location - a move adds a record and keeps the history, none is flagged`() {
        allowed(true)
        assertThat(service.read(who, entrance, id)).isEqualTo(ProtocolArchiveView(id, true, null, emptyList()))
        service.record(who, entrance, id, "k1", " шкаф 3, офиса на УС ", "И. Петрова")
        service.record(who, entrance, id, "k2", "архив, мазе", "Г. Иванов")
        val read = service.read(who, entrance, id)
        assertThat(read.missing).isFalse()
        assertThat(read.history.map { it.location }).containsExactly("шкаф 3, офиса на УС", "архив, мазе")
        assertThat(read.current).isEqualTo(read.history.last())
    }

    @Test
    fun `PM-DOC-007 location and custodian are mandatory, and a replay records nothing more`() {
        for ((location, custodian) in listOf(null to "x", "  " to "x", "shelf" to null, "shelf" to "")) {
            assertThatThrownBy { service.record(who, entrance, id, "k", location, custodian) }.isInstanceOf(ArchiveNotNamed::class.java).hasMessageContaining("PM-DOC-007")
        }
        assertThat(stored).isEmpty()
        val first = service.record(who, entrance, id, "k", "shelf", "keeper")
        whenever(keys.decide(any(), any(), any(), any())).thenReturn(KeyDecision.Replay(stored.single().requestKeyId.toString()))
        assertThat(service.record(who, entrance, id, "k", "shelf", "keeper")).isEqualTo(first)
        assertThat(stored).hasSize(1)
    }

    @Test
    fun `PM-GA-022 an assembly none of whose sittings opened has no protocol to keep`() {
        met = false
        assertThatThrownBy { service.record(who, entrance, id, "k", "shelf", "keeper") }.isInstanceOf(IllegalStateException::class.java)
        assertThatThrownBy { service.read(who, entrance, id) }.isInstanceOf(NoSuchElementException::class.java)
    }

    @Test
    fun `PM-SEC-004 the custodian's name goes only to a reader of the offices, and each read that serves it is entered`() {
        service.record(who, entrance, id, "k", "shelf", "keeper")
        allowed(false)
        assertThat(service.read(who, entrance, id).current!!.custodian).isNull()
        verify(aggregates, never()).insert(any<ProtocolArchiveRead>())
        allowed(true)
        assertThat(service.read(who, entrance, id).current!!.custodian).isEqualTo("keeper")
        verify(aggregates).insert(any<ProtocolArchiveRead>())
    }
}
