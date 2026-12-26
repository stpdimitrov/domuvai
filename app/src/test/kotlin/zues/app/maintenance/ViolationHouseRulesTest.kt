package zues.app.maintenance

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import zues.app.evidence.Documents
import zues.app.evidence.PhotoMetadata
import zues.app.evidence.StoredDocument
import zues.app.identity_org.HouseRulesReading
import zues.app.identity_org.HouseRulesStore
import zues.app.identity_org.HouseRulesVersion
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Role
import zues.app.policy.RoleSource
import zues.app.registry.Units
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** Which version of the internal rules a violation record cites: the real reading and policy, the tables mocked — no database. */
class ViolationHouseRulesTest {

    private val entrance = UUID.randomUUID()
    private val manager = Asking(Login("https://id.example.test/realms/domuvai", "manager"), UUID.randomUUID())
    private val clock = Clock.fixed(Instant.parse("2026-12-26T10:00:00Z"), ZoneOffset.UTC)
    private val policy = Policy(listOf(RoleSource { _, at, _ -> setOf(Held(Role.BM, at, setOf(UUID.randomUUID()))) }))

    private fun day(iso: String) = LocalDate.parse(iso)
    private fun version(number: Int, from: String) =
        HouseRulesVersion(UUID.randomUUID(), number, "текст $number", "ab".repeat(32), "Протокол № $number", day(from), day(from), Instant.EPOCH)

    @Test
    fun `PM-GOV-017 a violation record cites the internal-rules version in force on the incident date, not the latest one`() {
        val first = version(1, "2025-01-10")
        val second = version(2, "2026-03-01")
        val versions: HouseRulesStore = mock { on { ofEntrance(entrance) } doReturn listOf(first, second) }
        val photo = UUID.randomUUID()
        val stored: StoredDocument = mock { on { photoMetadata } doReturn PhotoMetadata(Instant.EPOCH, null) }
        val documents: Documents = mock { on { find(entrance, photo) } doReturn stored }
        var kept: Violation? = null
        val store: ViolationStore = mock()
        whenever(store.add(eq(entrance), any(), anyOrNull())).thenAnswer { kept = it.getArgument<Violation>(1); Unit }
        whenever(store.violations(entrance)).thenAnswer { listOfNotNull(kept) }
        val violations = Violations(store, mock<Units>(), HouseRulesReading(versions, policy, clock), documents, policy, clock)

        fun cited(observedOn: String) = violations.record(
            manager, entrance, RecordViolation(null, ViolationKind.SEIZURE_OF_COMMON_PARTS, "Заграден коридор", day(observedOn), listOf(photo)),
        ).houseRules

        assertThat(cited("2025-01-09")).isNull()
        assertThat(cited("2026-02-28")).isEqualTo(CitedHouseRules(first.versionId, 1))
        assertThat(cited("2026-03-01")).isEqualTo(CitedHouseRules(second.versionId, 2))
        assertThat(cited("2026-12-26")).isEqualTo(CitedHouseRules(second.versionId, 2))
    }
}
