package zues.app.money

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.mock
import zues.app.policy.Asking
import zues.app.policy.Login
import zues.app.policy.Policy
import zues.charges.PropertyUnit
import zues.charges.Tariff
import zues.charges.TariffLine
import zues.charges.computeChargeRun
import zues.kernel.IdealParts
import zues.law.AllocationKey
import zues.law.CostStream
import java.time.Clock
import java.time.LocalDate
import java.util.UUID

/** A keeper of the accounts, signed in — the individual the money tests' postings name (PM-PMC-013). */
val aKeeper = PostingActor("https://id.example.test", "manager-1")

/**
 * Rule: PM-PMC-013 — every posting names the individual who made it, through each of money's write paths (a charge
 * run, a payment, a fund payout, a remission), and the entrance it was made for. Pure: no Spring, no database; the
 * database's refusal of a posting naming nobody is proved in PostingActorIT and db/test/constraints.sh.
 */
class PostingActorTest {

    private val entranceId = UUID.randomUUID()
    private val unitId = UUID.randomUUID()
    private val on = LocalDate.parse("2026-05-20")

    private fun everyWritePath(by: PostingActor): Map<String, List<PostingRow>> {
        val run = computeChargeRun(
            entranceId.toString(), listOf(PropertyUnit(unitId.toString(), "ап. 1", IdealParts.of("100.0000"), occupants = 0)),
            Tariff(entranceId.toString(), "2026-05", "2026-05-01", listOf(TariffLine(CostStream.MAINTENANCE, AllocationKey.BY_IDEAL_PARTS, "GA-1", totalMinor = 10_000))),
        )
        val debts = listOf(PaymentAllocation.OutstandingDebt(LocalDate.parse("2026-05-01"), 10_000))
        val payment = PaymentRow(
            UUID.randomUUID(), entranceId, unitId, 12_000, "EUR", on, ReceivedInto.OPERATING.name, PaymentAllocation.OLDEST_FIRST, null,
            JsonbValue("{}"), "h", "1.3", "0", "k",
        )
        val payout = FundDisbursementRow(
            UUID.randomUUID(), entranceId, UUID.randomUUID(), 5_000, "EUR", "WORKS", "GA-2", null, null, UUID.randomUUID(), "PAID", on,
        )
        val remission = RemissionRow(UUID.randomUUID(), entranceId, unitId, 4_000, "EUR", on, "GA-3", JsonbValue("{}"), "h", "1.3", "0", "k", null)
        return mapOf(
            "charge run" to Ledger.forRun(run, entranceId, UUID.randomUUID(), LocalDate.parse("2026-05-01"), by),
            "payment" to Ledger.forPayment(payment, PaymentAllocation.allocate(debts, 12_000), by),
            "fund payout" to Ledger.forPayout(payout, on, by),
            "remission" to Ledger.forRemission(remission, PaymentAllocation.allocate(debts, 4_000), by),
        )
    }

    @Test
    fun `PM-PMC-013 every posting of every write path names the individual who made it and the entrance it was for`() {
        everyWritePath(aKeeper).forEach { (path, legs) ->
            assertThat(legs).describedAs(path).isNotEmpty
            assertThat(legs.map { it.actingUserIssuer to it.actingUserId }.toSet()).describedAs(path)
                .containsExactly("https://id.example.test" to "manager-1")
            assertThat(legs.map { it.entranceId }.toSet()).describedAs(path).containsExactly(entranceId)
        }
    }

    @Test
    fun `PM-PMC-013 the posting names the sign-in itself, never a firm, and nobody signed in posts nothing unless sign-in is off`() {
        val policy = Policy(emptyList())
        val access = MoneyAccess(policy, mock(), Clock.systemUTC(), mock())
        val open = MoneyAccess(policy, mock(), Clock.systemUTC(), mock(), mode = "off")
        val login = Login("https://id.example.test", "manager-1")

        assertThat(access.actor(Asking(login, UUID.randomUUID()))).isEqualTo(aKeeper)
        assertThat(open.actor(Asking(login, null))).isEqualTo(aKeeper)                 // signed in, even with sign-in off: the person
        assertThat(open.actor(Asking(null, null))).isEqualTo(PostingActor.SYSTEM)         // nobody asking: the platform, by name
        assertThrows<MoneyWriteForbidden> { access.actor(Asking(null, null)) }
        assertThrows<IllegalArgumentException> { PostingActor("https://id.example.test", " ") }
    }
}
