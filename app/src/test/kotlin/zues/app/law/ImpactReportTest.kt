package zues.app.law

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/** The impact report from the index the build shipped, checked against the catalogue and the files themselves. */
class ImpactReportTest {

    private val root = File("..").canonicalFile
    private val catalogue: JsonNode = jacksonObjectMapper().readTree(root.resolve("docs/rules.json"))
    private fun source(id: String) = catalogue["rules"].first { it["id"].asText() == id }["source"].asText()

    @Test
    fun `PM-LAW-005 a change to чл 51 names PM-FEE-002, PM-FEE-005, PM-FEE-010 and the files tagged with those IDs`() {
        val acceptance = listOf("PM-FEE-002", "PM-FEE-005", "PM-FEE-010")
        acceptance.forEach { assertThat(ImpactIndex.articlesCited(source(it))).describedAs("rules.json: ${source(it)}").contains("51") }

        val report = ImpactIndex.shipped.report("ЗУЕС", setOf("51"))

        assertThat(report.articles).containsExactly("51")
        assertThat(report.catalogue).isEqualTo(catalogue["meta"]["version"].asText())
        assertThat(report.rules.map { it.id }).containsAll(acceptance)
        // every rule named cites чл. 51 of ЗУЕС, and every rule citing it is named — from the data, not a typed list
        val citing = catalogue["rules"].filter { "ЗУЕС" in it["source"].asText() && "51" in ImpactIndex.articlesCited(it["source"].asText()) }.map { it["id"].asText() }
        assertThat(report.rules.map { it.id }).containsExactlyInAnyOrderElementsOf(citing)
        report.rules.filter { it.id in acceptance }.forEach { rule ->
            assertThat(rule.files).describedAs("${rule.id} is tagged somewhere").isNotEmpty()
            rule.files.forEach { assertThat(root.resolve(it).readText()).describedAs(it).containsPattern("Rule:.*${rule.id}") }
            assertThat(rule.tests).describedAs("${rule.id} has a test named after it").isNotEmpty()
            rule.tests.forEach { assertThat(root.resolve(it.substringBefore(" — ")).readText()).contains(it.substringAfter(" — ")) }
        }
    }

    @Test
    fun `PM-LAW-005 the articles a citation names — never the numbers of its paragraphs and points`() {
        assertThat(ImpactIndex.articlesCited("чл. 6 ал. 1 т. 9–10, чл. 50, 51 ЗУЕС")).containsExactlyInAnyOrder("6", "50", "51")
        assertThat(ImpactIndex.articlesCited("чл. 19, 23, 38 ЗУЕС")).containsExactlyInAnyOrder("19", "23", "38")
        assertThat(ImpactIndex.articlesCited("чл. 48–50 ЗУЕС")).containsExactlyInAnyOrder("48", "49", "50")
        assertThat(ImpactIndex.articlesCited("чл. 46б ал. 2 ЗУЕС")).containsExactly("46б")
        assertThat(ImpactIndex.articlesCited("чл. 15 ал. 4, 5 ЗУЕС")).containsExactly("15")
        assertThat(ImpactIndex.articlesCited("GDPR art. 33")).isEmpty()
    }

    @Test
    fun `PM-LAW-005 the changed article is read off the two texts, and a change it cannot place names every rule citing the law`() {
        val before = "<p>Чл. 50. Разходите за ремонт.</p><p>Чл. 51. (1) Разходите за управление се разпределят поравно.</p><p>Чл. 52. Друго.</p>"
        val after = before.replace("поравно", "според идеалните части")
        assertThat(ImpactIndex.changedArticles(before.toByteArray(), after.toByteArray())).containsExactly("51")
        assertThat(ImpactIndex.changedArticles(before.toByteArray(), (before + "<p>Чл. 52а. Нов.</p>").toByteArray())).containsExactly("52а")

        val index = "<ul><li>брой 101</li></ul>".toByteArray()
        assertThat(ImpactIndex.changedArticles(index, "<ul><li>брой 102</li></ul>".toByteArray())).isNull()
        assertThat(ImpactIndex.changedArticles(before.toByteArray(), "$before § 3. Преходна разпоредба.".toByteArray())).isNull()

        val unknown = ImpactIndex.shipped.report("ЗУЕС", null)
        assertThat(unknown.articleKnown).isFalse()
        val citingLaw = catalogue["rules"].filter { "ЗУЕС" in it["source"].asText() }.map { it["id"].asText() }
        assertThat(unknown.rules.map { it.id }).containsExactlyInAnyOrderElementsOf(citingLaw)
    }
}
