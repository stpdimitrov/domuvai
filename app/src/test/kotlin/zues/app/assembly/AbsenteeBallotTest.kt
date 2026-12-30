package zues.app.assembly

import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import zues.app.evidence.QesValidation
import java.time.Instant
import java.util.UUID

/** An absentee ballot's window and form, pure. */
class AbsenteeBallotTest {

    @Test
    fun `PM-GA-017 a ballot is received from the sitting to day 7 after it and entered by then - rolled off a weekend`() {
        assertThatCode { withinAbsenteeWindow("2026-11-02", "2026-11-02", "2026-11-02") }.doesNotThrowAnyException()   // the sitting's day, after the close
        assertThatCode { withinAbsenteeWindow("2026-11-02", "2026-11-09", "2026-11-09") }.doesNotThrowAnyException()   // day 7, a Monday
        assertThatThrownBy { withinAbsenteeWindow("2026-11-02", "2026-11-10", "2026-11-10") }.isInstanceOf(IllegalArgumentException::class.java)   // day 8
        assertThatThrownBy { withinAbsenteeWindow("2026-11-02", "2026-11-01", "2026-11-03") }.isInstanceOf(IllegalArgumentException::class.java)   // before the sitting
        assertThatThrownBy { withinAbsenteeWindow("2026-11-02", "2026-11-05", "2026-11-04") }.isInstanceOf(IllegalArgumentException::class.java)   // not received yet
        assertThatThrownBy { withinAbsenteeWindow("2026-11-02", "2026-11-09", "2026-11-10") }.isInstanceOf(IllegalStateException::class.java)      // received in time, entered late
        assertThatCode { withinAbsenteeWindow("2026-11-14", "2026-11-23", "2026-11-23") }.doesNotThrowAnyException()   // day 7 a Saturday → Monday
    }

    @Test
    fun `PM-GA-018 a ballot is a handwritten-signed declaration or a QES with its document's hash - a portal click is neither`() {
        val hash = "0f".repeat(32)
        assertThatCode { signedDeclaration("HANDWRITTEN", "декларация 7", hash) }.doesNotThrowAnyException()
        assertThatCode { signedDeclaration("QES", "бюлетина 7", hash) }.doesNotThrowAnyException()
        assertThatThrownBy { signedDeclaration("CLICK", "декларация 7", hash) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-GA-018")
        assertThatThrownBy { signedDeclaration("HANDWRITTEN", " ", hash) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { signedDeclaration("HANDWRITTEN", "декларация 7", hash.uppercase()) }.isInstanceOf(IllegalArgumentException::class.java)
    }

    private val entrance = UUID.fromString("00000000-0000-0000-0000-0000000000e1")
    private val assembly = UUID.fromString("00000000-0000-0000-0000-0000000000a1")
    private val item = UUID.fromString("00000000-0000-0000-0000-0000000000b1")
    private val owner = UUID.fromString("00000000-0000-0000-0000-0000000000c1")
    private val doc = ballotDocument(entrance, assembly, 1, item, "MAJOR_REPAIR", "Ремонт на покрива", owner, VoteChoice.FOR)
    private val good = QesValidation(doc.sha256, true, true, true, Instant.parse("2026-11-05T10:00:00Z"), "Иван  Петров")
    private fun accept(v: QesValidation = good, sha: String = doc.sha256, name: String? = "иван петров", confirmed: Boolean = true, received: String = "2026-11-09") =
        qualifiedBallot(doc, sha, v, Instant.parse("2026-11-02T16:00:00Z"), received, "2026-11-09", name, confirmed)

    @Test
    fun `PM-GA-018 a QES ballot is accepted only with a qualified, in-window signature over the ballot's own hash`() {
        assertThatCode { accept() }.doesNotThrowAnyException()
        assertThatCode { accept(good.copy(signedAt = Instant.parse("2026-11-09T21:59:59Z"))) }.doesNotThrowAnyException()   // day 7, 23:59 in Sofia
    }

    @Test
    fun `PM-GA-018 the generated ballot document is one owner's choice at one sitting - another owner, choice or sitting is another hash`() {
        assertThat(ballotDocument(entrance, assembly, 1, item, "MAJOR_REPAIR", "Ремонт на покрива", owner, VoteChoice.FOR)).isEqualTo(doc)
        assertThat(doc.document).contains("owner: $owner", "choice: FOR", "sitting: 1", "template: $BALLOT_TEMPLATE", "Ремонт на покрива")
        assertThat(ballotDocument(entrance, assembly, 1, item, "MAJOR_REPAIR", "Ремонт на фасадата", owner, VoteChoice.FOR).sha256).isNotEqualTo(doc.sha256)   // another wording
        assertThat(ballotDocument(entrance, assembly, 1, item, "MAJOR_REPAIR", "Ремонт на покрива", owner, VoteChoice.AGAINST).sha256).isNotEqualTo(doc.sha256)
        assertThat(ballotDocument(entrance, assembly, 2, item, "MAJOR_REPAIR", "Ремонт на покрива", owner, VoteChoice.FOR).sha256).isNotEqualTo(doc.sha256)
        assertThat(ballotDocument(entrance, assembly, 1, item, "MAJOR_REPAIR", "Ремонт на покрива", UUID.randomUUID(), VoteChoice.FOR).sha256).isNotEqualTo(doc.sha256)
    }

    @Test
    fun `PM-GA-018 a QES over another hash than the generated ballot's is refused`() {
        val other = ballotDocument(entrance, assembly, 1, item, "MAJOR_REPAIR", "Ремонт на покрива", owner, VoteChoice.AGAINST).sha256
        assertThatThrownBy { accept(sha = other) }.isInstanceOf(QesRefused::class.java).hasMessageContaining("PM-GA-018")
        assertThatThrownBy { accept(good.copy(signedHash = other)) }.isInstanceOf(QesRefused::class.java).hasMessageContaining("another hash")
    }

    @Test
    fun `PM-GA-018 a signature not qualified, from an issuer off the EU trusted list or on a certificate not valid at signing is refused`() {
        assertThatThrownBy { accept(good.copy(qualified = false)) }.isInstanceOf(QesRefused::class.java).hasMessageContaining("not qualified")
        assertThatThrownBy { accept(good.copy(trustedListIssuer = false)) }.isInstanceOf(QesRefused::class.java).hasMessageContaining("trusted list")
        assertThatThrownBy { accept(good.copy(certificateValidAtSigning = false)) }.isInstanceOf(QesRefused::class.java).hasMessageContaining("not valid")
    }

    @Test
    fun `PM-GA-018 a QES signed before the item's decision, after the day it was received or after the absentee window's last day is refused`() {
        assertThatThrownBy { accept(good.copy(signedAt = Instant.parse("2026-11-01T21:59:00Z"))) }.isInstanceOf(QesRefused::class.java).hasMessageContaining("before the item's decision")
        assertThatThrownBy { accept(good.copy(signedAt = Instant.parse("2026-11-02T15:59:59Z"))) }.isInstanceOf(QesRefused::class.java).hasMessageContaining("before the item's decision")   // the sitting's day, before the close
        assertThatCode { accept(good.copy(signedAt = Instant.parse("2026-11-02T16:00:00Z"))) }.doesNotThrowAnyException()
        assertThatThrownBy { accept(received = "2026-11-04") }.isInstanceOf(QesRefused::class.java).hasMessageContaining("after the day it is entered as received")
        assertThatThrownBy { accept(good.copy(signedAt = Instant.parse("2026-11-09T22:00:00Z")), received = "2026-11-10") }.isInstanceOf(QesRefused::class.java).hasMessageContaining("absentee window's last day")   // day 8 in Sofia
    }

    @Test
    fun `PM-GA-018 a certificate naming another person, a name withheld or a match nobody confirmed is refused`() {
        assertThatThrownBy { accept(name = "Мария Петрова") }.isInstanceOf(QesRefused::class.java).hasMessageContaining("name of record")
        assertThatThrownBy { accept(name = null) }.isInstanceOf(QesRefused::class.java).hasMessageContaining("withheld").hasMessageContaining("PM-BOOK-006")
        assertThatThrownBy { accept(confirmed = false) }.isInstanceOf(QesRefused::class.java).hasMessageContaining("confirmed")
    }

    @Test
    fun `PM-GA-018 with no signature provider configured a QES ballot is refused as unavailable - never pretended valid`() {
        val none = org.mockito.kotlin.mock<org.springframework.beans.factory.ObjectProvider<zues.app.evidence.QesValidator>>()
        val evidence = QesBallotEvidence(none, org.mockito.kotlin.mock())
        assertThatThrownBy { evidence.validate("signed".toByteArray()) }.isInstanceOf(zues.app.evidence.QesValidationUnavailable::class.java)
    }
}
