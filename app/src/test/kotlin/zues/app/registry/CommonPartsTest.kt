package zues.app.registry

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class CommonPartsTest {
    private val at = Instant.parse("2026-12-25T10:00:00Z")

    private fun first(name: String, nature: CommonPartNature = CommonPartNature.BY_NATURE, costCentre: String? = null): CommonPartEntry =
        UUID.randomUUID().let { CommonPartEntry(it, it, name, nature, costCentre, false, false, null, null, at) }

    private fun correction(of: CommonPartEntry, name: String = of.name, nature: CommonPartNature = of.nature, costCentre: String? = of.costCentre, withdrawn: Boolean = false) =
        CommonPartEntry(UUID.randomUUID(), of.partId, name, nature, costCentre, withdrawn, of.seeded, of.id, null, at.plusSeconds(60))

    @Test
    fun `PM-ORG-008 roof, façade, stairwell and lift shaft are seeded per building type`() {
        assertThat(CommonPartCatalogue.seed(StructureType.WITH_LIFT)).containsExactly("покрив", "фасада", "стълбище", "асансьорна шахта")
        assertThat(CommonPartCatalogue.seed(StructureType.WITHOUT_LIFT)).containsExactly("покрив", "фасада", "стълбище")
    }

    @Test
    fun `PM-ORG-008 a part is common by nature or by agreement, and its correction to a cost centre is the entry in force`() {
        val roof = first("покрив")
        val garden = first("градина", CommonPartNature.BY_AGREEMENT)
        val roofOnCentre = correction(roof, costCentre = "поддръжка")

        val catalogue = CommonPartCatalogue.inForce(listOf(roof, garden, roofOnCentre))

        assertThat(catalogue).containsExactly(
            CommonPart(garden.partId, "градина", CommonPartNature.BY_AGREEMENT, null, false, garden.id),
            CommonPart(roof.partId, "покрив", CommonPartNature.BY_NATURE, "поддръжка", false, roofOnCentre.id),
        )
    }

    @Test
    fun `PM-ORG-008 a withdrawn part leaves the catalogue and frees its name, its history kept`() {
        val shaft = first("асансьорна шахта")
        val withdrawn = correction(shaft, withdrawn = true)
        val entries = listOf(shaft, withdrawn)

        assertThat(CommonPartCatalogue.inForce(entries)).isEmpty()
        assertThat(CommonPartCatalogue.current(entries, shaft.partId)).isEqualTo(withdrawn)
        CommonPartCatalogue.requireFreeName(entries, "Асансьорна шахта")
    }

    @Test
    fun `PM-ORG-008 a name is held once among the parts in force, whatever its case, but a part keeps its own`() {
        val roof = first("Покрив")
        assertThatThrownBy { CommonPartCatalogue.requireFreeName(listOf(roof), "покрив") }
            .isInstanceOf(IllegalArgumentException::class.java).hasMessageContaining("PM-ORG-008")
        CommonPartCatalogue.requireFreeName(listOf(roof), "покрив", except = roof.partId)
    }
}
