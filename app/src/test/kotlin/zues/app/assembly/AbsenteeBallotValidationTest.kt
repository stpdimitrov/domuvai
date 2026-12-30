package zues.app.assembly

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.ObjectProvider
import zues.app.evidence.QesValidation
import zues.app.evidence.QesValidationUnavailable
import zues.app.evidence.QesValidator
import zues.app.identity_org.PartyNames
import zues.app.policy.Asking
import zues.app.registry.Holding
import zues.app.registry.Holdings
import zues.app.registry.HeldOn
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Base64
import java.util.Optional
import java.util.UUID

/** The validate-only step before a QES ballot is recorded, the book and the assembly's rows stubbed. */
class AbsenteeBallotValidationTest {
    private val entrance = UUID.randomUUID()
    private val assembly = UUID.randomUUID()
    private val itemId = UUID.randomUUID()
    private val owner = UUID.randomUUID()
    private val item = mock<AgendaItem> {
        on { id } doReturn itemId
        on { assemblyId } doReturn assembly
        on { entranceId } doReturn entrance
        on { itemType } doReturn "MAJOR_REPAIR"
        on { absenteeEligible } doReturn true
    }
    private val decision = mock<Decision> {
        on { sessionNo } doReturn 1
        on { absenteeHeld } doReturn true
        on { decidedAt } doReturn Instant.parse("2026-11-02T16:00:00Z")
    }
    private val sitting = mock<Sitting> {
        on { sessionNo } doReturn 1
        on { weighedOn } doReturn LocalDate.parse("2026-11-02")
    }
    private val validator = mock<QesValidator>()
    private val provider = mock<ObjectProvider<QesValidator>> { on { getIfAvailable() } doReturn validator }
    private val names = mock<PartyNames>()
    private val acts = mock<AssemblyActs>()
    private val ballots = mock<AbsenteeBallotRepository>()
    private val keys = mock<VoteRequestKeys>()
    private val aggregates = mock<org.springframework.data.jdbc.core.JdbcAggregateTemplate>()
    private val holdings = mock<Holdings> {
        on { inForce(any(), any(), any()) } doReturn HeldOn(emptyList(), emptyList())
        on { inForce(entrance, LocalDate.parse("2026-11-02"), zues.app.registry.TitleRole.OWN) } doReturn
            HeldOn(listOf(Holding(owner, UUID.randomUUID(), "OWN", "1", "25", BigDecimal("25").toPlainString(), "DECLARED")), emptyList())
    }
    private val service = AbsenteeBallotService(
        acts, mock(), mock { on { findById(itemId) } doReturn Optional.of(item) }, mock { on { findByAssemblyIdOrderBySessionNo(assembly) } doReturn listOf(sitting) },
        mock(), mock { on { findByAgendaItemId(itemId) } doReturn decision }, ballots, holdings, keys, aggregates, QesBallotEvidence(provider, names),
        mock { on { itemText(item) } doReturn "Ремонт на покрива" }, Clock.fixed(Instant.parse("2026-11-05T12:00:00Z"), ZoneOffset.UTC),
    )
    private val sha = ballotDocument(entrance, assembly, 1, itemId, "MAJOR_REPAIR", "Ремонт на покрива", owner, VoteChoice.FOR).sha256
    private val artefact = "signed".toByteArray()

    private fun signed(name: String = "Иван Петров") {
        whenever(validator.provider).thenReturn("test-double")
        whenever(validator.validate(artefact)).thenReturn(QesValidation(sha, true, true, true, Instant.parse("2026-11-04T10:00:00Z"), name))
        whenever(names.named(any(), anyOrNull(), any(), any())).thenReturn(mapOf(owner to "Иван Петров"))
    }

    private fun validate(hash: String = sha) =
        service.validate(Asking(null, null), entrance, assembly, itemId, BallotValidationRequest(owner, "FOR", hash, "2026-11-05", Base64.getEncoder().encodeToString(artefact)))

    @Test
    fun `PM-GA-018 validation returns the certificate's name and every check's verdict, and writes no ballot`() {
        signed()
        val view = validate()
        assertThat(view.signerName).isEqualTo("Иван Петров")
        assertThat(view.provider).isEqualTo("test-double")
        assertThat(view.signedAt).isEqualTo(Instant.parse("2026-11-04T10:00:00Z"))
        assertThat(view.acceptable).isTrue()
        assertThat(view.checks.map { it.check }).containsExactly(*QesCheckName.entries.toTypedArray())
        assertThat(view.checks).allMatch { it.passed && it.reason == null }
        verifyNoInteractions(aggregates, keys)
    }

    @Test
    fun `PM-GA-018 a hash mismatch and another person's certificate are reported, not recorded`() {
        signed("Мария Петрова")
        val view = validate("ab".repeat(32))
        assertThat(view.acceptable).isFalse()
        assertThat(view.checks.filterNot { it.passed }.map { it.check }).containsExactly(QesCheckName.BALLOT_HASH, QesCheckName.SIGNER_NAME)
        verifyNoInteractions(aggregates, keys)
    }

    @Test
    fun `PM-GA-018 validation gives no certificate name to one from whom the name of record is withheld`() {
        signed()
        whenever(names.named(any(), anyOrNull(), any(), any())).thenReturn(null)
        assertThatThrownBy { validate() }.isInstanceOf(QesRefused::class.java).hasMessageContaining("PM-BOOK-006")
    }

    @Test
    fun `PM-GA-018 validation with nothing attached is refused before anything is asked or written`() {
        val request = BallotValidationRequest(owner, "FOR", sha, "2026-11-05", "")
        assertThatThrownBy { service.validate(Asking(null, null), entrance, assembly, itemId, request) }.isInstanceOf(QesRefused::class.java)
        verifyNoInteractions(validator, names, aggregates, keys)
    }

    @Test
    fun `PM-GA-018 validation refuses a malformed hash as the record call does`() {
        assertThatThrownBy { validate("AB".repeat(32)) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("64 hex digits")
        verifyNoInteractions(validator, names, aggregates, keys)
    }

    @Test
    fun `PM-GA-018 validation with no signature provider configured is refused as unavailable`() {
        whenever(provider.getIfAvailable()).thenReturn(null)
        assertThatThrownBy { validate() }.isInstanceOf(QesValidationUnavailable::class.java)
        verifyNoInteractions(names, aggregates, keys)
    }
}
