package zues.app.identity_org

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argThat
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import zues.app.policy.Asking
import zues.app.policy.Held
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.app.policy.Role
import zues.app.policy.RoleSource
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

private const val AS_ISSUER = "https://id.example.test/realms/domuvai"

/** The association's founding agreement, recorded and read with the real policy and the law's threshold, the tables mocked (PM-GOV-011, PM-GOV-013). */
class AssociationTest {

    private val store: AssociationStore = mock()
    private val acts: MandateActLog = mock()
    private val entrance = UUID.randomUUID()
    private val a = UUID.randomUUID()
    private val b = UUID.randomUUID()
    private val manager = Asking(Login(AS_ISSUER, "manager"), UUID.randomUUID())
    private val operator = Asking(Login(AS_ISSUER, "operator"), null)
    private val inTheEntrance = RoleSource { who, at, _ -> if (who == manager) setOf(Held(Role.BM, at)) else emptySet() }
    private val policy = Policy(listOf(inTheEntrance, Administrators(AS_ISSUER, "operator")))
    // 00:30 on 1 June 2027 in Sofia; still 31 May in UTC
    private val clock = Clock.fixed(Instant.parse("2027-05-31T21:30:00Z"), ZoneOffset.UTC)
    private var form = "ASSOCIATION"
    private var held = mapOf(a to BigDecimal("40"), b to BigDecimal("27"))
    private var asked: LocalDate? = null
    private val founders = AssociationFounders { _, parties, on -> asked = on; FoundersHolding(form, held.filterKeys { it in parties }, emptyList()) }
    private val service = Associations(store, founders, policy, acts, clock)

    private val bodies = listOf(AssociationBodyTerms("Общо събрание", "всички членове", "решава по чл. 30"), AssociationBodyTerms("Управителен съвет", "трима членове", "управлява сдружението"))
    private fun request(on: String = "2027-06-01", who: List<UUID> = listOf(b, a)) =
        RecordAssociation("Сдружение Изгрев 5", "София, ул. Изгрев 5", "обновяване на сградата", "с мнозинство от 67%", bodies, who, LocalDate.parse(on))

    @Test
    fun `PM-GOV-011 founders holding 66,99 percent of the ideal parts are refused and 67 percent is recorded`() {
        held = mapOf(a to BigDecimal("40"), b to BigDecimal("26.99"))
        assertThatThrownBy { service.record(operator, entrance, request()) }.isInstanceOf(FoundingThresholdNotReached::class.java).hasMessageContaining("66.99")
        verify(store, never()).add(any(), any(), anyOrNull())

        held = mapOf(a to BigDecimal("40"), b to BigDecimal("27"))
        val done = (service.record(operator, entrance, request()) as MandateAnswer.Done).value
        assertThat(asked).isEqualTo(LocalDate.parse("2027-06-01"))                          // weighed on the day of the agreement
        assertThat(done.foundersPct).isEqualByComparingTo("67")
        assertThat(done.thresholdPct).isEqualByComparingTo("67")
        assertThat(done.founders.map { it.partyId }).containsExactlyInAnyOrder(a, b)
        assertThat(done.basisHash).hasSize(64)
        verify(store).add(eq(done), argThat { contains("\"rule\":\"PM-GOV-011\"") && contains("\"foundersPct\":\"67\"") }, eq(operator.login))
    }

    @Test
    fun `PM-GOV-011 a founder holding no ownership title is refused, and the day of the agreement is not after today in Sofia`() {
        assertThatThrownBy { service.record(operator, entrance, request(who = listOf(a, b, UUID.randomUUID()))) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("no ownership title")
        assertThatThrownBy { service.record(operator, entrance, request(on = "2027-06-02")) }.isInstanceOf(IllegalArgumentException::class.java)
        verify(store, never()).add(any(), any(), anyOrNull())
    }

    @Test
    fun `PM-GOV-013 every field of the agreement is required and the stored agreement is read back`() {
        val whole = request()
        listOf(
            whole.copy(name = " "), whole.copy(seat = null), whole.copy(purpose = ""), whole.copy(decisionOrder = null), whole.copy(bodies = emptyList()),
            whole.copy(bodies = listOf(AssociationBodyTerms("УС", null, "управлява"))), whole.copy(bodies = listOf(AssociationBodyTerms("УС", "трима", " "))),
            whole.copy(founders = emptyList()), whole.copy(agreedOn = null),
        ).forEach { lacking -> assertThatThrownBy { service.record(operator, entrance, lacking) }.isInstanceOf(IllegalArgumentException::class.java) }
        verify(store, never()).add(any(), any(), anyOrNull())

        val done = (service.record(operator, entrance, whole) as MandateAnswer.Done).value
        assertThat(done.name).isEqualTo("Сдружение Изгрев 5")
        assertThat(done.seat).isEqualTo("София, ул. Изгрев 5")
        assertThat(done.purpose).isEqualTo("обновяване на сградата")
        assertThat(done.decisionOrder).isEqualTo("с мнозинство от 67%")
        assertThat(done.bodies).containsExactly(AssociationBody("Общо събрание", "всички членове", "решава по чл. 30"), AssociationBody("Управителен съвет", "трима членове", "управлява сдружението"))
        whenever(store.of(entrance)).thenReturn(done)
        assertThat((service.read(manager, entrance) as MandateAnswer.Done).value).isEqualTo(done)
    }

    @Test
    fun `PM-GOV-013 an entrance no association manages, or one already with its agreement, records none`() {
        form = "GA"
        assertThatThrownBy { service.record(operator, entrance, request()) }.isInstanceOf(AssociationNotRecordable::class.java)
        form = "GA+ASSOCIATION"
        whenever(store.of(entrance)).thenReturn(mock())
        assertThatThrownBy { service.record(operator, entrance, request()) }.isInstanceOf(AssociationNotRecordable::class.java)
        verify(store, never()).add(any(), any(), anyOrNull())
    }

    @Test
    fun `PM-SEC-004 a signed-in manager is refused the recording and the refusal is entered, nothing stored`() {
        assertThat(service.record(manager, entrance, request())).isInstanceOf(MandateAnswer.Refused::class.java)
        verify(acts).record(argThat { act == "RECORD_REFUSED" && entranceId == entrance })
        verify(store, never()).add(any(), any(), anyOrNull())
    }
    @Test
    fun `PM-REG-005 a BULSTAT code is accepted only with its check digit, nine or thirteen digits`() {
        // 1·1+7·2+6·3+1·4+7·5+7·6+8·7+4·8 = 202, mod 11 = 4; 1·1+8·8 = 65 → 10, so 1·3+8·10 = 83 → 6
        listOf("176177844", "100000086", "1234567860001", "1234567864515", "1234567860048").forEach { assertThat(BulstatCode.valid(it)).describedAs(it).isTrue() }
        listOf("176177845", "100000080", "1234567860002", "1234567850001", "12345678", "1761778440", "17617784x", "", " 176177844").forEach {
            assertThat(BulstatCode.valid(it)).describedAs(it).isFalse()
        }
    }

    @Test
    fun `PM-REG-005 an association without BULSTAT cannot be used as a grant applicant, and a recorded one supersedes the last`() {
        val agreement = (service.record(operator, entrance, request(on = "2027-05-01")) as MandateAnswer.Done).value
        assertThat(agreement.applicantEligible).isFalse()
        assertThat(agreement.applicantIneligibleReason).contains("PM-REG-005")

        assertThatThrownBy { service.recordBulstat(operator, entrance, RecordAssociationBulstat("176177844", LocalDate.parse("2027-05-10"), "АВ 1")) }
            .isInstanceOf(AssociationNotRecordable::class.java)                                  // no agreement yet: nothing to keep it with
        whenever(store.of(entrance)).thenReturn(agreement)
        listOf(
            RecordAssociationBulstat("176177845", LocalDate.parse("2027-05-10"), "АВ 1"), RecordAssociationBulstat(null, LocalDate.parse("2027-05-10"), "АВ 1"),
            RecordAssociationBulstat("176177844", null, "АВ 1"), RecordAssociationBulstat("176177844", LocalDate.parse("2027-05-10"), " "),
            RecordAssociationBulstat("176177844", LocalDate.parse("2027-04-30"), "АВ 1"), RecordAssociationBulstat("176177844", LocalDate.parse("2027-06-02"), "АВ 1"),
        ).forEach { wrong -> assertThatThrownBy { service.recordBulstat(operator, entrance, wrong) }.isInstanceOf(IllegalArgumentException::class.java) }
        assertThat(service.recordBulstat(manager, entrance, RecordAssociationBulstat("176177844", LocalDate.parse("2027-05-10"), "АВ 1"))).isInstanceOf(MandateAnswer.Refused::class.java)
        verify(store, never()).addBulstat(any(), any(), anyOrNull())

        val first = (service.recordBulstat(operator, entrance, RecordAssociationBulstat(" 176177844 ", LocalDate.parse("2027-05-10"), "АВ 1")) as MandateAnswer.Done).value
        val fixed = (service.recordBulstat(operator, entrance, RecordAssociationBulstat("100000086", LocalDate.parse("2027-06-01"), "АВ 2")) as MandateAnswer.Done).value
        assertThat(first.code).isEqualTo("176177844")
        assertThat(fixed.agreementId).isEqualTo(agreement.agreementId)
        verify(store).addBulstat(eq(entrance), eq(first), eq(operator.login))
        verify(store).addBulstat(eq(entrance), eq(fixed), eq(operator.login))
        whenever(store.of(entrance)).thenReturn(agreement.copy(bulstat = fixed))
        val read = (service.read(manager, entrance) as MandateAnswer.Done).value!!
        assertThat(read.bulstat?.code).isEqualTo("100000086")
        assertThat(read.applicantEligible).isTrue()
        assertThat(read.applicantIneligibleReason).isNull()
    }
}
