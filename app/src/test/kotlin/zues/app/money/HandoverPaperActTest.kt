package zues.app.money

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.springframework.data.jdbc.core.JdbcAggregateTemplate
import zues.app.policy.Login
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** The outgoing side's paper signature of a handover act (PM-GOV-018), recorded beside the qualified path — mocked. */
class HandoverPaperActTest {

    private val entranceId = UUID.randomUUID()
    private val outgoing = UUID.randomUUID()
    private val incoming = UUID.randomUUID()
    private val statementId = UUID.randomUUID()
    private val hash = "9f2c"
    private val issued = HandoverStatementView(
        statementId,
        HandoverStatement(
            entranceId, UUID.randomUUID(), "BG80BNBG96611020345678", "Иван Петров", null, LocalDate.parse("2026-12-20"),
            outgoing, incoming, 0, 30_000, 0, 30_000, 30_000, 0, true, 0, 30_000, emptyList(),
            LocalDate.parse("2026-12-21"), Instant.parse("2026-12-21T08:00:00Z"),
        ),
        "{}", hash, "1.3", "0.2.0",
    )
    private val handovers = mock<FundHandoverService> { on { find(entranceId, statementId) } doReturn issued }
    private val stored = mutableListOf<HandoverPaperActRow>()
    private val acts = mock<HandoverPaperActRepository> { on { findByStatementId(statementId) } doAnswer { stored.firstOrNull() } }
    private val aggregates = mock<JdbcAggregateTemplate> {
        on { insert(any<HandoverPaperActRow>()) } doAnswer { (it.arguments[0] as HandoverPaperActRow).also(stored::add) }
    }
    private val clock = Clock.fixed(Instant.parse("2026-12-26T22:30:00Z"), ZoneOffset.UTC)   // 00:30 on 27 December in Sofia
    private val service = HandoverPaperActService(handovers, acts, aggregates, clock)
    private val login = Login("https://id.example", "sub-1")

    private fun act(signedHash: String = hash, evidence: String = "evidence:doc-42", on: String = "2026-12-22") = RecordPaperAct(signedHash, evidence, LocalDate.parse(on))

    @Test
    fun `PM-GOV-018 the incoming party records the outgoing side's paper signature with its evidence and the hash it covers, once`() {
        val view = service.record(entranceId, statementId, act(), PaperRecorder(PaperRecordedAs.INCOMING, incoming, login))
        assertThat(view.signedHash).isEqualTo(hash)
        assertThat(view.recordedAs).isEqualTo(PaperRecordedAs.INCOMING)
        assertThat(view.recordedOn).isEqualTo(LocalDate.parse("2026-12-27"))                        // the Sofia day, not UTC's
        assertThat(stored.single()).extracting("evidenceRef", "recordedByParty", "loginIssuer", "loginSubject")
            .containsExactly("evidence:doc-42", incoming, "https://id.example", "sub-1")
        assertThatThrownBy { service.record(entranceId, statementId, act(), PaperRecorder(PaperRecordedAs.INCOMING, incoming, login)) }
            .isInstanceOf(SignatureRefused::class.java)
        assertThat(stored).hasSize(1)
    }

    @Test
    fun `PM-GOV-018 the administrator may record it, any other keeper than the incoming party may not`() {
        assertThatThrownBy { service.record(entranceId, statementId, act(), PaperRecorder(PaperRecordedAs.INCOMING, outgoing, login)) }
            .isInstanceOf(NotTheNamedParty::class.java)
        assertThat(stored).isEmpty()
        val view = service.record(entranceId, statementId, act(), PaperRecorder(PaperRecordedAs.ADMINISTRATOR, null, login))
        assertThat(view.recordedAs).isEqualTo(PaperRecordedAs.ADMINISTRATOR)
    }

    @Test
    fun `PM-GOV-018 a paper act over another hash, with no evidence, or dated after today or before the handover is refused and not recorded`() {
        val by = PaperRecorder(PaperRecordedAs.INCOMING, incoming, login)
        assertThatThrownBy { service.record(entranceId, statementId, act(signedHash = "another"), by) }.isInstanceOf(SignatureRefused::class.java)
        assertThatThrownBy { service.record(entranceId, statementId, act(evidence = " "), by) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { service.record(entranceId, statementId, act(on = "2026-12-28"), by) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { service.record(entranceId, statementId, act(on = "2026-12-19"), by) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThat(stored).isEmpty()
    }
}
