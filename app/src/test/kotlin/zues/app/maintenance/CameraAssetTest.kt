package zues.app.maintenance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import zues.law.Constant
import zues.law.VIDEO_FOOTAGE_RETENTION_DAYS
import zues.law.constantInForce
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** A camera of the common parts (MNT-16): registered only on a lawful basis, a passed GA decision, signage and a held retention. */
class CameraAssetTest {

    private val on = LocalDate.of(2026, 12, 25)
    private val signage = UUID.randomUUID()
    private val passed = { id: String -> id == "GA-cameras" }

    /** A test table, not the law's: the law holds no retention, and this figure is a fixture. */
    private val table = listOf(Constant(VIDEO_FOOTAGE_RETENTION_DAYS, "11", "2026-01-01", "fixture", false, rule = "PM-SEC-009"))

    private fun basis(lawful: String? = "чл. 6 ал. 1 б. „е“ ОРЗД — охрана на общите части", decision: String? = "GA-cameras", sign: UUID? = signage, t: List<Constant>? = table) =
        surveillanceBasis(lawful, decision, sign, on, passed, t)

    @Test
    fun `PM-SEC-009 camera asset requires a decision reference`() {
        assertThatThrownBy { basis(decision = null) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("general-assembly decision")
        assertThatThrownBy { basis(decision = "  ") }.isInstanceOf(IllegalArgumentException::class.java)
        // a decision the assembly does not answer as passed — unknown, rejected or another entrance's — enables nothing
        assertThatThrownBy { basis(decision = "GA-rejected") }.isInstanceOf(SurveillanceRefused::class.java).hasMessageContaining("no passed decision")
        // a lawful basis and the signage's evidence are required beside it
        assertThatThrownBy { basis(lawful = null) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("lawful basis")
        assertThatThrownBy { basis(sign = null) }.isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("signage")

        val held = basis()
        assertThat(held.decisionId).isEqualTo("GA-cameras")
        assertThat(held.signageDocumentId).isEqualTo(signage)
        assertThat(held.retentionDays).isEqualTo(11)
        assertThat(held.retentionInForceFrom).isEqualTo(LocalDate.of(2026, 1, 1))
        assertThat(held.retentionSource).isEqualTo("fixture")
    }

    @Test
    fun `PM-SEC-009 an unconfigured footage retention refuses the camera, never a default`() {
        // the law module holds no value for it: nothing is in force on any day
        assertThat(constantInForce(VIDEO_FOOTAGE_RETENTION_DAYS, on.toString())).isNull()
        assertThatThrownBy { basis(t = null) }.isInstanceOf(SurveillanceRefused::class.java).hasMessageContaining("no footage retention")
        // a row not yet in force on the day is not configured either
        assertThatThrownBy { basis(t = listOf(table.single().copy(inForceFrom = "2027-01-01"))) }.isInstanceOf(SurveillanceRefused::class.java)
    }

    @Test
    fun `PM-SEC-009 a camera owes no inspection, so it lapses on none`() {
        val camera = Asset(UUID.randomUUID(), AssetType.CAMERA, "Камера, входно фоайе", Instant.parse("2026-12-25T10:00:00Z"), emptyList(), emptyList(), surveillance = basis())
        assertThat(owedKinds(camera, on)).isEmpty()
        assertThat(assetStanding(camera, on).compliant).isTrue()
    }
}
