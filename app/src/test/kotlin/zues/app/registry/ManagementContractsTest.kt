package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.app.evidence.Documents
import zues.app.evidence.StoredDocument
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
import java.util.Optional
import java.util.UUID

/**
 * A closed complex's management contract (PM-ORG-006, PM-ORG-007), with the repositories mocked and the real policy —
 * no Spring, no database. Stored and never changed: ManagementContractIT.
 */
class ManagementContractsTest {

    private val entrances: EntranceRepository = mock()
    private val repository: ManagementContractRepository = mock()
    private val aggregates: JdbcAggregateTemplate = mock()
    private val documents: Documents = mock()
    private var now = Instant.parse("2026-12-13T10:00:00Z")
    private val clock get() = Clock.fixed(now, ZoneOffset.UTC)

    private val entranceId = UUID.randomUUID()
    private val documentId = UUID.randomUUID()
    private val hash = "a".repeat(64)
    private val admin = Asking(Login("https://id.example.test/realms/domuvai", "operator"), null)
    private val manager = Asking(Login("https://id.example.test/realms/domuvai", "bm"), UUID.randomUUID())
    private val policy = Policy(
        listOf(
            object : RoleSource {
                override fun held(who: Asking, entranceId: UUID, asAt: LocalDate) =
                    if (who == manager) setOf(Held(Role.BM, entranceId, emptySet())) else emptySet()
                override fun administers(who: Asking, asAt: LocalDate) = who == admin
            },
        ),
    )
    private val stored = mutableListOf<ManagementContract>()
    private fun contracts() = ManagementContracts(entrances, repository, aggregates, documents, policy, clock)

    private fun entrance(form: String) {
        whenever(entrances.lockById(entranceId)).thenReturn(entranceId)
        whenever(entrances.existsById(entranceId)).thenReturn(true)
        whenever(entrances.findById(entranceId)).thenReturn(Optional.of(Entrance(entranceId, UUID.randomUUID(), "А", form)))
    }

    @BeforeEach
    fun wire() {
        whenever(repository.findByEntranceId(entranceId)).thenAnswer { stored.toList() }
        whenever(aggregates.insert(any<ManagementContract>())).thenAnswer { (it.arguments[0] as ManagementContract).also(stored::add) }
        val document: StoredDocument = mock()
        whenever(document.contentHash).thenReturn(hash)
        whenever(documents.find(entranceId, documentId)).thenReturn(document)
    }

    private fun command(entry: String? = null, entryDate: LocalDate? = null, supersedes: UUID? = null, deedDate: LocalDate = LocalDate.parse("2026-03-02")) =
        RecordManagementContract("нот. акт № 12, т. III, рег. № 4567", deedDate, entry, entryDate, documentId, supersedes)

    @Test
    fun `PM-ORG-006 a closed complex records its notarised contract with the stored copy, and no other management form may`() {
        entrance("CLOSED_COMPLEX")
        val recorded = contracts().record(entranceId, command(), admin)
        assertThat(recorded.documentHash).isEqualTo(hash)                       // the stored copy, as stored
        assertThat(recorded.loginSubject).isEqualTo("operator")
        assertThat(contracts().standing(entranceId, LocalDate.parse("2026-03-01"))).isEqualTo(ContractStanding.NO_CONTRACT)
        assertThat(contracts().standing(entranceId, LocalDate.parse("2026-03-02"))).isEqualTo(ContractStanding.UNREGISTERED)

        for (form in listOf("GA", "ASSOCIATION", "GA+ASSOCIATION")) {
            stored.clear()
            entrance(form)
            assertThatThrownBy { contracts().record(entranceId, command(), admin) }
                .isInstanceOf(ManagementContractConflict::class.java).hasMessageContaining("PM-ORG-006")
            assertThat(contracts().standing(entranceId, LocalDate.parse("2026-12-13"))).isEqualTo(ContractStanding.NOT_CLOSED_COMPLEX)
        }
    }

    @Test
    fun `PM-ORG-006 the contract needs its deed and a copy stored for the entrance, and only the administrator records it`() {
        entrance("CLOSED_COMPLEX")
        assertThatThrownBy { contracts().record(entranceId, command().copy(documentId = null), admin) }.hasMessageContaining("stored copy")
        assertThatThrownBy { contracts().record(entranceId, command().copy(documentId = UUID.randomUUID()), admin) }.hasMessageContaining("no document")
        assertThatThrownBy { contracts().record(entranceId, command().copy(notaryDeed = " "), admin) }.hasMessageContaining("notary deed")
        assertThatThrownBy { contracts().record(entranceId, command(), manager) }.isInstanceOf(BookReadForbidden::class.java)
        assertThatThrownBy { contracts().history(entranceId, manager) }.isInstanceOf(BookReadForbidden::class.java)
        verify(aggregates, never()).insert(any<ManagementContract>())
    }

    @Test
    fun `PM-ORG-006 a later record supersedes the latest and never edits it`() {
        entrance("CLOSED_COMPLEX")
        val first = contracts().record(entranceId, command(), admin)
        now = now.plusSeconds(60)
        assertThatThrownBy { contracts().record(entranceId, command(), admin) }.isInstanceOf(ManagementContractConflict::class.java)
        val second = contracts().record(entranceId, command("вх. рег. № 1234/2026", LocalDate.parse("2026-04-10"), supersedes = first.id), admin)
        now = now.plusSeconds(60)
        assertThatThrownBy { contracts().record(entranceId, command(supersedes = first.id), admin) }.isInstanceOf(ManagementContractConflict::class.java)
        assertThat(stored).containsExactly(first, second)
        assertThat(contracts().history(entranceId, admin)).containsExactly(first, second)
    }

    @Test
    fun `PM-ORG-007 the registry entry reference is stored, and a contract without one stands unregistered`() {
        entrance("CLOSED_COMPLEX")
        assertThatThrownBy { contracts().record(entranceId, command("вх. рег. № 1234/2026"), admin) }.hasMessageContaining("PM-ORG-007")
        assertThatThrownBy { contracts().record(entranceId, command(entryDate = LocalDate.parse("2026-04-10")), admin) }.hasMessageContaining("PM-ORG-007")
        assertThatThrownBy { contracts().record(entranceId, command("вх. рег. № 1", LocalDate.parse("2026-03-01")), admin) }.hasMessageContaining("PM-ORG-007")

        val unregistered = contracts().record(entranceId, command(), admin)
        assertThat(contracts().standing(entranceId, LocalDate.parse("2026-05-01"))).isEqualTo(ContractStanding.UNREGISTERED)
        now = now.plusSeconds(60)
        val entered = contracts().record(entranceId, command(" вх. рег. № 1234/2026 ", LocalDate.parse("2026-04-10"), unregistered.id), admin)
        assertThat(entered.entryReference).isEqualTo("вх. рег. № 1234/2026")
        assertThat(contracts().standing(entranceId, LocalDate.parse("2026-04-09"))).isEqualTo(ContractStanding.UNREGISTERED)
        assertThat(contracts().standing(entranceId, LocalDate.parse("2026-04-10"))).isEqualTo(ContractStanding.REGISTERED)
    }

    @Test
    fun `PM-ORG-007 a new contract not yet entered leaves the closed complex unregistered from its deed date`() {
        entrance("CLOSED_COMPLEX")
        val old = contracts().record(entranceId, command("вх. рег. № 1/2026", LocalDate.parse("2026-03-05")), admin)
        now = now.plusSeconds(60)
        contracts().record(entranceId, command(supersedes = old.id, deedDate = LocalDate.parse("2026-11-01")), admin)
        assertThat(contracts().standing(entranceId, LocalDate.parse("2026-10-31"))).isEqualTo(ContractStanding.REGISTERED)
        assertThat(contracts().standing(entranceId, LocalDate.parse("2026-11-01"))).isEqualTo(ContractStanding.UNREGISTERED)
    }
}
