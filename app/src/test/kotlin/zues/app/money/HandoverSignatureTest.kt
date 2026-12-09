package zues.app.money

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.ObjectProvider
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * Both parties sign the fund handover statement (PM-FUND-010, ADR-015) with the repositories mocked and a fake
 * signing port: SIGNED only with both sides, a signature over another hash refused, no adapter a clear refusal.
 * FundHandoverSignatureIT proves the table's own refusals.
 */
class HandoverSignatureTest {

    private val entranceId = UUID.randomUUID()
    private val chair = UUID.randomUUID()
    private val successor = UUID.randomUUID()
    private val statementId = UUID.randomUUID()
    private val hash = "9f2c"
    private val issued = HandoverStatementView(
        statementId,
        HandoverStatement(
            entranceId, UUID.randomUUID(), "BG80BNBG96611020345678", "Иван Петров", null, LocalDate.parse("2026-09-15"),
            chair, successor, 0, 30_000, 0, 30_000, 30_000, 0, true, 0, 30_000, emptyList(),
            LocalDate.parse("2026-09-29"), Instant.parse("2026-09-28T21:30:00Z"),
        ),
        "{}", hash, "1.3", "0.2.0",
    )
    private val handovers = mock<FundHandoverService> { on { find(entranceId, statementId) } doReturn issued }
    private val stored = mutableListOf<HandoverSignatureRow>()
    private val signatures = mock<HandoverSignatureRepository> { on { findByStatementId(statementId) } doAnswer { stored.toList() } }
    private val aggregates = mock<JdbcAggregateTemplate> {
        on { insert(any<HandoverSignatureRow>()) } doAnswer { (it.arguments[0] as HandoverSignatureRow).also(stored::add) }
    }
    private val clock = Clock.fixed(Instant.parse("2026-12-09T09:00:00Z"), ZoneOffset.UTC)

    /** A fake provider: signs whatever hash it is asked to, or [returns] a fixed one. */
    private class FakeSigner(val returns: String? = null) : QesSigner {
        val asked = mutableListOf<QesRequest>()
        override val provider = "fake"
        override fun sign(request: QesRequest): QesResult {
            asked += request
            return QesResult(returns ?: request.hash, "sig(${request.signerPartyId})", Instant.parse("2026-12-09T08:59:00Z"))
        }
    }

    private fun service(signer: QesSigner?): HandoverSignatureService {
        val provider = mock<ObjectProvider<QesSigner>> { on { getIfAvailable() } doReturn signer }
        return HandoverSignatureService(handovers, signatures, aggregates, provider, clock)
    }

    @Test
    fun `PM-FUND-010 a handover statement reads SIGNED only once both the outgoing and the incoming party have signed its hash`() {
        val signer = FakeSigner()
        val signing = service(signer)
        assertThat(signing.signing(entranceId, statementId).status).isEqualTo(HandoverSigningStatus.ISSUED)

        val one = signing.sign(entranceId, statementId, HandoverSide.OUTGOING, chair)
        assertThat(one.status).isEqualTo(HandoverSigningStatus.ISSUED)                   // one side is not signed by both parties
        assertThat(one.signatures.single().side).isEqualTo(HandoverSide.OUTGOING)

        val both = signing.sign(entranceId, statementId, HandoverSide.INCOMING, successor)
        assertThat(both.status).isEqualTo(HandoverSigningStatus.SIGNED)
        assertThat(both.signatures.map { Triple(it.side, it.signerPartyId, it.signedHash) })
            .containsExactly(Triple(HandoverSide.OUTGOING, chair, hash), Triple(HandoverSide.INCOMING, successor, hash))
        assertThat(both.signatures.map { it.signature }).containsExactly("sig($chair)", "sig($successor)")
        assertThat(signer.asked).containsExactly(QesRequest(hash, chair), QesRequest(hash, successor))   // the hash only, each named party
        assertThat(stored.map { it.provider }).containsOnly("fake")
        assertThat(both.withoutParties().signatures.map { it.signerPartyId }).containsOnlyNulls()
        assertThat(both.withoutParties().status).isEqualTo(HandoverSigningStatus.SIGNED)
    }

    @Test
    fun `PM-FUND-010 a signature over any other hash than the statement's is refused and not recorded`() {
        assertThatThrownBy { service(FakeSigner(returns = "another")).sign(entranceId, statementId, HandoverSide.OUTGOING, chair) }
            .isInstanceOf(SignatureRefused::class.java).hasMessageContaining("another hash")
        assertThat(stored).isEmpty()
    }

    @Test
    fun `PM-FUND-010 with no signing adapter configured a signature is refused as unavailable and the statement stays unsigned`() {
        assertThatThrownBy { service(null).sign(entranceId, statementId, HandoverSide.OUTGOING, chair) }
            .isInstanceOf(SigningUnavailable::class.java).hasMessageContaining("no signature provider is configured")
        verify(aggregates, never()).insert(any<HandoverSignatureRow>())
        assertThat(service(null).signing(entranceId, statementId).status).isEqualTo(HandoverSigningStatus.ISSUED)
    }

    @Test
    fun `PM-FUND-010 a side is signed once and only by the party the statement names on it`() {
        val signer = FakeSigner()
        val signing = service(signer)
        assertThatThrownBy { signing.sign(entranceId, statementId, HandoverSide.OUTGOING, successor) }.isInstanceOf(NotTheNamedParty::class.java)
        assertThatThrownBy { signing.sign(entranceId, statementId, HandoverSide.INCOMING, UUID.randomUUID()) }.isInstanceOf(NotTheNamedParty::class.java)
        assertThat(signer.asked).isEmpty()                                                 // refused before the provider is asked

        signing.sign(entranceId, statementId, HandoverSide.INCOMING, null)                 // sign-in off: the named party signs
        assertThatThrownBy { signing.sign(entranceId, statementId, HandoverSide.INCOMING, successor) }
            .isInstanceOf(SignatureRefused::class.java).hasMessageContaining("already signed")
        val row = argumentCaptor<HandoverSignatureRow>().also { verify(aggregates).insert(it.capture()) }.firstValue
        assertThat(row.signerParty).isEqualTo(successor)
        assertThat(row.recordedAt).isEqualTo(clock.instant())
        assertThat(signer.asked).hasSize(1)
    }
}
