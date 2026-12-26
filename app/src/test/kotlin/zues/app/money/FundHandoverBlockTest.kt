package zues.app.money

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import zues.app.identity_org.EndedKeeping
import zues.app.identity_org.EndedMandates
import zues.app.policy.Role
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** An open handover blocks paying out of the fund until the outgoing side signs the act (PM-GOV-018, PM-FUND-010), mocked. */
class FundHandoverBlockTest {

    private val ended: EndedMandates = mock()
    private val statements: FundHandoverRepository = mock()
    private val signatures: HandoverSignatureRepository = mock()
    private val paperActs: HandoverPaperActRepository = mock()
    private val block = FundHandoverBlock(ended, statements, signatures, paperActs, LocalDate.parse("2026-11-01"))

    private val entrance = UUID.randomUUID()
    private val ivan = UUID.randomUUID()
    private val maria = UUID.randomUUID()
    private val today = LocalDate.parse("2026-12-26")
    private val keeping = EndedKeeping(UUID.randomUUID(), ivan, Role.BM, LocalDate.parse("2024-05-01"), LocalDate.parse("2026-12-01"))

    private fun statement(outgoing: UUID, handoverOn: String, hash: String = "h-$handoverOn") = FundHandoverRow(
        UUID.randomUUID(), entrance, UUID.randomUUID(), null, LocalDate.parse(handoverOn), outgoing, maria,
        0, 0, 0, 0, 0, 0, "EUR", JsonbValue("{}"), hash, "v", "e", LocalDate.parse(handoverOn), Instant.parse("${handoverOn}T10:00:00Z"),
    )

    private fun signed(s: FundHandoverRow, side: HandoverSide, party: UUID, hash: String = s.basisHash) =
        whenever(signatures.findByStatementId(s.id)).thenReturn(
            listOf(HandoverSignatureRow(UUID.randomUUID(), s.id, entrance, side.name, party, hash, "fake", "sig", Instant.EPOCH, Instant.EPOCH)),
        )

    private fun refuse() = block.refuseWhileOpen(entrance, today, "pay out a disbursement")

    @Test
    fun `PM-GOV-018 no keeping ended means nothing is open and nothing is refused`() {
        whenever(ended.endedBy(entrance, today)).thenReturn(emptyList())
        assertThat(block.open(entrance, today)).isEmpty()
        assertThatCode { refuse() }.doesNotThrowAnyException()
    }

    @Test
    fun `PM-GOV-018 an ended keeping is open with no act, with an act unsigned or signed only by the incoming side, or another term's or party's act`() {
        whenever(ended.endedBy(entrance, today)).thenReturn(listOf(keeping))
        assertThatThrownBy { refuse() }.isInstanceOf(HandoverOpen::class.java)
            .hasMessageContaining("mandate ${keeping.mandateId}").hasMessageContaining("ended on 2026-12-01")

        val act = statement(ivan, "2026-12-01")
        val earlierTerm = statement(ivan, "2024-04-30").also { signed(it, HandoverSide.OUTGOING, ivan) }
        val another = statement(maria, "2026-12-01").also { signed(it, HandoverSide.OUTGOING, maria) }
        whenever(statements.findByEntranceIdOrderByIssuedAtDesc(entrance)).thenReturn(listOf(act, another, earlierTerm))
        assertThat(block.open(entrance, today)).containsExactly(keeping)                    // recorded, not signed

        signed(act, HandoverSide.INCOMING, maria)
        assertThat(block.open(entrance, today)).containsExactly(keeping)                    // only the incoming side

        signed(act, HandoverSide.OUTGOING, ivan, hash = "another hash")
        assertThat(block.open(entrance, today)).containsExactly(keeping)                    // not over the act's own hash
    }

    @Test
    fun `PM-GOV-018 PM-FUND-010 the block is released once the outgoing side has signed the act's hash`() {
        whenever(ended.endedBy(entrance, today)).thenReturn(listOf(keeping))
        val act = statement(ivan, "2026-12-01")
        whenever(statements.findByEntranceIdOrderByIssuedAtDesc(entrance)).thenReturn(listOf(act))
        signed(act, HandoverSide.OUTGOING, ivan)
        assertThat(block.open(entrance, today)).isEmpty()
        assertThatCode { refuse() }.doesNotThrowAnyException()
    }

    @Test
    fun `PM-GOV-018 a keeping ended before the block took effect is not retro-blocked, one ended on that day is`() {
        val before = keeping.copy(mandateId = UUID.randomUUID(), endedOn = LocalDate.parse("2026-10-31"))
        val onTheDay = keeping.copy(endedOn = LocalDate.parse("2026-11-01"))
        whenever(ended.endedBy(entrance, today)).thenReturn(listOf(before))
        assertThatCode { refuse() }.doesNotThrowAnyException()
        whenever(ended.endedBy(entrance, today)).thenReturn(listOf(before, onTheDay))
        assertThat(block.open(entrance, today)).containsExactly(onTheDay)
    }

    @Test
    fun `PM-GOV-018 a paper act recorded over the act's own hash counts as the outgoing side's signature, over another hash it does not`() {
        whenever(ended.endedBy(entrance, today)).thenReturn(listOf(keeping))
        val act = statement(ivan, "2026-12-01")
        whenever(statements.findByEntranceIdOrderByIssuedAtDesc(entrance)).thenReturn(listOf(act))
        fun paper(hash: String) = HandoverPaperActRow(
            UUID.randomUUID(), act.id, entrance, hash, "evidence:doc-42", today, "INCOMING", maria, null, null, today, Instant.EPOCH,
        )
        whenever(paperActs.findByStatementId(act.id)).thenReturn(paper("another hash"))
        assertThat(block.open(entrance, today)).containsExactly(keeping)
        whenever(paperActs.findByStatementId(act.id)).thenReturn(paper(act.basisHash))
        assertThat(block.open(entrance, today)).isEmpty()
        assertThatCode { refuse() }.doesNotThrowAnyException()
    }
}
