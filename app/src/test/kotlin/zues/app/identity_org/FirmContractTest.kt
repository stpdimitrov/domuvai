package zues.app.identity_org

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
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
import kotlin.reflect.full.memberProperties

private const val FC_ISSUER = "https://id.example.test/realms/domuvai"

/**
 * The firm's management contract (PM-PMC-006): an end date, mandatory; a cap from the law module whose overrun is
 * flagged, never refused; and no renewal anywhere. The real policy and administrators, the tables mocked.
 */
class FirmContractTest {

    private val store: MandateStore = mock()
    private val acts: MandateActLog = mock()
    private val entrance = UUID.randomUUID()
    private val owner = Asking(Login(FC_ISSUER, "owner"), UUID.randomUUID())
    private val operator = Asking(Login(FC_ISSUER, "operator"), null)
    private val inTheEntrance = RoleSource { who, at, _ -> if (who == owner) setOf(Held(Role.OWN, at, setOf(UUID.randomUUID()))) else emptySet() }
    private val policy = Policy(listOf(inTheEntrance, Administrators(FC_ISSUER, "operator")))
    // 00:30 on 1 June 2026 in Sofia; still 31 May in UTC
    private val clock = Clock.fixed(Instant.parse("2026-05-31T21:30:00Z"), ZoneOffset.UTC)
    private val delegations = DelegationDecisions { at, decision -> at == entrance && decision == "delegated" }
    private val recorder = MandateAdministration(store, policy, acts, clock, { _, _, _ -> true }, "", delegations, Deployment.PROFESSIONAL)
    private val reader = FirmContracts(store, policy, clock, Deployment.PROFESSIONAL)
    private val firm = UUID.randomUUID()
    private val from = LocalDate.parse("2026-05-10")
    /** The cap the law module has in force on a day — asked of the law, so the test names no figure of its own. */
    private val cap = zues.law.numberOn("PMC_CONTRACT_MAX_TERM_MONTHS", from.toString()).toLong()
    private fun contract(to: LocalDate?) = RecordMandate("PMC", firm, from, to, "Протокол № 5", delegationDecisionId = "delegated")

    @Test
    fun `PM-PMC-006 the firm's contract without an end date is refused, and nothing is stored`() {
        assertThatThrownBy { recorder.record(operator, entrance, contract(null)) }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-PMC-006")
        verifyNoInteractions(store)
        verify(acts, never()).record(any())
    }

    @Test
    fun `PM-PMC-006 a term past the cap in force on its first day is recorded with a warning naming the rule — to the day, never refused`() {
        val last = from.plusMonths(cap)
        val within = (recorder.record(operator, entrance, contract(last)) as MandateAnswer.Done).value
        assertThat(within.warnings).isEmpty()
        val over = (recorder.record(operator, entrance, contract(last.plusDays(1))) as MandateAnswer.Done).value
        assertThat(over.warnings).singleElement().satisfies({ assertThat(it.rule).isEqualTo("PM-PMC-006") })
        verify(store).addDelegated(over.mandateId, entrance, firm, from, last.plusDays(1), "Протокол № 5", "delegated", null)
        // another office's mandate carries no such warning: its term is refused past its cap instead (PM-GOV-004, PM-GOV-007)
        val controller = (recorder.record(operator, entrance, RecordMandate("CTL", UUID.randomUUID(), from, from.plusYears(1), "Протокол № 6")) as MandateAnswer.Done).value
        assertThat(controller.warnings).isEmpty()
    }

    @Test
    fun `PM-PMC-006 nothing carries the firm's mandate past its end date — no renewal field, out of force from its last day`() {
        val fields = RecordMandate::class.memberProperties.map { it.name.lowercase() } + Mandate::class.memberProperties.map { it.name.lowercase() } +
            FirmContractStanding::class.memberProperties.filter { it.name != "renewal" }.map { it.name.lowercase() }
        assertThat(fields).noneMatch { "renew" in it || "extend" in it || "auto" in it }
        val to = from.plusMonths(cap)
        val firms = Mandate(UUID.randomUUID(), entrance, "PMC", firm, from, to, null)
        val all = listOf(firms)
        assertThat(firms.inForceOn(to.minusDays(1), all)).isTrue()
        assertThat(firms.inForceOn(to, all)).isFalse()
        assertThat(firms.inForceOn(to.plusYears(10), all)).isFalse()   // nobody succeeded it, and still it does not continue
    }

    @Test
    fun `PM-PMC-006 the contract read gives its end date, the cap, any warning, and the legal note that automatic renewal is not applied`() {
        val firms = Mandate(UUID.randomUUID(), entrance, "PMC", firm, from, from.plusMonths(cap).plusMonths(1), null)
        whenever(store.ofEntrance(entrance)).thenReturn(listOf(firms))
        val read = (reader.read(operator, entrance, null) as MandateAnswer.Done).value
        assertThat(read.on).isEqualTo(LocalDate.parse("2026-06-01"))   // the legal date in Sofia, not the UTC one
        assertThat(read.mandateId).isEqualTo(firms.id)
        assertThat(read.validTo).isEqualTo(firms.validTo)
        assertThat(read.maxTermMonths).isEqualTo(cap)
        assertThat(read.warnings.map { it.rule }).containsExactly("PM-PMC-006")
        assertThat(read.renewal).contains("automatic renewal is not applied (PM-PMC-006)")
        // past its last day there is no contract in force, so nothing to read: no renewal
        val after = (reader.read(operator, entrance, firms.validTo) as MandateAnswer.Done).value
        assertThat(after.mandateId).isNull()
        assertThat(after.renewal).isNull()
    }

    @Test
    fun `PM-PMC-006 the contract is read by whoever reads the mandates only, and a self-managed deployment has none`() {
        assertThat(reader.read(owner, entrance, null)).isInstanceOf(MandateAnswer.Refused::class.java)
        verifyNoInteractions(store)
        val selfManaged = (FirmContracts(store, policy, clock, Deployment.SELF_MANAGED).read(operator, entrance, null) as MandateAnswer.Done).value
        assertThat(selfManaged.mandateId).isNull()
        verifyNoInteractions(store)
    }

    @Test
    fun `PM-PMC-006 the cap lives in the law module, dated and marked unconfirmed`() {
        val constant = zues.law.constantOn("PMC_CONTRACT_MAX_TERM_MONTHS", from.toString())
        assertThat(constant.rule).isEqualTo("PM-PMC-006")
        assertThat(constant.verified).isFalse()
        assertThat(constant.todoLegal).isNotBlank()
        // a day the law holds no cap for is not judged on another day's: no warning
        assertThat(FirmContractTerm.warnings(from, from.plusYears(50)) { _, _ -> throw NoSuchElementException() }).isEmpty()
    }
}
