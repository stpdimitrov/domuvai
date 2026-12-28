package zues.app.money

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.PlatformTransactionManager
import zues.app.FieldCipher
import zues.app.identity_org.Deployment
import zues.app.identity_org.FirmInForce
import zues.app.identity_org.NotInThisDeployment
import java.time.Clock
import java.util.UUID

/** The firm's own ledger, before any database (Rule: PM-PMC-009): a self-managed deployment has no firm and no invoicing (PM-PMC-014). */
class FirmLedgerTest {
    private val jdbc = mock<JdbcClient>()
    private val firms = mock<FirmInForce>()
    private fun ledger(deployment: Deployment) = FirmLedger(jdbc, firms, deployment, mock<FieldCipher>(), mock<PlatformTransactionManager>(), Clock.systemUTC())
    private val request = IssueFirmInvoiceRequest(UUID.randomUUID(), BilledTo.CONDOMINIUM, "2026-11", "Управление за ноември", 12_000)

    @Test
    fun `PM-PMC-009 a self-managed deployment issues no firm invoice and reads no firm series - nothing is touched`() {
        val selfManaged = ledger(Deployment.SELF_MANAGED)
        assertThatThrownBy { selfManaged.issue(UUID.randomUUID(), "k", request, null) }.isInstanceOf(NotInThisDeployment::class.java).hasMessageContaining("PM-PMC-014")
        assertThat(selfManaged.series(UUID.randomUUID())).isEmpty()
        verifyNoInteractions(jdbc, firms)
    }

    @Test
    fun `PM-PMC-009 an invoice is for a positive amount, states what it is for, and bills a month - refused before the ledger is opened`() {
        val professional = ledger(Deployment.PROFESSIONAL)
        for (bad in listOf(request.copy(amountMinor = 0), request.copy(description = " "), request.copy(period = "2026-13"))) {
            assertThatThrownBy { professional.issue(UUID.randomUUID(), "k", bad, null) }.describedAs("$bad").isInstanceOf(IllegalArgumentException::class.java)
        }
        verifyNoInteractions(jdbc, firms)
    }
}
