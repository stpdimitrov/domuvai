package zues.app.rail

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.springframework.modulith.core.ApplicationModules
import zues.app.DomuvaiApplication
import zues.app.UnitEntrance
import zues.app.money.FundAccountRow
import java.lang.reflect.Modifier
import java.util.UUID

class PaymentIntentTest {
    private val a = UUID.randomUUID()
    private val b = UUID.randomUUID()
    private val unitOfA = UUID.randomUUID()
    private val unitOfB = UUID.randomUUID()
    private val units = UnitEntrance { mapOf(unitOfA to a, unitOfB to b)[it] }

    private fun fund(entrance: UUID, iban: String = "BG80BNBG96611020345678", kind: String = "CONDOMINIUM", mandate: UUID? = UUID.randomUUID()) =
        FundAccountRow(UUID.randomUUID(), entrance, iban, "REPAIR_RENEWAL", "ЕС бл. 1", kind, UUID.randomUUID(), mandate)

    private fun operating(entrance: UUID, iban: String) = FundAccountRow(UUID.randomUUID(), entrance, iban, "OPERATING", "ЕС бл. 1", "MANAGER")

    @Test
    fun `PM-FUND-004 the destination is the entrance's fund account with its holder and mandate, the IBAN's last four only`() {
        val row = fund(a)
        val to = Destination.resolve(a, listOf(operating(a, "BG18RZBB91550123456789"), row))
        assertThat(to.fundAccountId).isEqualTo(row.id)
        assertThat(to.ibanLast4).isEqualTo("5678")
        assertThat(to.mandateId).isEqualTo(row.mandateId)
        assertThat(Destination::class.java.declaredFields.map { it.name }).doesNotContain("iban", "holderName")
        // an association's account: money records no mandate for it, and it is the fund's lawful holder
        assertThat(Destination.resolve(a, listOf(fund(a, kind = "ASSOCIATION", mandate = null))).holderKind).isEqualTo("ASSOCIATION")
    }

    @Test
    fun `PM-FUND-004 no fund account, one in the chair's or manager's name, one with no mandate, or the operating account is refused`() {
        assertThatThrownBy { Destination.resolve(a, emptyList()) }.isInstanceOf(IntentRefused::class.java).hasMessageContaining("PM-FUND-004")
        assertThatThrownBy { Destination.resolve(a, listOf(operating(a, "BG18RZBB91550123456789"))) }.isInstanceOf(IntentRefused::class.java)
        assertThatThrownBy { Destination.resolve(a, listOf(fund(a, kind = "MANAGER", mandate = null))) }
            .isInstanceOf(IntentRefused::class.java).hasMessageContaining("chair or the manager")
        assertThatThrownBy { Destination.resolve(a, listOf(fund(a, mandate = null))) }.isInstanceOf(IntentRefused::class.java).hasMessageContaining("mandate")
        val same = "BG80BNBG96611020345678"
        assertThatThrownBy { Destination.resolve(a, listOf(fund(a, iban = same), operating(a, same))) }
            .isInstanceOf(IntentRefused::class.java).hasMessageContaining("operating")
        assertThat(Destination::class.java.constructors.filterNot { it.isSynthetic }).describedAs("only resolve() makes a destination").isEmpty()
    }

    @Test
    fun `PM-FUND-004 two fund accounts recorded for the entrance are refused as such, not as none`() {
        assertThatThrownBy { Destination.resolve(a, listOf(fund(a), fund(a, iban = "BG18RZBB91550123456789"))) }
            .isInstanceOf(IntentRefused::class.java).hasMessageContaining("2 fund accounts").hasMessageNotContaining("no fund account")
    }

    @Test
    fun `PM-FUND-004 a fund account recorded in the chair's name before the cut-over is refused for an intent, which is always today's`() {
        // money keeps such a row as recorded and carries no opening date; rail refuses it whenever it was recorded
        assertThatThrownBy { Destination.resolve(a, listOf(fund(a, kind = "MANAGER", mandate = UUID.randomUUID()))) }
            .isInstanceOf(IntentRefused::class.java).hasMessageContaining("PM-FUND-004")
    }

    @Test
    fun `PM-FUND-005 another entrance's fund account is never a destination`() {
        assertThatThrownBy { Destination.resolve(a, listOf(fund(b))) }.isInstanceOf(IntentRefused::class.java)
        assertThat(Destination.resolve(a, listOf(fund(b, iban = "BG18RZBB91550123456789"), fund(a))).entranceId).isEqualTo(a)
    }

    @Test
    fun `PM-PMC-008 no intent can be built between two entrances' accounts`() {
        val toA = Destination.resolve(a, listOf(fund(a)))
        assertThatThrownBy { PaymentIntent.of(unitOfB, 4250, toA, units) }.isInstanceOf(IntentRefused::class.java).hasMessageContaining("PM-PMC-008")
        assertThatThrownBy { PaymentIntent.of(UUID.randomUUID(), 4250, toA, units) }.isInstanceOf(IntentRefused::class.java)
        val intent = PaymentIntent.of(unitOfA, 4250, toA, units)
        assertThat(intent.entranceId).isEqualTo(a)
        // the entrance is named once, by the destination: no constructor, no source account, no second entrance
        assertThat(PaymentIntent::class.java.constructors.filterNot { it.isSynthetic }).isEmpty()
        assertThat(PaymentIntent::class.java.declaredFields.filterNot { Modifier.isStatic(it.modifiers) }.map { it.name })
            .containsExactlyInAnyOrder("id", "unitId", "amountMinor", "destination")
    }

    @Test
    fun `PM-FEE-016 the amount is a positive integer of euro cents, and no rail type holds a float`() {
        val toA = Destination.resolve(a, listOf(fund(a)))
        assertThat(PaymentIntent.of(unitOfA, 1, toA, units).currency).isEqualTo("EUR")
        assertThatThrownBy { PaymentIntent.of(unitOfA, 0, toA, units) }.isInstanceOf(IntentRefused::class.java).hasMessageContaining("PM-FEE-016")
        assertThatThrownBy { PaymentIntent.of(unitOfA, -100, toA, units) }.isInstanceOf(IntentRefused::class.java)
        val floats = setOf(Double::class.javaPrimitiveType, Float::class.javaPrimitiveType, java.lang.Double::class.java, java.lang.Float::class.java, java.math.BigDecimal::class.java)
        listOf(PaymentIntent::class.java, Destination::class.java, PaymentInitiated::class.java, IntentInitiated::class.java).forEach { type ->
            assertThat(type.declaredFields.map { it.type }).describedAs(type.simpleName).doesNotContainAnyElementsOf(floats)
        }
        assertThat(PaymentInitiated::class.java.getDeclaredField("amountMinor").type).isEqualTo(Long::class.javaPrimitiveType)
    }

    @Test
    fun `PM-AI-008 the agent module reaches nothing of rail, and rail reaches money only through its published API`() {
        val modules = ApplicationModules.of(DomuvaiApplication::class.java)
        modules.verify()
        fun reads(name: String) = modules.getModuleByName(name).orElseThrow().getDependencies(modules).stream().map { it.targetModule.name }.toList()
        assertThat(reads("agent")).isNotEmpty().doesNotContain("rail")
        assertThat(reads("rail")).contains("money")
        assertThat(modules.getModuleByName("rail")).isPresent
    }
}
