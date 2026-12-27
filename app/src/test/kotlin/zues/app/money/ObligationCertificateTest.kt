package zues.app.money

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Role
import zues.app.policy.RoleSource
import zues.app.registry.UnitForCharging
import zues.app.registry.Units
import zues.law.CATALOGUE_VERSION
import zues.law.ENGINE_VERSION
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/**
 * Certificates of outstanding obligations (PM-DEBT-007): the figure frozen at issue, the issue logged, issued by the manager
 * or the board only. No database — the table, its append-only rules and the log are in `ObligationCertificateIT`.
 */
class ObligationCertificateTest {

    private val entranceId = UUID.randomUUID()
    private val unitId = UUID.randomUUID()
    private val manager = Asking(Login("https://id.example.test", "manager"), UUID.randomUUID())
    // 2026-09-09T22:30Z is already 10 September in Sofia (PM-SYS-004)
    private val clock = Clock.fixed(Instant.parse("2026-09-09T22:30:00Z"), ZoneOffset.UTC)

    private val ledger = mutableListOf<PostingRow>()
    private val postings: PostingRepository = mock {
        on { findByUnitIdAndAccount(any(), any()) } doReturn emptyList()
    }
    private val stored = mutableListOf<ObligationCertificateRow>()
    private val certificates: ObligationCertificateRepository = mock {
        on { findById(any()) } doReturn Optional.empty()
    }
    private val inserted = mutableListOf<Any>()
    private val aggregates: JdbcAggregateTemplate = mock {
        on { insert(any<Any>()) } doAnswer { inserted += it.arguments[0]; it.arguments[0] }
    }
    private val units: Units = mock {
        on { forEntrance(any(), any()) } doReturn listOf(UnitForCharging(unitId, "ап. 1", "100.0000", false))
    }
    private val service = ObligationCertificateService(certificates, ArrearsService(postings) { 30L }, units, aggregates, mock(), clock)

    private fun posted(date: String, amountMinor: Long) {
        ledger += PostingRow(UUID.randomUUID(), entranceId, UUID.randomUUID(), Ledger.RECEIVABLE, unitId, amountMinor, "EUR", LocalDate.parse(date), null)
        whenever(postings.findByUnitIdAndAccount(unitId, Ledger.RECEIVABLE)).thenReturn(ledger.toList())
    }

    private fun issue(key: String): ObligationCertificateView {
        val view = service.issue(entranceId, unitId, key, manager, "PM-DEBT-007")
        stored += inserted.filterIsInstance<ObligationCertificateRow>().last()
        whenever(certificates.findByUnitId(unitId)).thenReturn(stored.toList())
        return view
    }

    @Test
    fun `PM-DEBT-007 the figure is frozen at issue — a later posting never changes an issued certificate`() {
        posted("2026-08-01", 12_000)
        val issued = issue("c-1")
        assertThat(issued.issuedOn).isEqualTo("2026-09-10")
        assertThat(issued.totalMinor to issued.netMinor).isEqualTo(12_000L to 12_000L)
        assertThat(issued.issuedBy).isEqualTo(manager.party)
        assertThat(stored.single().lawVersion to stored.single().engineVersion).isEqualTo(CATALOGUE_VERSION to ENGINE_VERSION)
        assertThat(stored.single().basisHash).isEqualTo(BasisJson.hash(stored.single().basis.json))

        posted("2026-09-10", -12_000)             // paid in full the same day, after the issue
        posted("2026-09-01", 3_000)               // and a charge back-dated before it
        val read = service.list(entranceId, unitId, manager, "PM-DEBT-007").single()
        assertThat(read.totalMinor to read.netMinor).isEqualTo(12_000L to 12_000L)
        assertThat(read.basisHash).isEqualTo(issued.basisHash)
        val later = issue("c-2")                  // a new certificate reads the debt as it now stands
        assertThat(later.totalMinor).isEqualTo(3_000L)
        assertThat(stored.first().totalMinor).isEqualTo(12_000L)
    }

    @Test
    fun `PM-DEBT-007 certificate generation is logged — who issued it, which certificate, by which rule`() {
        posted("2026-08-01", 12_000)
        issue("c-1")
        val logged = inserted.filterIsInstance<ObligationCertificateLogRow>()
        assertThat(logged.map { it.act to it.certificateId }).containsExactly(CertificateAct.ISSUE.name to stored.single().id)
        assertThat(logged.single().actor to logged.single().loginSubject).isEqualTo(manager.party to "manager")
        assertThat(logged.single().ruleId).isEqualTo("PM-DEBT-007")
    }

    @Test
    fun `PM-DEBT-007 a retried request issues one certificate, and a key used for another unit is refused`() {
        posted("2026-08-01", 12_000)
        val first = issue("c-1")
        whenever(certificates.findByEntranceIdAndIdempotencyKey(entranceId, "c-1")).thenReturn(stored.single())
        assertThat(service.issue(entranceId, unitId, "c-1", manager, "PM-DEBT-007").certificateId).isEqualTo(first.certificateId)
        assertThrows<IdempotencyKeyReused> { service.issue(entranceId, UUID.randomUUID(), "c-1", manager, "PM-DEBT-007") }
        assertThrows<NoSuchElementException> { service.issue(entranceId, UUID.randomUUID(), "c-2", manager, "PM-DEBT-007") }
        assertThat(inserted.filterIsInstance<ObligationCertificateRow>()).hasSize(1)
        assertThat(inserted.filterIsInstance<ObligationCertificateLogRow>().map { it.act }).containsExactly("ISSUE", "READ")   // the retry served it again
    }

    @Test
    fun `PM-DEBT-007 the manager and the board issue it — not the controller nor the unit's owner — and the owner reads their own`() {
        val held = mutableMapOf<UUID, Set<Held>>()
        val policy = Policy(listOf(RoleSource { who, e, _ -> held[who.party].orEmpty().filter { it.entranceId == e }.toSet() }))
        whenever(units.entranceOf(unitId)).thenReturn(entranceId)
        val access = MoneyAccess(policy, units, clock, mock())
        fun person(role: Role) = Asking(Login("https://id.example.test", "$role"), UUID.randomUUID()).also { held[it.party!!] = setOf(Held(role, entranceId, setOf(unitId))) }

        for (office in listOf(Role.BM, Role.MB)) assertThat(access.certifier(entranceId, person(office))).isEqualTo("PM-SEC-001")
        for (other in listOf(Role.CTL, Role.OWN, Role.CSH)) {
            assertThatThrownBy { access.certifier(entranceId, person(other)) }
                .isInstanceOfSatisfying(MoneyWriteForbidden::class.java) { assertThat(it.ruleId).isEqualTo("PM-DEBT-007") }
        }
        assertThat(access.certificateReader(unitId, person(Role.OWN))).isEqualTo("PM-SEC-002")
        assertThat(access.certificateReader(unitId, person(Role.CTL))).isEqualTo("PM-GOV-008")
        for (other in listOf(Role.USR, Role.OCC))                                 // the occupant reads the unit's charges, not who its certificates name
            assertThatThrownBy { access.certificateReader(unitId, person(other)) }.describedAs("$other").isInstanceOf(MoneyReadForbidden::class.java)
        assertThat(MoneyAccess(policy, units, clock, mock(), mode = "off").certifier(entranceId, Asking(null, null))).isEqualTo(SIGN_IN_OFF)
    }
}
